package io.github.chatglot.translation;

import com.google.gson.JsonObject;
import io.github.chatglot.config.ChatglotConfig;
import io.github.chatglot.config.ChatglotConfigManager;
import java.nio.file.Path;
import java.time.Duration;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ChatTranslationService {
    private static final Logger LOGGER = LoggerFactory.getLogger("Chatglot/TranslationService");
    /**
     * Voice captions arrive from up to ten speakers at once. They get their own lane so the chat
     * path's {@code maxConcurrentTranslations} default of one cannot serialise them; eight
     * concurrent requests keep a busy server close to real time without opening one connection per
     * speaker. The chat path keeps using {@code maxConcurrentTranslations}.
     */
    private static final int VOICE_TRANSLATION_PARALLELISM = 8;

    private final ChatglotConfigManager configManager;
    private final TranslationProviderRegistry providerRegistry;
    private final Path configDir;
    private final Path gameDir;
    private final TranslationCache translationCache;
    private final TranslationCircuitBreaker circuitBreaker;
    private final ConcurrentHashMap<TranslationKey, CompletableFuture<TranslationResult>> inFlight = new ConcurrentHashMap<>();
    /**
     * Voice-lane requests that no chat caller has joined, guarded by {@link #voiceCancellationLock}.
     * They are the only ones {@link #cancelVoiceTranslations()} may cancel: a request that a chat
     * caller joined is still needed by the chat path, which shares this in-flight map.
     */
    private final Map<TranslationKey, VoiceSubmission> voiceOnlyRequests = new HashMap<>();
    /**
     * Guards {@link #voiceOnlyRequests}, {@link #voiceCancellationEpoch}, the registration of a
     * voice request together with its task, and the commit of a finished result. Sharing one lock
     * is what makes cancellation reliable: it either runs before a request is registered (and the
     * stale token rejects it) or it sees the task it has to interrupt, and it can never land
     * between the "was it cancelled?" check and the cache write.
     */
    private final Object voiceCancellationLock = new Object();
    private final Object executorLock = new Object();
    private ExecutorService executor;
    private ExecutorService voiceExecutor;
    private int executorParallelism;
    // Incremented by every voice cancellation; guarded by voiceCancellationLock.
    private long voiceCancellationEpoch;

    public ChatTranslationService(
        ChatglotConfigManager configManager,
        TranslationProviderRegistry providerRegistry,
        Path configDir,
        Path gameDir
    ) {
        this(configManager, providerRegistry, configDir, gameDir, new TranslationCircuitBreaker());
    }

    public ChatTranslationService(
        ChatglotConfigManager configManager,
        TranslationProviderRegistry providerRegistry,
        Path configDir,
        Path gameDir,
        TranslationCircuitBreaker circuitBreaker
    ) {
        this(
            configManager,
            providerRegistry,
            configDir,
            gameDir,
            circuitBreaker,
            new TranslationCache(
                io.github.chatglot.config.ChatglotStoragePaths.resolveTranslationCacheFile(configDir),
                configManager.get().translationCacheMaxEntries
            )
        );
    }

    public ChatTranslationService(
        ChatglotConfigManager configManager,
        TranslationProviderRegistry providerRegistry,
        Path configDir,
        Path gameDir,
        TranslationCircuitBreaker circuitBreaker,
        TranslationCache translationCache
    ) {
        this.configManager = configManager;
        this.providerRegistry = providerRegistry;
        this.configDir = configDir;
        this.gameDir = gameDir;
        this.circuitBreaker = circuitBreaker;
        this.translationCache = translationCache;
        this.executorParallelism = 0;
    }

    public CompletableFuture<TranslationResult> translate(
        String text,
        String targetLanguage,
        String sourceLanguageHint,
        boolean automatic
    ) {
        return translate(text, targetLanguage, sourceLanguageHint, automatic, true, Lane.CHAT, 0L);
    }

    /**
     * Token for the voice lane's current cancellation state. A caller captures it before it checks
     * whether its own session is still current and passes it to
     * {@link #translateVoice(String, String, String, long)}; a request whose token was invalidated
     * meanwhile is refused instead of running for a generation that has already been abandoned.
     */
    public long voiceLaneToken() {
        synchronized (voiceCancellationLock) {
            return voiceCancellationEpoch;
        }
    }

    /**
     * Translates a voice caption transcript on the voice lane. Cache and in-flight dedup are shared
     * with the chat path, so identical text is still translated once.
     *
     * @param voiceToken value of {@link #voiceLaneToken()} captured before the caller decided this
     *     request was still worth making
     */
    public CompletableFuture<TranslationResult> translateVoice(
        String text,
        String targetLanguage,
        String sourceLanguageHint,
        long voiceToken
    ) {
        return translate(text, targetLanguage, sourceLanguageHint, true, true, Lane.VOICE, voiceToken);
    }

    public CompletableFuture<TranslationResult> translateWithoutCache(
        String text,
        String targetLanguage,
        String sourceLanguageHint,
        boolean automatic
    ) {
        return translate(text, targetLanguage, sourceLanguageHint, automatic, false, Lane.CHAT, 0L);
    }

    private CompletableFuture<TranslationResult> translate(
        String text,
        String targetLanguage,
        String sourceLanguageHint,
        boolean automatic,
        boolean useCache,
        Lane lane,
        long voiceToken
    ) {
        ChatglotConfig config = configManager.get();
        config.sanitize();
        if (!config.enabled) {
            return failed(TranslationException.classified(
                TranslationException.Kind.DISABLED, "Chatglot is disabled in config.", null, null, null, null, null
            ));
        }

        String resolvedTargetLanguage = LanguageUtil.normalizeTargetLanguage(targetLanguage);
        if (resolvedTargetLanguage.isBlank()) {
            resolvedTargetLanguage = LanguageUtil.resolveConfiguredTargetLanguage(config.targetLanguage);
        }
        String providerId = resolveProviderId(config.provider);
        if (resolvedTargetLanguage.isBlank()) {
            return failed(TranslationException.classified(
                TranslationException.Kind.CONFIG_MISSING,
                "Target language is empty.", providerId, null, null, null, null
            ));
        }

        Optional<TranslationProvider> providerOptional = providerRegistry.get(providerId);
        if (providerOptional.isEmpty()) {
            return failed(TranslationException.classified(
                TranslationException.Kind.CONFIG_MISSING,
                "Configured translation provider is not supported.",
                providerId, null, null, "configured=" + config.provider + ", resolved=" + providerId, null
            ));
        }

        TranslationProvider provider = providerOptional.orElseThrow();
        // The settings screen writes draft values into the live config object in place, so a request
        // waiting in the executor could otherwise run with newer settings than its cache key describes
        // and persist a new-model result under the old-model key. Freeze the settings at acceptance and
        // use the snapshot for both the cache key and the provider call. The live object is still used
        // where identity matters (in-flight dedup and settings-bound circuit breaker blocks).
        ChatglotConfig settings = config.copy();
        String resolvedSourceHint = LanguageUtil.normalize(sourceLanguageHint);
        TranslationCache.Key cacheKey = new TranslationCache.Key(
            providerId,
            resolvedSourceHint,
            resolvedTargetLanguage,
            text,
            outputSettingsFingerprint(providerId, settings)
        );
        TranslationKey key = new TranslationKey(cacheKey, config);
        if (useCache && settings.translationCacheEnabled) {
            Optional<TranslationCache.Entry> cached = translationCache.get(cacheKey, settings.translationCacheMaxEntries);
            if (cached.isPresent()) {
                return CompletableFuture.completedFuture(toResult(cacheKey, cached.orElseThrow()));
            }
        }
        // Joining and creating happen under the cancellation lock: a chat caller that joins a voice
        // request must do so before the cancellation selects its targets, otherwise the chat caller
        // would be handed a future that is about to fail. Every insertion into inFlight is made
        // here, so a plain put cannot lose a concurrent insert.
        CompletableFuture<TranslationResult> created;
        synchronized (voiceCancellationLock) {
            CompletableFuture<TranslationResult> shared = inFlight.get(key);
            if (shared != null) {
                if (lane == Lane.CHAT) {
                    // A chat caller now waits for this request, so it is no longer voice-only and
                    // must not be cancelled when voice captions are invalidated.
                    markChatJoined(key, shared);
                }
                return detached(shared);
            }
            if (lane == Lane.VOICE && voiceToken != voiceCancellationEpoch) {
                // The caller captured its token before the invalidation, so this request belongs to
                // a generation that has already been abandoned.
                return failed(voiceTranslationCancelled());
            }
            created = new CompletableFuture<>();
            inFlight.put(key, created);
            if (lane == Lane.VOICE) {
                // The voice ownership is registered together with the in-flight future, in the same
                // critical section: registering it afterwards would leave a window in which a chat
                // caller joins without being recorded, and the later cancellation would then fail
                // the chat caller's request.
                voiceOnlyRequests.put(key, new VoiceSubmission(key, created));
            }
        }

        // A request may have filled the persistent cache between the first lookup and this map insertion.
        if (useCache && settings.translationCacheEnabled) {
            Optional<TranslationCache.Entry> cached = translationCache.get(cacheKey, settings.translationCacheMaxEntries);
            if (cached.isPresent()) {
                inFlight.remove(key, created);
                forgetVoiceOnlyRequest(key, created);
                created.complete(toResult(cacheKey, cached.orElseThrow()));
                return detached(created);
            }
        }

        if (automatic) {
            Optional<TranslationException> breakerFailure = circuitBreaker.failureIfBlocked(providerId, config);
            if (breakerFailure.isPresent()) {
                completeFailure(key, created, breakerFailure.orElseThrow());
                return detached(created);
            }
        }

        TranslationRequest request = new TranslationRequest(text, resolvedTargetLanguage, resolvedSourceHint, automatic);
        ExecutorService currentExecutor = lane == Lane.VOICE
            ? ensureVoiceExecutor()
            : ensureExecutor(settings.maxConcurrentTranslations);
        Runnable translationTask = () -> executeTranslation(
            key, created, cacheKey, provider, request, config, settings, providerId, useCache
        );
        if (lane == Lane.VOICE) {
            submitVoiceRequest(key, created, currentExecutor, translationTask, providerId);
        } else {
            submitChatRequest(key, created, currentExecutor, translationTask, providerId);
        }
        return detached(created);
    }

    /**
     * Cancels the voice lane's outstanding work: queued tasks are dropped, running ones are
     * interrupted so a blocking provider call aborts, and their futures complete exceptionally.
     *
     * <p>Only requests that no chat caller joined are cancelled. The in-flight map is shared with
     * the chat path, so a chat caller may be waiting for the very same provider request; cancelling
     * it out from under that caller would fail a chat translation that has nothing to do with
     * captions. The voice stage releases its own submission slots when these futures complete.
     *
     * <p>The selection, the removal from the in-flight map, and the completion all happen under the
     * same lock as the chat-path join and the result commit. Completing inside the critical section
     * is what marks the request as cancelled for the commit path: a request selected here can never
     * see "not done yet" and cache its result afterwards.
     */
    public void cancelVoiceTranslations() {
        synchronized (voiceCancellationLock) {
            voiceCancellationEpoch++;
            for (VoiceSubmission submission : new ArrayList<>(voiceOnlyRequests.values())) {
                if (submission.chatJoined) {
                    // A chat caller waits for this result, so the request keeps running and stays
                    // registered: the task hand-off still has to find it.
                    continue;
                }
                voiceOnlyRequests.remove(submission.key, submission);
                // Taking the request out of the in-flight map is what makes the selection final: a
                // chat caller that arrives afterwards finds no request to join and starts its own
                // instead of being handed this doomed one.
                inFlight.remove(submission.key, submission.shared);
                submission.shared.completeExceptionally(voiceTranslationCancelled());
                Future<?> task = submission.task;
                if (task != null) {
                    task.cancel(true);
                }
            }
        }
    }

    /**
     * Hands the task to the voice executor. The registration made when the request was created is
     * the authority: if it is gone, the request was cancelled in the meantime and must not reach the
     * provider. Attaching the task under the same lock means a cancellation either finds no task yet
     * (and the future is already complete when the task starts) or interrupts the running one.
     */
    private void submitVoiceRequest(
        TranslationKey key,
        CompletableFuture<TranslationResult> shared,
        ExecutorService executor,
        Runnable task,
        String providerId
    ) {
        synchronized (voiceCancellationLock) {
            VoiceSubmission submission = voiceOnlyRequests.get(key);
            if (submission == null || submission.shared != shared) {
                // Cancelled between creation and here; the future is already completed and the
                // provider must not be called.
                return;
            }
            try {
                submission.task = executor.submit(task);
            } catch (RuntimeException error) {
                voiceOnlyRequests.remove(key, submission);
                completeFailure(key, shared, TranslationException.caused(
                    TranslationException.Kind.UNKNOWN, "Translation could not be scheduled.", providerId, error
                ));
            }
        }
    }

    private void submitChatRequest(
        TranslationKey key,
        CompletableFuture<TranslationResult> shared,
        ExecutorService executor,
        Runnable task,
        String providerId
    ) {
        try {
            executor.execute(task);
        } catch (RuntimeException error) {
            completeFailure(key, shared, TranslationException.caused(
                TranslationException.Kind.UNKNOWN, "Translation could not be scheduled.", providerId, error
            ));
        }
    }

    /**
     * Records that a chat caller now waits for this request. The registration stays in place so the
     * task hand-off still finds it, but the cancellation skips it: failing it would break a chat
     * translation that has nothing to do with captions.
     *
     * <p>The caller holds {@link #voiceCancellationLock}, in the same critical section that looked
     * the shared future up.
     */
    private void markChatJoined(TranslationKey key, CompletableFuture<TranslationResult> shared) {
        VoiceSubmission submission = voiceOnlyRequests.get(key);
        if (submission != null && submission.shared == shared) {
            submission.chatJoined = true;
        }
    }

    /** Drops the voice-only registration of a request that completed or was cancelled. */
    private void forgetVoiceOnlyRequest(TranslationKey key, CompletableFuture<TranslationResult> shared) {
        synchronized (voiceCancellationLock) {
            VoiceSubmission submission = voiceOnlyRequests.get(key);
            if (submission != null && submission.shared == shared) {
                voiceOnlyRequests.remove(key);
            }
        }
    }

    private static TranslationException voiceTranslationCancelled() {
        return TranslationException.classified(
            TranslationException.Kind.UNKNOWN, "Voice caption translation was cancelled.", null
        );
    }

    private void executeTranslation(
        TranslationKey key,
        CompletableFuture<TranslationResult> shared,
        TranslationCache.Key cacheKey,
        TranslationProvider provider,
        TranslationRequest request,
        ChatglotConfig identityConfig,
        ChatglotConfig config,
        String providerId,
        boolean useCache
    ) {
        long startedAtNanos = System.nanoTime();
        long budgetNanos = Duration.ofSeconds(config.requestTimeoutSeconds).toNanos();
        int retriesUsed = 0;
        ChatglotConfig attemptConfig = config;
        while (true) {
            if (shared.isDone()) {
                // The voice lane cancelled this request while it was queued or retrying.
                return;
            }
            if (request.automatic()) {
                Optional<TranslationException> breakerFailure = circuitBreaker.failureIfBlocked(providerId, identityConfig);
                if (breakerFailure.isPresent()) {
                    completeFailure(key, shared, breakerFailure.orElseThrow());
                    return;
                }
            }
            try {
                TranslationResult result = provider.translate(request, attemptConfig, configDir, gameDir);
                circuitBreaker.recordSuccess(providerId);
                if (!commitResult(key, shared, cacheKey, result, config, useCache)) {
                    // Cancelled while the provider was answering: the result belongs to a caption
                    // that will never be shown, so it must not be cached.
                    return;
                }
                return;
            } catch (TranslationException exception) {
                if (shared.isDone()) {
                    // The interrupt of a cancelled request surfaces as a provider failure; it must
                    // not reach the breaker or start a retry.
                    return;
                }
                TranslationException failure = exception.providerId() == null
                    ? exception.withProviderId(providerId)
                    : exception;
                long elapsedNanos = System.nanoTime() - startedAtNanos;
                if (!TranslationRetryPolicy.shouldRetry(failure, retriesUsed)) {
                    completeFailure(key, shared, recordFailure(providerId, identityConfig, failure));
                    return;
                }

                long delayMillis = TranslationRetryPolicy.delayMillis(
                    retriesUsed + 1,
                    failure.retryAfter(),
                    ThreadLocalRandom.current().nextLong(251)
                );
                int remainingSeconds = TranslationRetryPolicy.remainingRequestTimeoutSeconds(
                    elapsedNanos, budgetNanos, delayMillis
                );
                // Codex keeps a five-second floor for each fallback request, so shorter remaining budgets cannot be honored.
                if (remainingSeconds < ("codex".equals(providerId) ? 5 : 1)) {
                    completeFailure(key, shared, recordFailure(providerId, identityConfig, failure));
                    return;
                }

                if (delayMillis > 0) {
                    try {
                        Thread.sleep(delayMillis);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        completeFailure(key, shared, TranslationException.caused(
                            TranslationException.Kind.UNKNOWN,
                            "Translation retry was interrupted.",
                            providerId,
                            interrupted
                        ));
                        return;
                    }
                }

                remainingSeconds = TranslationRetryPolicy.remainingRequestTimeoutSeconds(
                    System.nanoTime() - startedAtNanos, budgetNanos, 0
                );
                if (remainingSeconds < ("codex".equals(providerId) ? 5 : 1)) {
                    completeFailure(key, shared, recordFailure(providerId, identityConfig, failure));
                    return;
                }

                attemptConfig = config.copy();
                attemptConfig.requestTimeoutSeconds = remainingSeconds;
                retriesUsed++;
            } catch (Exception exception) {
                completeFailure(key, shared, TranslationException.caused(
                    TranslationException.Kind.UNKNOWN, "Unexpected translation failure.", providerId, exception
                ));
                return;
            }
        }
    }

    /**
     * Caches and publishes a finished result, unless the request was cancelled meanwhile.
     *
     * <p>The "was it cancelled?" check, the cache write, and the removal from the in-flight map
     * share the cancellation lock, so a cancellation cannot land between the check and the write
     * and leave the result of an abandoned request in the cache. The completion itself stays
     * outside the lock so dependent callbacks never run while cancellation waits for it.
     *
     * @return false when the request had already been cancelled
     */
    private boolean commitResult(
        TranslationKey key,
        CompletableFuture<TranslationResult> shared,
        TranslationCache.Key cacheKey,
        TranslationResult result,
        ChatglotConfig config,
        boolean useCache
    ) {
        synchronized (voiceCancellationLock) {
            if (shared.isDone()) {
                return false;
            }
            if (useCache && config.translationCacheEnabled && result != null
                && result.translatedText() != null && !result.translatedText().isBlank()) {
                translationCache.put(
                    cacheKey,
                    new TranslationCache.Entry(
                        result.translatedText(),
                        result.detectedSourceLanguage() == null ? "" : result.detectedSourceLanguage(),
                        System.currentTimeMillis()
                    ),
                    config.translationCacheMaxEntries
                );
            }
            inFlight.remove(key, shared);
            forgetVoiceOnlyRequest(key, shared);
        }
        shared.complete(result);
        return true;
    }

    private void completeFailure(
        TranslationKey key,
        CompletableFuture<TranslationResult> shared,
        TranslationException failure
    ) {
        inFlight.remove(key, shared);
        forgetVoiceOnlyRequest(key, shared);
        shared.completeExceptionally(failure);
    }

    private TranslationException recordFailure(
        String providerId,
        ChatglotConfig config,
        TranslationException failure
    ) {
        return circuitBreaker.recordFailureAndReportTransition(providerId, config, failure)
            ? failure.asBreakerTriggered()
            : failure;
    }

    private static CompletableFuture<TranslationResult> failed(TranslationException exception) {
        return CompletableFuture.failedFuture(exception);
    }

    private static CompletableFuture<TranslationResult> detached(CompletableFuture<TranslationResult> shared) {
        // Cancellation belongs to each caller and must not cancel the shared provider request.
        return shared.thenApply(result -> result);
    }

    private static String resolveProviderId(String configuredProviderId) {
        if (configuredProviderId == null || configuredProviderId.isBlank()) {
            return "google_web";
        }

        String normalized = configuredProviderId.trim().toLowerCase(Locale.ROOT);
        if (ChatglotConfig.DEFAULT_PROVIDER.equals(normalized)) {
            return "google_web";
        }
        return normalized;
    }

    public void shutdown() {
        synchronized (executorLock) {
            if (executor != null) {
                executor.shutdownNow();
                executor = null;
                executorParallelism = 0;
            }
            if (voiceExecutor != null) {
                voiceExecutor.shutdownNow();
                voiceExecutor = null;
            }
        }
        translationCache.shutdown();
    }

    private ExecutorService ensureExecutor(int parallelism) {
        int normalizedParallelism = Math.max(1, parallelism);
        synchronized (executorLock) {
            if (executor != null && executorParallelism == normalizedParallelism) {
                return executor;
            }

            if (executor != null) {
                executor.shutdown();
            }

            executor = Executors.newFixedThreadPool(normalizedParallelism, new ChatglotThreadFactory("chatglot-translator-"));
            executorParallelism = normalizedParallelism;
            return executor;
        }
    }

    private ExecutorService ensureVoiceExecutor() {
        synchronized (executorLock) {
            if (voiceExecutor == null) {
                voiceExecutor = Executors.newFixedThreadPool(
                    VOICE_TRANSLATION_PARALLELISM, new ChatglotThreadFactory("chatglot-voice-translator-")
                );
            }
            return voiceExecutor;
        }
    }

    private static TranslationResult toResult(TranslationCache.Key key, TranslationCache.Entry entry) {
        return new TranslationResult(entry.translatedText(), entry.detectedSourceLanguage(), key.providerId());
    }

    private static String outputSettingsFingerprint(String providerId, ChatglotConfig config) {
        JsonObject settings = new JsonObject();
        switch (providerId) {
            case "gas" -> settings.addProperty("url", safeEndpoint(config.gasWebAppUrl));
            case "deepl" -> settings.addProperty("free", config.deeplUseFreeApi);
            case "codex" -> {
                settings.addProperty("model", config.codexModel);
                settings.addProperty("effort", config.codexReasoningEffort);
                settings.addProperty("summary", config.codexReasoningSummary);
            }
            case "openai" -> settings.addProperty("model", config.openaiModel);
            case "custom_llm" -> {
                settings.addProperty("url", safeEndpoint(config.openaiCompatibleBaseUrl));
                settings.addProperty("protocol", config.openaiCompatibleProtocol);
                settings.addProperty("model", config.openaiCompatibleModel);
            }
            case "gemini" -> settings.addProperty("model", config.geminiModel);
            case "anthropic" -> settings.addProperty("model", config.anthropicModel);
            case "azure" -> {
                settings.addProperty("endpoint", safeEndpoint(config.azureTranslatorEndpoint));
                settings.addProperty("region", config.azureTranslatorRegion);
            }
            case "translategemma_local" -> {
                settings.addProperty("baseUrl", safeEndpoint(config.localBackendBaseUrl));
                settings.addProperty("port", config.localBackendPort);
                settings.addProperty("modelAlias", config.localModelAlias);
                settings.addProperty("modelPath", config.localModelPath);
                settings.addProperty("modelFileName", config.localModelFileName);
                // With an empty modelPath, the model is resolved from the shared directory.
                settings.addProperty("sharedDirectory", config.localBackendSharedDirectory);
            }
            default -> { }
        }
        return settings.toString();
    }

    private static String safeEndpoint(String endpoint) {
        if (endpoint == null || endpoint.isBlank()) {
            return "";
        }
        try {
            URI uri = URI.create(endpoint.trim());
            if (uri.getScheme() == null || uri.getHost() == null) {
                return "";
            }
            // Keep the endpoint path to distinguish deployments/routes, but omit user info and query
            // parameters because custom URLs can put credentials in either location.
            return new URI(
                uri.getScheme().toLowerCase(Locale.ROOT),
                null,
                uri.getHost().toLowerCase(Locale.ROOT),
                uri.getPort(),
                uri.getPath(),
                null,
                null
            ).toASCIIString();
        } catch (Exception ignored) {
            return "";
        }
    }

    // Saving or reloading config replaces the instance, and ChatglotConfig keeps identity equality.
    // Including it prevents a request made after a model, endpoint or key change from joining an
    // in-flight provider call that still uses the previous settings.
    private record TranslationKey(TranslationCache.Key cacheKey, ChatglotConfig config) { }

    /** Which executor a request runs on: the chat path or the voice caption lane. */
    private enum Lane {
        CHAT,
        VOICE
    }

    /**
     * A voice-lane request together with the task that runs it. Every field is guarded by
     * {@link #voiceCancellationLock}.
     */
    private static final class VoiceSubmission {
        private final TranslationKey key;
        private final CompletableFuture<TranslationResult> shared;
        private Future<?> task;
        // Set when a chat caller joins the request; it then belongs to the chat path as well and
        // must not be cancelled.
        private boolean chatJoined;

        private VoiceSubmission(TranslationKey key, CompletableFuture<TranslationResult> shared) {
            this.key = key;
            this.shared = shared;
        }
    }

    private static final class ChatglotThreadFactory implements ThreadFactory {
        private final String namePrefix;
        private final AtomicInteger threadCounter = new AtomicInteger(0);

        private ChatglotThreadFactory(String namePrefix) {
            this.namePrefix = namePrefix;
        }

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, namePrefix + threadCounter.incrementAndGet());
            thread.setDaemon(true);
            thread.setUncaughtExceptionHandler((t, e) -> LOGGER.error("Uncaught async translation error", e));
            return thread;
        }
    }
}

package io.github.chatglot.voice;

import io.github.chatglot.config.ChatglotConfig;
import io.github.chatglot.config.ChatglotConfigManager;
import io.github.chatglot.translation.ChatTranslationService;
import io.github.chatglot.translation.LanguageDetectorService;
import io.github.chatglot.translation.LanguageUtil;
import io.github.chatglot.translation.TranslationException;
import io.github.chatglot.translation.TranslationResult;
import io.github.chatglot.voice.segment.AudioSegmenter;
import io.github.chatglot.voice.stt.GeminiSpeechRecognizer;
import io.github.chatglot.voice.stt.LocalSpeechRecognizer;
import io.github.chatglot.voice.stt.OpenAiCompatibleSpeechRecognizer;
import io.github.chatglot.voice.stt.RecognitionRateLimit;
import io.github.chatglot.voice.stt.SpeechRecognitionException;
import io.github.chatglot.voice.stt.SpeechRecognitionResult;
import io.github.chatglot.voice.stt.SpeechRecognizer;
import io.github.chatglot.voice.stt.VoiceRecognitionSettings;
import io.github.chatglot.voice.stt.WaveAudio;
import io.github.chatglot.voice.local.LocalSpeechEnginePool;
import io.github.chatglot.voice.local.LocalSpeechModelCatalog;
import io.github.chatglot.voice.segment.RmsSpeechActivityDetector;
import io.github.chatglot.voice.local.LocalSpeechModelInstaller;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class VoiceCaptionService implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("Chatglot/VoiceCaptions");
    private static final int INGRESS_QUEUE_CAPACITY = 512;
    // Ten speakers talking at once already offer more utterances than the pipeline can show, so the
    // waiting room has to hold a full round of speakers: at 8 the queue dropped fresh speech before
    // the staleness valve could ever apply. 32 is four rounds of ten speakers.
    private static final int RECOGNITION_QUEUE_CAPACITY = 32;
    private static final int LANGUAGE_QUEUE_CAPACITY = 32;
    private static final int TRANSLATION_QUEUE_CAPACITY = 32;
    // API recognition is network bound: one request per speaker, with a ceiling that stops a large
    // server from opening an unbounded number of connections to the same endpoint.
    private static final int MAX_API_RECOGNITION_PARALLELISM = 16;
    // Submissions into the shared ChatTranslationService voice lane; the service keeps its own concurrency.
    private static final int MAX_VOICE_TRANSLATIONS_IN_FLIGHT = 8;
    // Speech older than this is no longer useful: the speaker has moved on and the caption would
    // appear long after the words were spoken. It is only an overload safety valve now, because the
    // queues above and the elastic local pool keep normal play well inside it.
    private static final long STALE_UTTERANCE_NANOS = TimeUnit.SECONDS.toNanos(5);
    // How often a worker re-checks a provider pause while holding an utterance for its speaker.
    private static final long RATE_LIMIT_POLL_MILLIS = 100L;
    private static final int MAX_RECORDING_COUNT = 250;
    private static final long MAX_RECORDING_BYTES = 256L * 1024 * 1024;
    private static final DateTimeFormatter RECORDING_TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.ROOT);

    private final ChatTranslationService translationService;
    private final LanguageDetectorService languageDetectorService;
    private final ChatglotConfigManager configManager;
    private final Path recordingsDirectory;
    private final LocalSpeechModelInstaller localSpeechModelInstaller;
    private final VoiceCaptionStore captionStore = new VoiceCaptionStore();
    private final BlockingQueue<VoiceAudioFrame> incomingAudio = new ArrayBlockingQueue<>(INGRESS_QUEUE_CAPACITY);
    private final ConcurrentLinkedQueue<VoiceCaptionNotice> notices = new ConcurrentLinkedQueue<>();
    private final ConcurrentHashMap<String, AtomicLong> channelSequences = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicLong> discardSequences = new ConcurrentHashMap<>();
    private final AtomicLong generation = new AtomicLong();
    private final AtomicLong gateAcceptedCount = new AtomicLong();
    private final AtomicLong gateRejectedCount = new AtomicLong();
    private final AtomicLong mutedFrameCount = new AtomicLong();
    private final AtomicLong outOfRangeFrameCount = new AtomicLong();
    private final AtomicLong recognizedCount = new AtomicLong();
    private final AtomicLong translatedCount = new AtomicLong();
    // Input frame drops stay separate from the utterance counters below.
    private final AtomicLong frameDropCount = new AtomicLong();
    // Aggregate of the per-stage counters, so a single number still answers "how much speech was lost".
    private final AtomicLong utteranceDropCount = new AtomicLong();
    private final AtomicLong recognitionQueueFullCount = new AtomicLong();
    private final AtomicLong staleBeforeRecognitionCount = new AtomicLong();
    private final AtomicLong staleBeforeTranslationCount = new AtomicLong();
    private final AtomicLong translationQueueFullCount = new AtomicLong();
    private final AtomicLong engineRejectedCount = new AtomicLong();
    // Utterances whose transcript arrived after a newer caption of the same speaker was stored.
    private final AtomicLong supersededByNewerCount = new AtomicLong();
    // Utterances held back or put back because a transcription provider answered 429/503.
    private final AtomicLong rateLimitedCount = new AtomicLong();
    private final AtomicReference<Session> invalidatedSession = new AtomicReference<>();
    private final AudioSegmenter segmenter;
    private final VoiceWorkScheduler<RecognitionTask> recognitionScheduler;
    private final VoiceWorkScheduler<LanguageTask> languageScheduler;
    private final VoiceWorkScheduler<TranslationTask> translationScheduler;
    // Submission slots into the shared ChatTranslationService. A slot is released by the shared
    // request itself, so an invalidated generation cannot stack new submissions on top of the
    // requests it abandoned; invalidateStages() cancels those requests to free the slots at once.
    private final Semaphore translationSlots = new Semaphore(MAX_VOICE_TRANSLATIONS_IN_FLIGHT);
    // Provider-wide pause after a transcription endpoint answered 429/503.
    private final RecognitionRateLimit recognitionRateLimit = new RecognitionRateLimit();
    // Config callbacks run on the game thread, so installed-model checks, native startup, and release are dispatched here.
    private final java.util.concurrent.ExecutorService localEngineLifecycleExecutor;
    private final Thread segmentThread;
    private final Object recordingLock = new Object();
    private final Object localModelManagementLock = new Object();
    private final AtomicReference<String> localUnavailableNoticeModelId = new AtomicReference<>("");
    private volatile Session session;
    private volatile LocalSpeechEnginePool localSpeechEnginePool;
    private volatile String localSpeechEngineModelId = "";
    private volatile String requestedLocalSpeechModelId = "";
    private volatile int localSpeechMaxEngines;
    private volatile String localSpeechStartFailureModelId = "";
    private volatile String localSpeechStartFailureReason = "";
    private volatile String installingLocalSpeechModelId = "";
    private volatile int localSpeechModelInstallPercent;
    private volatile boolean worldPresent;
    private volatile Object worldIdentity;
    private volatile boolean voiceChatConnected;
    private volatile boolean recording;
    private volatile boolean compatibilityDisabled;
    private volatile boolean stopped;
    private boolean recordingCountersInitialized;
    private int recordingsWritten;
    private long recordingBytes;

    public VoiceCaptionService(
        ChatglotConfigManager configManager,
        ChatTranslationService translationService,
        LanguageDetectorService languageDetectorService,
        Path gameDir
    ) {
        this.configManager = configManager;
        this.translationService = translationService;
        this.languageDetectorService = languageDetectorService;
        this.recordingsDirectory = gameDir.resolve("chatglot").resolve("voice-recordings");
        this.localSpeechModelInstaller = new LocalSpeechModelInstaller(gameDir.resolve("chatglot").resolve("voice-models"));
        this.segmenter = new AudioSegmenter(
            new RmsSpeechActivityDetector(),
            gateAcceptedCount::addAndGet,
            gateRejectedCount::addAndGet
        );
        // Recognition runs one decode per loaded local engine slot, or one request per speaker up to
        // the API ceiling; configure() and the pool's slot-count callback set the effective value.
        recognitionScheduler = new VoiceWorkScheduler<>(
            "chatglot-voice-recognition", MAX_API_RECOGNITION_PARALLELISM, 1,
            RECOGNITION_QUEUE_CAPACITY,
            task -> isStaleUtterance(task.utterance(), System.nanoTime()),
            task -> recordUtteranceDrop(staleBeforeRecognitionCount),
            this::runRecognition
        );
        languageScheduler = new VoiceWorkScheduler<>(
            "chatglot-voice-language", 1, 1, LANGUAGE_QUEUE_CAPACITY,
            task -> isStaleUtterance(task.utterance(), System.nanoTime()),
            task -> recordUtteranceDrop(staleBeforeRecognitionCount),
            this::runLanguageDetection
        );
        translationScheduler = new VoiceWorkScheduler<>(
            "chatglot-voice-translation", MAX_VOICE_TRANSLATIONS_IN_FLIGHT, MAX_VOICE_TRANSLATIONS_IN_FLIGHT,
            TRANSLATION_QUEUE_CAPACITY,
            task -> isCaptionExpired(task.captionCreatedAtMillis(), task.durationMillis(), System.currentTimeMillis()),
            this::onTranslationExpired,
            this::runTranslation
        );
        localEngineLifecycleExecutor = java.util.concurrent.Executors.newSingleThreadExecutor(
            runnable -> lowPriorityThread(runnable, "chatglot-local-speech-lifecycle")
        );
        segmentThread = lowPriorityThread(this::segmentLoop, "chatglot-voice-segmenter");
        segmentThread.start();
    }

    public VoiceCaptionStore captions() {
        return captionStore;
    }

    public boolean isRecording() {
        return recording;
    }

    public Path recordingsDirectory() {
        return recordingsDirectory;
    }

    public boolean isReady() {
        Session current = session;
        return current != null && current.snapshot.enabled && current.recognizer != null && !compatibilityDisabled;
    }

    public synchronized void configure(ChatglotConfig config, String resolvedTargetLanguage) {
        if (stopped) {
            return;
        }
        Snapshot nextSnapshot = Snapshot.from(config, resolvedTargetLanguage);
        // The pool size is not part of the session identity: raising or lowering it must not throw
        // away captions that are already on screen.
        applyLocalMaxEngines(config.voiceLocalMaxEngines);
        requestLocalSpeechEngine(nextSnapshot);
        Session previous = session;
        boolean localModelInstalled = nextSnapshot.enabled
            && "local".equals(nextSnapshot.recognitionSettings.provider())
            && localSpeechModelInstaller.isInstalled(nextSnapshot.localModelId);
        boolean refreshLocalRecognizer = previous != null && previous.snapshot.equals(nextSnapshot)
            && nextSnapshot.enabled && "local".equals(nextSnapshot.recognitionSettings.provider())
            && (localModelInstalled != (previous.recognizer != null));
        if (previous != null && previous.snapshot.equals(nextSnapshot) && previous.configIdentity == config
            && previous.generation == generation.get() && invalidatedSession.get() != previous
            && !refreshLocalRecognizer) {
            return;
        }
        SpeechRecognizer recognizer = previous != null && previous.snapshot.equals(nextSnapshot)
            && !refreshLocalRecognizer ? previous.recognizer : createRecognizer(nextSnapshot);
        Session next = new Session(generation.incrementAndGet(), nextSnapshot, recognizer, config);
        session = next;
        invalidatedSession.set(null);
        recognitionScheduler.setParallelism(
            "local".equals(nextSnapshot.recognitionSettings.provider())
                ? localRecognitionParallelism()
                : MAX_API_RECOGNITION_PARALLELISM
        );
        clearPendingWork();
        if (!nextSnapshot.enabled) {
            captionStore.clear();
            recording = false;
        }
        boolean wasLocalUnavailable = previous != null && previous.snapshot.enabled
            && previous.recognizer == null && "local".equals(previous.snapshot.recognitionSettings.provider());
        if (nextSnapshot.enabled && recognizer == null && "local".equals(nextSnapshot.recognitionSettings.provider())
            && !wasLocalUnavailable) {
            notices.add(new VoiceCaptionNotice(VoiceCaptionNotice.Kind.LOCAL_ENGINE_UNAVAILABLE, "local", null));
        }
    }

    public void setWorld(Object identity, boolean present) {
        if (worldIdentity == identity && worldPresent == present) {
            return;
        }
        // Levels can be replaced directly without a null tick, so identity changes invalidate old recognition results.
        worldIdentity = identity;
        worldPresent = present;
        recording = false;
        // Keep the selected local model loaded across worlds; only pending utterances are invalidated.
        invalidatePendingWork(true);
    }

    public VoiceDiagnostics diagnostics(ChatglotConfig config, boolean voiceChatDetected) {
        String provider = config.voiceRecognitionProvider;
        String modelId = config.voiceLocalModelId;
        LocalSpeechStatus localStatus = "local".equals(provider) ? localSpeechModelStatus(modelId) : null;
        String apiBaseUrl = switch (provider) {
            case "openai_compatible" -> config.voiceApiBaseUrl;
            case "gemini" -> GeminiSpeechRecognizer.API_BASE_URL;
            default -> "";
        };
        String apiModel = switch (provider) {
            case "openai_compatible" -> config.voiceApiModel;
            case "gemini" -> config.voiceGeminiModel;
            default -> "";
        };
        LocalSpeechEnginePool pool = localSpeechEnginePool;
        return new VoiceDiagnostics(
            config.enabled && config.voiceCaptionsEnabled,
            voiceChatDetected,
            voiceChatDetected && !compatibilityDisabled,
            voiceChatConnected,
            provider,
            modelId,
            "local".equals(provider) && localSpeechModelInstaller.isInstalled(modelId),
            localStatus,
            apiBaseUrl,
            apiModel,
            config.provider,
            pool == null ? 0 : pool.loadedSlots(),
            pool == null ? 0 : pool.maxSlots(),
            gateAcceptedCount.get(),
            gateRejectedCount.get(),
            mutedFrameCount.get(),
            outOfRangeFrameCount.get(),
            recognizedCount.get(),
            translatedCount.get(),
            frameDropCount.get(),
            utteranceDropCount.get(),
            recognitionQueueFullCount.get(),
            staleBeforeRecognitionCount.get(),
            staleBeforeTranslationCount.get(),
            translationQueueFullCount.get(),
            engineRejectedCount.get(),
            supersededByNewerCount.get(),
            rateLimitedCount.get()
        );
    }

    public void recordMutedAudioFrame() {
        mutedFrameCount.incrementAndGet();
    }

    public void recordOutOfRangeAudioFrame() {
        outOfRangeFrameCount.incrementAndGet();
    }

    public void setVoiceChatConnected(boolean connected) {
        if (voiceChatConnected == connected) {
            return;
        }
        voiceChatConnected = connected;
        if (!connected || session != null && session.generation != generation.get()) {
            invalidatePendingWork(true);
        }
    }

    public void markVoiceChatDisconnectedFromAudioThread() {
        voiceChatConnected = false;
        recording = false;
        Session current = session;
        if (current != null) {
            invalidatedSession.set(current);
        }
        generation.incrementAndGet();
        incomingAudio.clear();
        invalidateStages();
        captionStore.clear();
    }

    public boolean isAcceptingAudio() {
        Session current = session;
        return !stopped && !compatibilityDisabled && worldPresent && voiceChatConnected
            && current != null && current.snapshot.enabled && current.recognizer != null
            && current.generation == generation.get() && invalidatedSession.get() != current;
    }

    public boolean submitFrame(ChatglotConfig currentConfig, VoiceSpeaker speaker, short[] pcm48kMono) {
        Session current = session;
        if (!isAcceptingAudio(currentConfig) || speaker == null || pcm48kMono == null) {
            return false;
        }
        String channelId = speaker.channelId();
        long channelSequence = channelSequences.computeIfAbsent(channelId, ignored -> new AtomicLong()).incrementAndGet();
        VoiceAudioFrame frame = new VoiceAudioFrame(
            speaker, pcm48kMono, System.nanoTime(), current.generation, channelSequence
        );
        if (incomingAudio.offer(frame)) {
            return true;
        }
        frameDropCount.incrementAndGet();
        markChannelDiscarded(channelId);
        return false;
    }

    public void discardChannel(String channelId) {
        if (channelId != null) {
            markChannelDiscarded(channelId);
        }
    }

    public boolean isAcceptingAudio(ChatglotConfig currentConfig) {
        return isConfiguredForAudio(currentConfig) && isAcceptingAudio();
    }

    public boolean isConfiguredForAudio(ChatglotConfig currentConfig) {
        Session current = session;
        if (current != null && (current.configIdentity != currentConfig || currentConfig == null
            || !currentConfig.enabled || !currentConfig.voiceCaptionsEnabled)) {
            invalidatedSession.compareAndSet(null, current);
        }
        return currentConfig != null && currentConfig.enabled && currentConfig.voiceCaptionsEnabled
            && !stopped && !compatibilityDisabled && current != null && current.snapshot.enabled
            && current.recognizer != null && current.generation == generation.get()
            && invalidatedSession.get() != current;
    }

    public Path startRecording() throws IOException {
        Files.createDirectories(recordingsDirectory);
        recording = true;
        synchronized (recordingLock) {
            recordingCountersInitialized = false;
        }
        return recordingsDirectory;
    }

    public void stopRecording() {
        recording = false;
    }

    public List<VoiceCaptionNotice> drainNotices() {
        List<VoiceCaptionNotice> result = new ArrayList<>();
        VoiceCaptionNotice notice;
        while ((notice = notices.poll()) != null) {
            result.add(notice);
        }
        return result;
    }

    public boolean isLocalSpeechModelInstalled(String modelId) {
        return localSpeechModelInstaller.isInstalled(modelId);
    }

    public LocalSpeechStatus localSpeechModelStatus(String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return new LocalSpeechStatus(LocalModelState.NOT_SELECTED, "", 0);
        }
        if (modelId.equals(installingLocalSpeechModelId)) {
            return new LocalSpeechStatus(LocalModelState.DOWNLOADING, "", localSpeechModelInstallPercent);
        }
        if (!localSpeechModelInstaller.isInstalled(modelId)) {
            return new LocalSpeechStatus(LocalModelState.NOT_INSTALLED, "", 0);
        }
        LocalSpeechEnginePool pool = localSpeechEnginePool;
        if (modelId.equals(requestedLocalSpeechModelId)) {
            if (pool == null || !modelId.equals(localSpeechEngineModelId)) {
                if (modelId.equals(localSpeechStartFailureModelId)) {
                    return new LocalSpeechStatus(LocalModelState.UNAVAILABLE, localSpeechStartFailureReason, 0);
                }
                return new LocalSpeechStatus(LocalModelState.LOADING, "", 0);
            }
            return switch (pool.state()) {
                case STARTING -> new LocalSpeechStatus(LocalModelState.LOADING, "", 0);
                case AVAILABLE -> new LocalSpeechStatus(LocalModelState.READY, "", 0);
                case UNAVAILABLE -> new LocalSpeechStatus(
                    LocalModelState.UNAVAILABLE,
                    pool.unavailableReason() == null ? "unknown native engine failure" : pool.unavailableReason(),
                    0
                );
                case CLOSING, CLOSED -> new LocalSpeechStatus(LocalModelState.INSTALLED, "", 0);
            };
        }
        return new LocalSpeechStatus(LocalModelState.INSTALLED, "", 0);
    }

    public Path installLocalSpeechModel(
        String modelId,
        LocalSpeechModelInstaller.ProgressListener progressListener,
        java.util.function.BooleanSupplier cancelled
    ) throws IOException {
        synchronized (localModelManagementLock) {
            LocalSpeechModelCatalog.Model model = LocalSpeechModelCatalog.find(modelId)
                .orElseThrow(() -> new IOException("Unknown local speech model: " + modelId));
            long totalBytes = model.files().stream().mapToLong(file -> file.sizeBytes()).sum();
            installingLocalSpeechModelId = modelId;
            localSpeechModelInstallPercent = 0;
            try {
                Path installed = localSpeechModelInstaller.install(modelId, progress -> {
                    long completedBefore = 0;
                    for (LocalSpeechModelCatalog.ModelFile file : model.files()) {
                        if (file.fileName().equals(progress.fileName())) {
                            break;
                        }
                        completedBefore += file.sizeBytes();
                    }
                    localSpeechModelInstallPercent = totalBytes == 0 ? 100 : (int) Math.min(100,
                        (completedBefore + progress.downloadedBytes()) * 100 / totalBytes);
                    if (progressListener != null) {
                        progressListener.onProgress(progress);
                    }
                }, cancelled);
                refreshLocalSpeechEngine();
                return installed;
            } finally {
                installingLocalSpeechModelId = "";
                localSpeechModelInstallPercent = 0;
            }
        }
    }

    public void deleteLocalSpeechModel(String modelId) throws IOException {
        Future<?> deletion;
        try {
            deletion = localEngineLifecycleExecutor.submit(() -> {
                if (modelId.equals(requestedLocalSpeechModelId) || modelId.equals(localSpeechEngineModelId)) {
                    requestedLocalSpeechModelId = "";
                    localUnavailableNoticeModelId.set("");
                    localSpeechStartFailureModelId = "";
                    closeLocalSpeechEnginePool();
                }
                synchronized (localModelManagementLock) {
                    localSpeechModelInstaller.delete(modelId);
                }
                return null;
            });
        } catch (java.util.concurrent.RejectedExecutionException stoppedExecutor) {
            throw new IOException("Local speech model management has stopped.", stoppedExecutor);
        }
        try {
            deletion.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Local speech model deletion was interrupted.", interrupted);
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof IOException ioFailure) {
                throw ioFailure;
            }
            if (cause instanceof RuntimeException runtimeFailure) {
                throw runtimeFailure;
            }
            throw new IOException("Could not delete the local speech model.", cause);
        }
    }

    public enum LocalModelState {
        NOT_SELECTED,
        NOT_INSTALLED,
        DOWNLOADING,
        INSTALLED,
        LOADING,
        READY,
        UNAVAILABLE
    }

    public record LocalSpeechStatus(LocalModelState state, String reason, int progressPercent) {
    }

    public record VoiceDiagnostics(
        boolean enabled,
        boolean voiceChatDetected,
        boolean voiceChatApiCompatible,
        boolean voiceChatConnected,
        String recognitionProvider,
        String localModelId,
        boolean localModelInstalled,
        LocalSpeechStatus localSpeechStatus,
        String apiBaseUrl,
        String apiModel,
        String translationProvider,
        int localLoadedSlots,
        int localMaxSlots,
        long gateAccepted,
        long gateRejected,
        long mutedFrames,
        long outOfRangeFrames,
        long recognized,
        long translated,
        long frameDropped,
        long utteranceDropped,
        long recognitionQueueFull,
        long staleBeforeRecognition,
        long staleBeforeTranslation,
        long translationQueueFull,
        long engineRejected,
        long supersededByNewer,
        long rateLimited
    ) {
    }

    public void disableForUnsupportedVoiceApi() {
        if (compatibilityDisabled) {
            return;
        }
        compatibilityDisabled = true;
        invalidatePendingWork(true);
        notices.add(new VoiceCaptionNotice(VoiceCaptionNotice.Kind.SVC_API_UNSUPPORTED, "voicechat", null));
    }

    public void shutdown() {
        if (stopped) {
            return;
        }
        stopped = true;
        recording = false;
        invalidatePendingWork(true);
        segmentThread.interrupt();
        recognitionScheduler.close();
        languageScheduler.close();
        translationScheduler.close();
        requestedLocalSpeechModelId = "";
        try {
            localEngineLifecycleExecutor.execute(this::closeLocalSpeechEnginePool);
            localEngineLifecycleExecutor.shutdown();
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            closeLocalSpeechEnginePool();
        }
        try {
            segmentThread.join(1_000);
            localEngineLifecycleExecutor.awaitTermination(10, TimeUnit.SECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        shutdown();
    }

    private void segmentLoop() {
        long appliedGeneration = -1;
        Map<String, Long> appliedDiscards = new HashMap<>();
        while (!stopped) {
            Session current = session;
            if (current == null) {
                try {
                    Thread.sleep(50);
                } catch (InterruptedException error) {
                    if (!stopped) {
                        Thread.interrupted();
                    }
                }
                continue;
            }
            notifyLocalEngineUnavailable(current);
            long activeGeneration = generation.get();
            if (activeGeneration != appliedGeneration) {
                segmenter.reset();
                appliedDiscards.clear();
                appliedGeneration = activeGeneration;
            }
            try {
                VoiceAudioFrame frame = incomingAudio.poll(50, TimeUnit.MILLISECONDS);
                if (frame != null) {
                    if (frame.generation() != current.generation || !isAcceptingAudio()) {
                        continue;
                    }
                    AtomicLong discardAt = discardSequences.get(frame.speaker().channelId());
                    long discardSequence = discardAt == null ? 0L : discardAt.get();
                    long lastAppliedDiscard = appliedDiscards.getOrDefault(frame.speaker().channelId(), 0L);
                    if (discardSequence != lastAppliedDiscard) {
                        segmenter.discard(frame.speaker().channelId());
                        appliedDiscards.put(frame.speaker().channelId(), discardSequence);
                    }
                    if (frame.channelSequence() < discardSequence) {
                        continue;
                    }
                    for (VoiceUtterance utterance : segmenter.accept(frame)) {
                        scheduleRecognition(current, utterance.withLanguageHint(current.snapshot.languageHint));
                    }
                }
                for (VoiceUtterance utterance : segmenter.flushExpired(System.nanoTime())) {
                    scheduleRecognition(current, utterance.withLanguageHint(current.snapshot.languageHint));
                }
                notifyLocalEngineUnavailable(current);
            } catch (InterruptedException error) {
                if (!stopped) {
                    Thread.interrupted();
                }
            } catch (RuntimeException error) {
                LOGGER.warn("Voice caption segmentation failed", error);
                segmenter.reset();
            }
        }
        segmenter.reset();
    }

    private void scheduleRecognition(Session requestedSession, VoiceUtterance utterance) {
        if (!isCurrent(requestedSession) || !isAcceptingAudio()) {
            return;
        }
        FairSpeakerQueue.Offer<RecognitionTask> offer = recognitionScheduler.submit(
            VoiceCaptionStore.speakerKey(utterance.speaker()),
            new RecognitionTask(requestedSession, utterance)
        );
        if (offer.dropped() != null) {
            recordUtteranceDrop(recognitionQueueFullCount);
        }
        signalLocalGrowthIfWaiting();
    }

    /**
     * Tells the pool that utterances are queued behind its slots. The recognition stage runs one
     * decode per loaded slot, so waiting work never reaches the pool on its own: the backlog is the
     * only signal that the pool is too small for the speakers that are talking.
     */
    private void signalLocalGrowthIfWaiting() {
        LocalSpeechEnginePool pool = localSpeechEnginePool;
        Session current = session;
        if (pool == null || current == null || !"local".equals(current.snapshot.recognitionSettings.provider())) {
            return;
        }
        // The count is reported even when it is zero: the pool replays the last backlog once a
        // loading slot becomes available, and a stale non-zero value would grow it for nothing.
        pool.growForWaitingWork(recognitionScheduler.waitingCount());
    }

    /**
     * Stage 1: speech to text. Runs on a recognition worker; the local pool decodes one utterance
     * per loaded engine slot, while the API providers run one request per speaker up to the ceiling.
     */
    private void runRecognition(RecognitionTask task) {
        try {
            runRecognitionTask(task);
        } finally {
            // A finished decode frees a slot, but the queue may still hold a backlog that one round
            // cannot drain; re-check before the pool settles on its current size.
            signalLocalGrowthIfWaiting();
        }
    }

    private void runRecognitionTask(RecognitionTask task) {
        Session requestedSession = task.session();
        VoiceUtterance utterance = task.utterance();
        if (!isCurrent(requestedSession) || Thread.currentThread().isInterrupted()) {
            return;
        }
        // The queue already dropped utterances that expired while waiting; this is the last check
        // before a provider call starts.
        if (isStale(utterance)) {
            recordUtteranceDrop(staleBeforeRecognitionCount);
            return;
        }
        // A provider that just answered 429/503 must not receive another request before its
        // Retry-After has passed; waiting here keeps the speaker's place in the queue.
        if (!awaitProviderRecovery(requestedSession, utterance)) {
            return;
        }
        try {
            if (recording) {
                writeRecording(utterance);
            }
            if (!isCurrent(requestedSession) || Thread.currentThread().isInterrupted()) {
                return;
            }
            SpeechRecognitionResult result = requestedSession.recognizer.recognize(utterance);
            if (!isCurrent(requestedSession) || Thread.currentThread().isInterrupted()) {
                return;
            }
            if (result.stale()) {
                // The local pool refused to decode audio that had already outlived its deadline.
                recordUtteranceDrop(staleBeforeRecognitionCount);
                return;
            }
            String text = result.text() == null ? "" : result.text().trim();
            if (text.isBlank()) {
                return;
            }
            recognizedCount.incrementAndGet();
            // A slow provider can finish after the utterance has gone stale; do not show it then.
            if (isStale(utterance)) {
                recordUtteranceDrop(staleBeforeRecognitionCount);
                return;
            }
            String sourceLanguage = LanguageUtil.normalize(result.detectedLanguage());
            if (sourceLanguage.isBlank()) {
                // Stage 2 runs on its own worker so the next utterance can be recognized meanwhile.
                scheduleLanguageDetection(requestedSession, utterance, text);
                return;
            }
            finalizeTranscript(requestedSession, utterance, text, sourceLanguage);
        } catch (SpeechRecognitionException error) {
            if (retryAfterRateLimit(requestedSession, utterance, error.translationFailure())) {
                return;
            }
            if (isCurrent(requestedSession)) {
                notices.add(new VoiceCaptionNotice(
                    VoiceCaptionNotice.Kind.RECOGNITION_FAILED,
                    requestedSession.snapshot.recognitionSettings.provider(),
                    error.translationFailure()
                ));
            }
        } catch (Exception error) {
            if (isCurrent(requestedSession) && !Thread.currentThread().isInterrupted()) {
                TranslationException failure = TranslationException.caused(
                    TranslationException.Kind.UNKNOWN,
                    "Voice caption processing failed.",
                    requestedSession.snapshot.recognitionSettings.provider(),
                    error
                );
                notices.add(new VoiceCaptionNotice(VoiceCaptionNotice.Kind.RECOGNITION_FAILED,
                    requestedSession.snapshot.recognitionSettings.provider(), failure));
            }
        }
    }

    /**
     * Holds the utterance while its provider is paused after a rate limit. Returns false when the
     * utterance went stale or the session was invalidated, so the caller stops without a request.
     */
    private boolean awaitProviderRecovery(Session requestedSession, VoiceUtterance utterance) {
        String provider = requestedSession.snapshot.recognitionSettings.provider();
        long remaining = recognitionRateLimit.remainingMillis(provider);
        if (remaining <= 0) {
            return true;
        }
        rateLimitedCount.incrementAndGet();
        while (remaining > 0) {
            if (!isCurrent(requestedSession) || Thread.currentThread().isInterrupted()) {
                return false;
            }
            if (isStale(utterance)) {
                recordUtteranceDrop(staleBeforeRecognitionCount);
                return false;
            }
            try {
                Thread.sleep(Math.min(remaining, RATE_LIMIT_POLL_MILLIS));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
            remaining = recognitionRateLimit.remainingMillis(provider);
        }
        if (!isCurrent(requestedSession) || Thread.currentThread().isInterrupted()) {
            return false;
        }
        // The last sleep can cross the staleness deadline; sending that audio would spend a request
        // (and rate-limit budget) on a caption that is discarded anyway.
        if (isStale(utterance)) {
            recordUtteranceDrop(staleBeforeRecognitionCount);
            return false;
        }
        return true;
    }

    /**
     * Turns a 429/503 transcription response into a provider-wide pause and puts the utterance back
     * at the front of its speaker queue, so it is retried after the pause instead of being lost.
     * Returns false for every other recognition failure.
     */
    private boolean retryAfterRateLimit(
        Session requestedSession,
        VoiceUtterance utterance,
        TranslationException failure
    ) {
        Duration pause = RecognitionRateLimit.pauseFor(failure);
        if (pause == null) {
            return false;
        }
        recognitionRateLimit.pause(requestedSession.snapshot.recognitionSettings.provider(), pause);
        rateLimitedCount.incrementAndGet();
        LOGGER.debug("Voice recognition was rate limited; pausing submissions for {} ms", pause.toMillis());
        if (!isCurrent(requestedSession)) {
            return true;
        }
        if (isStale(utterance)) {
            recordUtteranceDrop(staleBeforeRecognitionCount);
            return true;
        }
        FairSpeakerQueue.Offer<RecognitionTask> requeued = recognitionScheduler.requeueFront(
            VoiceCaptionStore.speakerKey(utterance.speaker()),
            new RecognitionTask(requestedSession, utterance)
        );
        if (!requeued.accepted() || requeued.dropped() != null) {
            // The retry itself was lost (queue closed) or the queue made room by evicting older work.
            recordUtteranceDrop(recognitionQueueFullCount);
        }
        return true;
    }

    private void scheduleLanguageDetection(Session requestedSession, VoiceUtterance utterance, String text) {
        FairSpeakerQueue.Offer<LanguageTask> offer = languageScheduler.submit(
            VoiceCaptionStore.speakerKey(utterance.speaker()),
            new LanguageTask(requestedSession, utterance, text)
        );
        if (offer.dropped() != null) {
            // The language hint is only an optimization: keep the evicted utterance's transcript
            // instead of losing its caption, and let the translation stage work without a source
            // language. The evicted task can belong to a different speaker than this one, and it
            // may have expired while it waited, so the staleness valve applies before it is shown.
            LanguageTask evicted = offer.dropped();
            if (isStale(evicted.utterance())) {
                recordUtteranceDrop(staleBeforeRecognitionCount);
                return;
            }
            LOGGER.debug("Voice caption language detection queue dropped an utterance; keeping its transcript");
            finalizeTranscript(evicted.session(), evicted.utterance(), evicted.text(), "");
        }
    }

    /**
     * Stage 2: language-ID fallback for providers that return no language. It has its own deadline
     * and its own worker, so it never occupies the recognition slot that the next speaker needs.
     */
    private void runLanguageDetection(LanguageTask task) {
        Session requestedSession = task.session();
        VoiceUtterance utterance = task.utterance();
        if (!isCurrent(requestedSession) || Thread.currentThread().isInterrupted()) {
            return;
        }
        String sourceLanguage = "";
        try {
            sourceLanguage = languageDetectorService.detectLanguageAsync(task.text())
                .get(requestedSession.snapshot.timeoutSeconds, TimeUnit.SECONDS)
                .orElse("");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return;
        } catch (Exception error) {
            LOGGER.debug("Voice caption language detection was unavailable", error);
        }
        if (!isCurrent(requestedSession) || Thread.currentThread().isInterrupted()) {
            return;
        }
        // Detection has its own timeout, so re-check the speech deadline here as well: a delayed
        // fallback must not turn audio that the listener has moved past into a fresh caption.
        if (isStale(utterance)) {
            recordUtteranceDrop(staleBeforeRecognitionCount);
            return;
        }
        finalizeTranscript(requestedSession, utterance, task.text(), LanguageUtil.normalize(sourceLanguage));
    }

    private void finalizeTranscript(
        Session requestedSession,
        VoiceUtterance utterance,
        String text,
        String sourceLanguage
    ) {
        if (!isCurrent(requestedSession) || Thread.currentThread().isInterrupted()) {
            return;
        }
        String target = requestedSession.snapshot.targetLanguage;
        boolean shouldTranslate = requestedSession.snapshot.translate
            && !LanguageUtil.isSameLanguage(sourceLanguage, target);
        VoiceCaption caption = addCaptionIfCurrent(
            requestedSession, utterance, text, sourceLanguage,
            shouldTranslate ? VoiceCaption.State.TRANSLATING : VoiceCaption.State.DONE
        );
        if (caption == null || !shouldTranslate) {
            return;
        }
        long durationMillis = Math.max(1, requestedSession.snapshot.durationSeconds) * 1_000L;
        FairSpeakerQueue.Offer<TranslationTask> offer = translationScheduler.submit(
            VoiceCaptionStore.speakerKey(utterance.speaker()),
            new TranslationTask(
                requestedSession, utterance.id(), text, sourceLanguage, caption.createdAtMillis(), durationMillis
            )
        );
        if (offer.dropped() != null) {
            // A dropped translation keeps the transcript visible without an error marker.
            recordUtteranceDrop(translationQueueFullCount);
            TranslationTask dropped = offer.dropped();
            completeIfCurrent(dropped.session(), dropped.utteranceId(), null, VoiceCaption.State.DONE);
        }
    }

    /**
     * Stage 3: transcript translation. The queue replaces the old "mark ERROR when busy" rule, so a
     * burst of speakers waits its turn instead of losing captions.
     */
    private void runTranslation(TranslationTask task) {
        Session requestedSession = task.session();
        // Captured before the validity check, so an invalidation that lands after this point makes
        // the token stale and the request is refused instead of registering for a dead generation.
        long voiceToken = translationService.voiceLaneToken();
        if (!isCurrent(requestedSession) || Thread.currentThread().isInterrupted()) {
            return;
        }
        if (isCaptionExpired(task.captionCreatedAtMillis(), task.durationMillis(), System.currentTimeMillis())) {
            // The caption already finished displaying; keep the transcript and drop the translation.
            abandonExpiredTranslation(task);
            return;
        }
        // Take a submission slot before touching the shared service. The slot is not this stage's
        // slot: it stays taken until the shared request settles, so repeated invalidation cannot
        // push more and more abandoned requests into the shared queue.
        try {
            translationSlots.acquire();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return;
        }
        // Waiting for a slot can take a while, so re-check before spending it on stale work.
        if (!isCurrent(requestedSession) || Thread.currentThread().isInterrupted()) {
            translationSlots.release();
            return;
        }
        if (isCaptionExpired(task.captionCreatedAtMillis(), task.durationMillis(), System.currentTimeMillis())) {
            translationSlots.release();
            abandonExpiredTranslation(task);
            return;
        }
        CompletableFuture<TranslationResult> future;
        try {
            // The voice lane has its own concurrency, so ten speakers are not serialised behind the
            // chat path's maxConcurrentTranslations pool.
            future = translationService.translateVoice(
                task.text(), requestedSession.snapshot.targetLanguage, task.sourceLanguage(), voiceToken
            );
        } catch (RuntimeException error) {
            translationSlots.release();
            completeIfCurrent(requestedSession, task.utteranceId(), null, VoiceCaption.State.ERROR);
            enqueueFailure(VoiceCaptionNotice.Kind.TRANSLATION_FAILED, requestedSession, error);
            return;
        }
        // The shared request owns the slot from here on: it is released when that request settles,
        // which invalidation now forces by cancelling the voice lane instead of waiting for the
        // abandoned request to time out.
        AtomicBoolean slotReleased = new AtomicBoolean();
        Runnable releaseSlot = () -> {
            if (slotReleased.compareAndSet(false, true)) {
                translationSlots.release();
            }
        };
        future.whenComplete((result, error) -> releaseSlot.run());
        TranslationResult translated;
        try {
            translated = future.get();
        } catch (InterruptedException error) {
            // Invalidation cancelled this stage. A voice-only request was completed by
            // cancelVoiceTranslations(), which already released the slot through whenComplete. A
            // request a chat caller joined keeps running for that caller, so the voice stage gives
            // its slot back here instead of holding it until the chat translation settles; the
            // flag keeps the release to exactly once whichever path runs first.
            releaseSlot.run();
            Thread.currentThread().interrupt();
            return;
        } catch (ExecutionException error) {
            // A cancelled request fails with the cancellation, which is not a caption failure.
            if (!isCurrent(requestedSession)) {
                return;
            }
            completeIfCurrent(requestedSession, task.utteranceId(), null, VoiceCaption.State.ERROR);
            enqueueFailure(VoiceCaptionNotice.Kind.TRANSLATION_FAILED, requestedSession, error.getCause());
            return;
        }
        if (!isCurrent(requestedSession)) {
            return;
        }
        if (translated == null) {
            completeIfCurrent(requestedSession, task.utteranceId(), null, VoiceCaption.State.ERROR);
            enqueueFailure(VoiceCaptionNotice.Kind.TRANSLATION_FAILED, requestedSession, null);
            return;
        }
        if (translated.translatedText() != null && !translated.translatedText().isBlank()) {
            translatedCount.incrementAndGet();
        }
        completeIfCurrent(requestedSession, task.utteranceId(), translated.translatedText(), VoiceCaption.State.DONE);
    }

    private void enqueueFailure(VoiceCaptionNotice.Kind kind, Session requestedSession, Throwable error) {
        TranslationException failure = findTranslationException(error);
        if (failure == null) {
            failure = TranslationException.caused(
                TranslationException.Kind.UNKNOWN, "Voice caption translation failed.",
                requestedSession.snapshot.translationProvider, error
            );
        }
        notices.add(new VoiceCaptionNotice(kind, requestedSession.snapshot.translationProvider, failure));
    }

    private synchronized VoiceCaption addCaptionIfCurrent(
        Session requestedSession,
        VoiceUtterance utterance,
        String text,
        String sourceLanguage,
        VoiceCaption.State state
    ) {
        if (!isCurrent(requestedSession)) {
            return null;
        }
        VoiceCaption caption = captionStore.add(utterance, text, sourceLanguage, state);
        if (caption == null) {
            // The store only returns null for the ordering rule, so this null is the discard that
            // must be counted; an invalidated session returned above without reaching the store.
            recordUtteranceDrop(supersededByNewerCount);
        }
        return caption;
    }

    private synchronized void completeIfCurrent(
        Session requestedSession,
        long utteranceId,
        String translatedText,
        VoiceCaption.State state
    ) {
        if (isCurrent(requestedSession)) {
            captionStore.complete(utteranceId, translatedText, state);
        }
    }

    private static boolean isStale(VoiceUtterance utterance) {
        return isStaleUtterance(utterance, System.nanoTime());
    }

    /**
     * Every utterance that is abandoned is counted twice: once for the stage and reason that
     * dropped it, and once in the aggregate, so both the breakdown and the total stay available.
     */
    private void recordUtteranceDrop(AtomicLong stageCounter) {
        stageCounter.incrementAndGet();
        utteranceDropCount.incrementAndGet();
    }

    /**
     * The recognition deadline runs from the last audio frame of the utterance, not from when the
     * segmenter finalized it or from when a slot became free: a backlog must not keep audio alive
     * that the listener has already moved past.
     */
    static boolean isStaleUtterance(VoiceUtterance utterance, long nowNanos) {
        return nowNanos > staleDeadlineNanos(utterance);
    }

    /**
     * Monotonic ({@link System#nanoTime()}) deadline of an utterance. The local pool checks it while
     * it waits for a slot, so a model that is still loading cannot spend a decode on audio that the
     * service would discard anyway.
     */
    public static long staleDeadlineNanos(VoiceUtterance utterance) {
        return utterance.lastFrameNanos() + STALE_UTTERANCE_NANOS;
    }

    /** A translation is pointless once the caption it belongs to has finished its display time. */
    static boolean isCaptionExpired(long captionCreatedAtMillis, long durationMillis, long nowMillis) {
        return nowMillis - captionCreatedAtMillis >= durationMillis;
    }

    private void onTranslationExpired(TranslationTask task) {
        // A skipped translation keeps the transcript visible and must not look like a failure.
        abandonExpiredTranslation(task);
    }

    private void abandonExpiredTranslation(TranslationTask task) {
        recordUtteranceDrop(staleBeforeTranslationCount);
        completeIfCurrent(task.session(), task.utteranceId(), null, VoiceCaption.State.DONE);
    }

    private void writeRecording(VoiceUtterance utterance) {
        if (!recording) {
            return;
        }
        try {
            byte[] wave = WaveAudio.mono16BitPcm(utterance.pcm16kMono());
            synchronized (recordingLock) {
                if (!recording) {
                    return;
                }
                initializeRecordingCounters();
                if (recordingsWritten >= MAX_RECORDING_COUNT || recordingBytes + wave.length > MAX_RECORDING_BYTES) {
                    recording = false;
                    notices.add(new VoiceCaptionNotice(VoiceCaptionNotice.Kind.RECORDING_LIMIT_REACHED, null, null));
                    return;
                }
                String label = utterance.speaker().label().replaceAll("[^A-Za-z0-9_-]", "_");
                if (label.isBlank()) {
                    label = "unknown";
                }
                String filename = RECORDING_TIMESTAMP.format(LocalDateTime.now()) + "-" + label + "-" + utterance.id() + ".wav";
                Files.write(recordingsDirectory.resolve(filename), wave);
                recordingsWritten++;
                recordingBytes += wave.length;
            }
        } catch (IOException | RuntimeException error) {
            LOGGER.warn("Could not save a voice caption recording", error);
            notices.add(new VoiceCaptionNotice(VoiceCaptionNotice.Kind.RECORDING_FAILED, null, null));
        }
    }

    private void initializeRecordingCounters() throws IOException {
        if (recordingCountersInitialized) {
            return;
        }
        int count = 0;
        long bytes = 0;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(recordingsDirectory, "*.wav")) {
            for (Path path : files) {
                count++;
                bytes += Files.size(path);
            }
        }
        recordingsWritten = count;
        recordingBytes = bytes;
        recordingCountersInitialized = true;
    }

    private void markChannelDiscarded(String channelId) {
        long sequence = channelSequences.computeIfAbsent(channelId, ignored -> new AtomicLong()).incrementAndGet();
        discardSequences.computeIfAbsent(channelId, ignored -> new AtomicLong()).set(sequence);
    }

    private synchronized void invalidatePendingWork(boolean clearCaptions) {
        long nextGeneration = generation.incrementAndGet();
        Session current = session;
        if (current != null) {
            session = new Session(nextGeneration, current.snapshot, current.recognizer, current.configIdentity);
            invalidatedSession.set(null);
        }
        incomingAudio.clear();
        channelSequences.clear();
        discardSequences.clear();
        segmenter.reset();
        invalidateStages();
        if (clearCaptions) {
            captionStore.clear();
        }
    }

    private void clearPendingWork() {
        incomingAudio.clear();
        channelSequences.clear();
        discardSequences.clear();
        segmenter.reset();
        invalidateStages();
    }

    /** Cancels every stage: recognition, language ID, and translation all lose their queues and slots. */
    private void invalidateStages() {
        recognitionScheduler.invalidate();
        languageScheduler.invalidate();
        translationScheduler.invalidate();
        // Interrupting the translation workers only abandons their results: the shared requests keep
        // running on the voice lane and keep their submission slots, so eight slow translations
        // would block the captions of the next generation until they time out. Cancelling them frees
        // the lane and the slots now; requests a chat caller joined are left alone.
        translationService.cancelVoiceTranslations();
    }

    private boolean isCurrent(Session requestedSession) {
        return !stopped && !compatibilityDisabled && session == requestedSession
            && requestedSession.generation == generation.get() && invalidatedSession.get() != requestedSession
            && configManager.get() == requestedSession.configIdentity;
    }

    private SpeechRecognizer createRecognizer(Snapshot snapshot) {
        VoiceRecognitionSettings settings = snapshot.recognitionSettings;
        return switch (settings.provider()) {
            case "local" -> snapshot.enabled && localSpeechModelInstaller.isInstalled(snapshot.localModelId)
                ? new LocalSpeechRecognizer(() -> localSpeechEnginePoolFor(snapshot.localModelId))
                : null;
            case "openai_compatible" -> new OpenAiCompatibleSpeechRecognizer(settings);
            case "gemini" -> new GeminiSpeechRecognizer(settings);
            default -> null;
        };
    }

    private synchronized void refreshLocalSpeechEngine() {
        Session current = session;
        if (current == null || stopped) {
            return;
        }
        configure(current.configIdentity, current.snapshot.targetLanguage);
    }

    private void requestLocalSpeechEngine(Snapshot snapshot) {
        String requestedModelId = snapshot.enabled && "local".equals(snapshot.recognitionSettings.provider())
                && snapshot.localModelId != null && !snapshot.localModelId.isBlank()
                && localSpeechModelInstaller.isInstalled(snapshot.localModelId)
            ? snapshot.localModelId
            : "";
        if (requestedModelId.equals(requestedLocalSpeechModelId)) {
            return;
        }
        requestedLocalSpeechModelId = requestedModelId;
        localUnavailableNoticeModelId.set("");
        localSpeechStartFailureModelId = "";
        localSpeechStartFailureReason = "";
        try {
            localEngineLifecycleExecutor.execute(() -> {
                LocalSpeechEnginePool current = localSpeechEnginePool;
                if (current != null && !requestedModelId.equals(localSpeechEngineModelId)) {
                    closeLocalSpeechEnginePool();
                    current = null;
                }
                if (requestedModelId.isBlank() || stopped || !requestedModelId.equals(requestedLocalSpeechModelId)) {
                    return;
                }
                if (current != null && requestedModelId.equals(localSpeechEngineModelId)) {
                    return;
                }
                if (!localSpeechModelInstaller.isInstalled(requestedModelId)) {
                    return;
                }
                // This lifecycle path opens only a verified, already installed model; downloads require an explicit UI or command action.
                try {
                    LocalSpeechModelCatalog.Model model = LocalSpeechModelCatalog.find(requestedModelId)
                        .orElseThrow(() -> new IllegalArgumentException("Unknown local speech model: " + requestedModelId));
                    LocalSpeechEnginePool pool = new LocalSpeechEnginePool(
                        localSpeechModelInstaller.modelDirectory(requestedModelId),
                        model,
                        localSpeechMaxEngines,
                        ignored -> recordUtteranceDrop(engineRejectedCount),
                        this::onLocalSlotCountChanged
                    );
                    if (stopped || !requestedModelId.equals(requestedLocalSpeechModelId)) {
                        pool.close();
                        return;
                    }
                    pool.setBacklogSupplier(recognitionScheduler::waitingCount);
                    localSpeechEngineModelId = requestedModelId;
                    localSpeechEnginePool = pool;
                    onLocalSlotCountChanged(pool.loadedSlots());
                } catch (LinkageError | RuntimeException failure) {
                    localSpeechStartFailureModelId = requestedModelId;
                    localSpeechStartFailureReason = failure.getMessage() == null
                        ? failure.getClass().getSimpleName()
                        : failure.getMessage();
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Shutdown owns any already loaded pool and no new model should start after it.
        }
    }

    private LocalSpeechEnginePool localSpeechEnginePoolFor(String modelId) {
        LocalSpeechEnginePool pool = localSpeechEnginePool;
        return modelId.equals(requestedLocalSpeechModelId) && modelId.equals(localSpeechEngineModelId)
            ? pool
            : null;
    }

    /**
     * Keeps the recognition stage in step with the pool: the number of loaded slots is the number
     * of decodes that may run at once, and the per-speaker rule still caps each speaker at one.
     */
    private void onLocalSlotCountChanged(int loadedSlots) {
        Session current = session;
        if (current != null && "local".equals(current.snapshot.recognitionSettings.provider())) {
            recognitionScheduler.setParallelism(Math.max(1, loadedSlots));
        }
    }

    private int localRecognitionParallelism() {
        LocalSpeechEnginePool pool = localSpeechEnginePool;
        return Math.max(1, pool == null ? 1 : pool.loadedSlots());
    }

    private void applyLocalMaxEngines(int configuredMaxEngines) {
        localSpeechMaxEngines = configuredMaxEngines;
        LocalSpeechEnginePool pool = localSpeechEnginePool;
        if (pool != null) {
            pool.setMaxSlots(configuredMaxEngines);
        }
    }

    private void notifyLocalEngineUnavailable(Session current) {
        if (!current.snapshot.enabled || !"local".equals(current.snapshot.recognitionSettings.provider())) {
            return;
        }
        String modelId = current.snapshot.localModelId;
        LocalSpeechStatus status = localSpeechModelStatus(modelId);
        if (status.state() != LocalModelState.UNAVAILABLE
            || !localUnavailableNoticeModelId.compareAndSet("", modelId)) {
            return;
        }
        TranslationException failure = TranslationException.classified(
            TranslationException.Kind.UNKNOWN,
            "Local speech recognition is unavailable.",
            "local",
            null,
            null,
            status.reason(),
            null
        );
        // Recognition failures display a single localized notice; the hover detail and settings status carry the native reason.
        notices.add(new VoiceCaptionNotice(VoiceCaptionNotice.Kind.RECOGNITION_FAILED, "local", failure));
    }

    private void closeLocalSpeechEnginePool() {
        LocalSpeechEnginePool pool = localSpeechEnginePool;
        localSpeechEnginePool = null;
        localSpeechEngineModelId = "";
        if (pool != null) {
            // Closes every slot, including one whose model is still loading.
            pool.close();
        }
    }

    private static Thread lowPriorityThread(Runnable runnable, String name) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        thread.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 2));
        return thread;
    }

    private static TranslationException findTranslationException(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof TranslationException translationException) {
                return translationException;
            }
        }
        return null;
    }

    private record RecognitionTask(Session session, VoiceUtterance utterance) {
    }

    private record LanguageTask(Session session, VoiceUtterance utterance, String text) {
    }

    private record TranslationTask(
        Session session,
        long utteranceId,
        String text,
        String sourceLanguage,
        long captionCreatedAtMillis,
        long durationMillis
    ) {
    }

    private static final class Session {
        private final long generation;
        private final Snapshot snapshot;
        private final SpeechRecognizer recognizer;
        private final ChatglotConfig configIdentity;

        private Session(long generation, Snapshot snapshot, SpeechRecognizer recognizer, ChatglotConfig configIdentity) {
            this.generation = generation;
            this.snapshot = snapshot;
            this.recognizer = recognizer;
            this.configIdentity = configIdentity;
        }
    }

    private record Snapshot(
        boolean enabled,
        VoiceRecognitionSettings recognitionSettings,
        String languageHint,
        String targetLanguage,
        boolean translate,
        int durationSeconds,
        boolean showOriginal,
        String displayMode,
        String translationProvider,
        String localModelId,
        int timeoutSeconds
    ) {
        private static Snapshot from(ChatglotConfig config, String resolvedTargetLanguage) {
            boolean enabled = config.enabled && config.voiceCaptionsEnabled;
            VoiceRecognitionSettings recognizer = new VoiceRecognitionSettings(
                config.voiceRecognitionProvider,
                config.voiceApiBaseUrl,
                config.voiceApiKey,
                config.openaiApiKey,
                config.voiceApiModel,
                config.geminiApiKey,
                config.voiceGeminiModel,
                config.requestTimeoutSeconds
            );
            String languageHint = "auto".equalsIgnoreCase(config.voiceSpeechLanguage)
                ? ""
                : config.voiceSpeechLanguage;
            return new Snapshot(
                enabled, recognizer, languageHint, resolvedTargetLanguage,
                config.voiceTranslate, config.voiceCaptionDurationSeconds, config.voiceShowOriginal,
                config.voiceCaptionDisplay, config.provider, config.voiceLocalModelId, config.requestTimeoutSeconds
            );
        }
    }
}

package io.github.chatglot.voice;

import io.github.chatglot.config.ChatglotConfig;
import io.github.chatglot.config.ChatglotConfigManager;
import io.github.chatglot.translation.ChatTranslationService;
import io.github.chatglot.translation.LanguageDetectorService;
import io.github.chatglot.translation.LanguageUtil;
import io.github.chatglot.translation.TranslationException;
import io.github.chatglot.voice.segment.AudioSegmenter;
import io.github.chatglot.voice.stt.GeminiSpeechRecognizer;
import io.github.chatglot.voice.stt.LocalSpeechRecognizer;
import io.github.chatglot.voice.stt.OpenAiCompatibleSpeechRecognizer;
import io.github.chatglot.voice.stt.SpeechRecognitionException;
import io.github.chatglot.voice.stt.SpeechRecognitionResult;
import io.github.chatglot.voice.stt.SpeechRecognizer;
import io.github.chatglot.voice.stt.VoiceRecognitionSettings;
import io.github.chatglot.voice.stt.WaveAudio;
import io.github.chatglot.voice.local.LocalSpeechEngine;
import io.github.chatglot.voice.local.LocalSpeechModelCatalog;
import io.github.chatglot.voice.segment.RmsSpeechActivityDetector;
import io.github.chatglot.voice.local.LocalSpeechModelInstaller;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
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
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class VoiceCaptionService implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("Chatglot/VoiceCaptions");
    private static final int INGRESS_QUEUE_CAPACITY = 512;
    // Startup can hold the recognizer worker; keep this backlog short and discard its oldest utterance when full.
    private static final int RECOGNITION_QUEUE_CAPACITY = 4;
    private static final int MAX_VOICE_TRANSLATIONS_IN_FLIGHT = 2;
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
    private final AtomicLong queueDropCount = new AtomicLong();
    private final AtomicReference<Session> invalidatedSession = new AtomicReference<>();
    private final AtomicInteger translationsInFlight = new AtomicInteger();
    private final AudioSegmenter segmenter;
    private final ThreadPoolExecutor recognitionExecutor;
    // Config callbacks run on the game thread, so installed-model checks, native startup, and release are dispatched here.
    private final java.util.concurrent.ExecutorService localEngineLifecycleExecutor;
    private final Thread segmentThread;
    private final Object recognitionLock = new Object();
    private final Object recordingLock = new Object();
    private final Object localModelManagementLock = new Object();
    private final AtomicReference<String> localUnavailableNoticeModelId = new AtomicReference<>("");
    private volatile Session session;
    private volatile LocalSpeechEngine localSpeechEngine;
    private volatile String localSpeechEngineModelId = "";
    private volatile String requestedLocalSpeechModelId = "";
    private volatile String localSpeechStartFailureModelId = "";
    private volatile String localSpeechStartFailureReason = "";
    private volatile String installingLocalSpeechModelId = "";
    private volatile int localSpeechModelInstallPercent;
    private volatile Thread activeRecognitionThread;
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
        ThreadFactory recognitionFactory = runnable -> lowPriorityThread(runnable, "chatglot-voice-recognition");
        recognitionExecutor = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(RECOGNITION_QUEUE_CAPACITY), recognitionFactory,
            new ThreadPoolExecutor.AbortPolicy()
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
            gateAcceptedCount.get(),
            gateRejectedCount.get(),
            mutedFrameCount.get(),
            outOfRangeFrameCount.get(),
            recognizedCount.get(),
            translatedCount.get(),
            queueDropCount.get()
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
        recognitionExecutor.getQueue().clear();
        Thread active = activeRecognitionThread;
        if (active != null) {
            active.interrupt();
        }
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
        queueDropCount.incrementAndGet();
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
        LocalSpeechEngine engine = localSpeechEngine;
        if (modelId.equals(requestedLocalSpeechModelId)) {
            if (engine == null || !modelId.equals(localSpeechEngineModelId)) {
                if (modelId.equals(localSpeechStartFailureModelId)) {
                    return new LocalSpeechStatus(LocalModelState.UNAVAILABLE, localSpeechStartFailureReason, 0);
                }
                return new LocalSpeechStatus(LocalModelState.LOADING, "", 0);
            }
            return switch (engine.state()) {
                case STARTING -> new LocalSpeechStatus(LocalModelState.LOADING, "", 0);
                case AVAILABLE -> new LocalSpeechStatus(LocalModelState.READY, "", 0);
                case UNAVAILABLE -> new LocalSpeechStatus(
                    LocalModelState.UNAVAILABLE,
                    engine.unavailableReason() == null ? "unknown native engine failure" : engine.unavailableReason(),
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
                    closeLocalSpeechEngine();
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
        long gateAccepted,
        long gateRejected,
        long mutedFrames,
        long outOfRangeFrames,
        long recognized,
        long translated,
        long queueDropped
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
        recognitionExecutor.shutdownNow();
        requestedLocalSpeechModelId = "";
        try {
            localEngineLifecycleExecutor.execute(this::closeLocalSpeechEngine);
            localEngineLifecycleExecutor.shutdown();
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            closeLocalSpeechEngine();
        }
        try {
            segmentThread.join(1_000);
            recognitionExecutor.awaitTermination(1, TimeUnit.SECONDS);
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
        synchronized (recognitionLock) {
            if (!isCurrent(requestedSession) || recognitionExecutor.isShutdown()) {
                return;
            }
            if (recognitionExecutor.getQueue().remainingCapacity() == 0) {
                if (recognitionExecutor.getQueue().poll() != null) {
                    queueDropCount.incrementAndGet();
                }
            }
            try {
                recognitionExecutor.execute(() -> recognize(requestedSession, utterance));
            } catch (RuntimeException error) {
                queueDropCount.incrementAndGet();
                LOGGER.debug("Voice caption recognition queue rejected an utterance", error);
            }
        }
    }

    private void recognize(Session requestedSession, VoiceUtterance utterance) {
        activeRecognitionThread = Thread.currentThread();
        try {
            if (!isCurrent(requestedSession) || Thread.currentThread().isInterrupted()) {
                return;
            }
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
            String text = result.text() == null ? "" : result.text().trim();
            if (text.isBlank()) {
                return;
            }
            recognizedCount.incrementAndGet();
            String sourceLanguage = result.detectedLanguage();
            if (sourceLanguage == null || sourceLanguage.isBlank()) {
                try {
                    sourceLanguage = languageDetectorService.detectLanguageAsync(text)
                        .get(requestedSession.snapshot.timeoutSeconds, TimeUnit.SECONDS)
                        .orElse("");
                } catch (InterruptedException error) {
                    throw error;
                } catch (Exception error) {
                    LOGGER.debug("Voice caption language detection was unavailable", error);
                    sourceLanguage = "";
                }
            }
            sourceLanguage = LanguageUtil.normalize(sourceLanguage);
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
            if (caption == null) {
                return;
            }
            if (!shouldTranslate) {
                return;
            }
            if (!isCurrent(requestedSession) || Thread.currentThread().isInterrupted()) {
                return;
            }
            if (translationsInFlight.incrementAndGet() > MAX_VOICE_TRANSLATIONS_IN_FLIGHT) {
                translationsInFlight.decrementAndGet();
                queueDropCount.incrementAndGet();
                completeIfCurrent(requestedSession, utterance.id(), null, VoiceCaption.State.ERROR);
                return;
            }
            CompletableFuture<?> future;
            try {
                if (!isCurrent(requestedSession) || Thread.currentThread().isInterrupted()) {
                    translationsInFlight.decrementAndGet();
                    return;
                }
                future = translationService.translate(text, target, sourceLanguage, true);
            } catch (RuntimeException error) {
                translationsInFlight.decrementAndGet();
                completeIfCurrent(requestedSession, utterance.id(), null, VoiceCaption.State.ERROR);
                enqueueFailure(VoiceCaptionNotice.Kind.TRANSLATION_FAILED, requestedSession, error);
                return;
            }
            future.whenComplete((translation, error) -> {
                translationsInFlight.decrementAndGet();
                if (!isCurrent(requestedSession)) {
                    return;
                }
                if (error != null || translation == null) {
                    completeIfCurrent(requestedSession, utterance.id(), null, VoiceCaption.State.ERROR);
                    enqueueFailure(VoiceCaptionNotice.Kind.TRANSLATION_FAILED, requestedSession, error);
                } else {
                    var translated = (io.github.chatglot.translation.TranslationResult) translation;
                    if (translated.translatedText() != null && !translated.translatedText().isBlank()) {
                        translatedCount.incrementAndGet();
                    }
                    completeIfCurrent(requestedSession, utterance.id(), translated.translatedText(), VoiceCaption.State.DONE);
                }
            });
        } catch (SpeechRecognitionException error) {
            if (isCurrent(requestedSession)) {
                notices.add(new VoiceCaptionNotice(
                    VoiceCaptionNotice.Kind.RECOGNITION_FAILED,
                    requestedSession.snapshot.recognitionSettings.provider(),
                    error.translationFailure()
                ));
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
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
        } finally {
            activeRecognitionThread = null;
            Thread.interrupted();
        }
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
        return isCurrent(requestedSession)
            ? captionStore.add(utterance, text, sourceLanguage, state)
            : null;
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
        synchronized (recognitionLock) {
            recognitionExecutor.getQueue().clear();
            Thread active = activeRecognitionThread;
            if (active != null) {
                active.interrupt();
            }
        }
        if (clearCaptions) {
            captionStore.clear();
        }
    }

    private void clearPendingWork() {
        incomingAudio.clear();
        channelSequences.clear();
        discardSequences.clear();
        segmenter.reset();
        synchronized (recognitionLock) {
            recognitionExecutor.getQueue().clear();
            Thread active = activeRecognitionThread;
            if (active != null) {
                active.interrupt();
            }
        }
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
                ? new LocalSpeechRecognizer(() -> localSpeechEngineFor(snapshot.localModelId))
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
                LocalSpeechEngine current = localSpeechEngine;
                if (current != null && !requestedModelId.equals(localSpeechEngineModelId)) {
                    closeLocalSpeechEngine();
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
                    LocalSpeechEngine engine = LocalSpeechEngine.start(
                        localSpeechModelInstaller.modelDirectory(requestedModelId), model, queueDropCount::addAndGet
                    );
                    if (stopped || !requestedModelId.equals(requestedLocalSpeechModelId)) {
                        engine.close();
                        return;
                    }
                    localSpeechEngineModelId = requestedModelId;
                    localSpeechEngine = engine;
                } catch (LinkageError | RuntimeException failure) {
                    localSpeechStartFailureModelId = requestedModelId;
                    localSpeechStartFailureReason = failure.getMessage() == null
                        ? failure.getClass().getSimpleName()
                        : failure.getMessage();
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Shutdown owns any already loaded engine and no new model should start after it.
        }
    }

    private LocalSpeechEngine localSpeechEngineFor(String modelId) {
        LocalSpeechEngine engine = localSpeechEngine;
        return modelId.equals(requestedLocalSpeechModelId) && modelId.equals(localSpeechEngineModelId)
            ? engine
            : null;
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

    private void closeLocalSpeechEngine() {
        LocalSpeechEngine engine = localSpeechEngine;
        localSpeechEngine = null;
        localSpeechEngineModelId = "";
        if (engine != null) {
            engine.close();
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

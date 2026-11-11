package io.github.chatglot.voice.local;

import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.LibraryUtils;
import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineOmnilingualAsrCtcModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig;
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One serialized, in-process sherpa-onnx recognizer. JNI creation, decode, stream release,
 * and recognizer release all run on this engine's dedicated thread.
 */
public final class LocalSpeechEngine implements AutoCloseable {
    public enum State {
        STARTING,
        AVAILABLE,
        UNAVAILABLE,
        CLOSING,
        CLOSED
    }

    private static final int SAMPLE_RATE = 16_000;
    private static final int DEFAULT_THREADS = 2;
    private static final int MAX_THREADS = 4;
    // The engine keeps at most one decode behind initialization or active JNI work.
    private static final int ENGINE_QUEUE_CAPACITY = 1;
    private static final Logger LOGGER = LoggerFactory.getLogger("Chatglot/LocalSpeech");
    private static final Set<String> WHISPER_SHORT_HALLUCINATIONS = Set.of(
        "thank you for watching",
        "thanks for watching",
        "thank you for listening",
        "please subscribe",
        "like and subscribe",
        "subscribe",
        "see you next time"
    );

    private final Path modelDirectory;
    private final LocalSpeechModelCatalog.ModelSpec modelSpec;
    private final int numThreads;
    private final LongConsumer droppedTranscriptionListener;
    private final ThreadPoolExecutor engineThread;
    private final Object submissionLock = new Object();
    private final CompletableFuture<Void> initialized = new CompletableFuture<>();
    private final AtomicLong droppedTranscriptions = new AtomicLong();
    // Counts decodes that were accepted but have not returned from JNI yet. A caller that gives up
    // (invalidation interrupts it) does not clear it: the native decode keeps running on the engine
    // thread, so the pool must not start a second decode on the same recognizer.
    private final AtomicInteger pendingDecodes = new AtomicInteger();
    private volatile State state = State.STARTING;
    private volatile String unavailableReason;
    private OfflineRecognizer recognizer;
    private boolean closeSubmitted;
    private Future<?> releaseTask;

    private LocalSpeechEngine(
        Path modelDirectory,
        LocalSpeechModelCatalog.ModelSpec modelSpec,
        int numThreads,
        LongConsumer droppedTranscriptionListener
    ) {
        this.modelDirectory = Objects.requireNonNull(modelDirectory, "modelDirectory").toAbsolutePath().normalize();
        this.modelSpec = Objects.requireNonNull(modelSpec, "modelSpec");
        this.numThreads = Math.clamp(numThreads, 1, MAX_THREADS);
        this.droppedTranscriptionListener = Objects.requireNonNull(droppedTranscriptionListener, "droppedTranscriptionListener");
        this.engineThread = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(ENGINE_QUEUE_CAPACITY),
            task -> {
                Thread thread = new Thread(task, "Chatglot-local-speech-engine");
                thread.setDaemon(true);
                return thread;
            },
            new ThreadPoolExecutor.AbortPolicy()
        );
        engineThread.execute(this::initializeOnEngineThread);
    }

    /** Starts asynchronous model loading on the owned JNI thread; check {@link #state()} for readiness. */
    public static LocalSpeechEngine start(Path modelDirectory, LocalSpeechModelCatalog.Model model, int numThreads) {
        Objects.requireNonNull(model, "model");
        return start(modelDirectory, model.spec(), numThreads);
    }

    public static LocalSpeechEngine start(
        Path modelDirectory,
        LocalSpeechModelCatalog.Model model,
        LongConsumer droppedTranscriptionListener
    ) {
        Objects.requireNonNull(model, "model");
        return start(modelDirectory, model.spec(), DEFAULT_THREADS, droppedTranscriptionListener);
    }

    public static LocalSpeechEngine start(Path modelDirectory, LocalSpeechModelCatalog.Model model) {
        return start(modelDirectory, model, DEFAULT_THREADS);
    }

    public static LocalSpeechEngine start(Path modelDirectory, LocalSpeechModelCatalog.ModelSpec modelSpec, int numThreads) {
        return start(modelDirectory, modelSpec, numThreads, ignored -> {});
    }

    public static LocalSpeechEngine start(
        Path modelDirectory,
        LocalSpeechModelCatalog.ModelSpec modelSpec,
        int numThreads,
        LongConsumer droppedTranscriptionListener
    ) {
        return new LocalSpeechEngine(modelDirectory, modelSpec, numThreads, droppedTranscriptionListener);
    }

    public static LocalSpeechEngine start(Path modelDirectory, LocalSpeechModelCatalog.ModelSpec modelSpec) {
        return start(modelDirectory, modelSpec, DEFAULT_THREADS);
    }

    public State state() {
        return state;
    }

    /** Human-readable state, including the native load or decode failure reason. */
    public String statusDescription() {
        State current = state;
        if (current == State.UNAVAILABLE) {
            return "unavailable: " + (unavailableReason == null ? "unknown native engine failure" : unavailableReason);
        }
        return current.name().toLowerCase(Locale.ROOT);
    }

    public String unavailableReason() {
        return unavailableReason;
    }

    /**
     * True while a decode is queued or running on this engine, including after the waiting caller
     * was interrupted. The pool uses it to keep one recognizer to one native decode at a time.
     */
    public boolean isBusy() {
        return pendingDecodes.get() > 0;
    }

    /** Waits at most the given duration for model initialization and returns the observed state. */
    public State awaitReady(Duration timeout) {
        try {
            initialized.get(Math.max(0L, timeout.toMillis()), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException ignored) {
            // Initialization failures are converted to UNAVAILABLE on the engine thread.
        } catch (TimeoutException ignored) {
            // The caller can poll state again without interrupting the load.
        }
        return state;
    }

    /** Recognizes normalized 16 kHz mono samples. Null language hints request model detection. */
    public LocalTranscript transcribe(float[] samples, String languageHintOrNull) {
        Objects.requireNonNull(samples, "samples");
        float[] stableSamples = samples.clone();
        // Set when the waiting caller gives up. The engine task owns the busy marker and releases
        // it in its own finally, so the marker can never be cleared while a native decode runs.
        AtomicBoolean abandoned = new AtomicBoolean();
        Future<LocalTranscript> result;
        synchronized (submissionLock) {
            if (state == State.CLOSING || state == State.CLOSED || state == State.UNAVAILABLE) {
                return emptyTranscript();
            }
            pendingDecodes.incrementAndGet();
            try {
                result = engineThread.submit(() -> {
                    try {
                        if (abandoned.get()) {
                            return emptyTranscript();
                        }
                        return transcribeOnEngineThread(stableSamples, languageHintOrNull);
                    } finally {
                        pendingDecodes.decrementAndGet();
                    }
                });
            } catch (RejectedExecutionException closing) {
                pendingDecodes.decrementAndGet();
                long dropped = droppedTranscriptions.incrementAndGet();
                droppedTranscriptionListener.accept(1L);
                if (dropped == 1) {
                    LOGGER.warn("Dropping local voice utterances because the bounded engine task queue is full");
                }
                return emptyTranscript();
            }
        }
        try {
            return result.get();
        } catch (InterruptedException interrupted) {
            // Cancelling the future cannot prove the decode has not started: FutureTask.cancel can
            // succeed after run() passed its state check, and the JNI call would then continue while
            // the slot looked free. Mark the queued task instead and let its finally release the
            // marker once the native call (if any) has returned.
            abandoned.set(true);
            Thread.currentThread().interrupt();
            return emptyTranscript();
        } catch (CancellationException cancelled) {
            return emptyTranscript();
        } catch (ExecutionException failure) {
            markUnavailable(failure.getCause());
            return emptyTranscript();
        }
    }

    /** Recognizes signed PCM16 samples by converting them to the normalized float input format. */
    public LocalTranscript transcribe(short[] samples, String languageHintOrNull) {
        Objects.requireNonNull(samples, "samples");
        float[] normalized = new float[samples.length];
        for (int index = 0; index < samples.length; index++) {
            normalized[index] = samples[index] / 32768.0f;
        }
        return transcribe(normalized, languageHintOrNull);
    }

    private void initializeOnEngineThread() {
        try {
            if (state != State.STARTING) {
                return;
            }
            if (!Files.isDirectory(modelDirectory)) {
                throw new IllegalArgumentException("Model directory was not found: " + modelDirectory);
            }
            validateModelFiles();
            // JNI fatal errors such as SIGSEGV or abort cannot be caught in Java and end
            // the game process; this accepted native-library risk is separate from link/load failures.
            LibraryUtils.load();
            recognizer = new OfflineRecognizer(buildRecognizerConfig(null));
            state = State.AVAILABLE;
        } catch (LinkageError | Exception failure) {
            markUnavailable(failure);
        } finally {
            initialized.complete(null);
        }
    }

    private LocalTranscript transcribeOnEngineThread(float[] samples, String languageHint) {
        if (state != State.AVAILABLE || recognizer == null || samples.length == 0) {
            return emptyTranscript();
        }
        OfflineStream stream = null;
        try {
            recognizer.setConfig(buildRecognizerConfig(languageHint));
            stream = recognizer.createStream();
            stream.acceptWaveform(samples, SAMPLE_RATE);
            recognizer.decode(stream);
            var result = recognizer.getResult(stream);
            String text = result.getText();
            String language = emptyToNull(result.getLang());
            if (modelSpec.family() == LocalSpeechModelCatalog.Family.WHISPER
                && shouldSuppressWhisperOutput(samples, text)) {
                return emptyTranscript();
            }
            return new LocalTranscript(text, language);
        } catch (LinkageError | Exception failure) {
            markUnavailable(failure);
            return emptyTranscript();
        } finally {
            if (stream != null) {
                try {
                    stream.release();
                } catch (LinkageError | RuntimeException failure) {
                    markUnavailable(failure);
                }
            }
        }
    }

    private OfflineRecognizerConfig buildRecognizerConfig(String languageHint) {
        Path tokens = modelDirectory.resolve(modelSpec.tokensFile());
        OfflineModelConfig.Builder modelBuilder = OfflineModelConfig.builder()
            .setTokens(tokens.toString())
            .setProvider("cpu")
            .setDebug(false)
            .setNumThreads(numThreads);
        switch (modelSpec.family()) {
            case WHISPER -> {
                String language = whisperLanguage(languageHint);
                OfflineWhisperModelConfig whisper = OfflineWhisperModelConfig.builder()
                    .setEncoder(modelDirectory.resolve(modelSpec.encoderFile()).toString())
                    .setDecoder(modelDirectory.resolve(modelSpec.decoderFile()).toString())
                    .setLanguage(language)
                    .setTask("transcribe")
                    .build();
                modelBuilder.setWhisper(whisper);
            }
            case SENSE_VOICE -> {
                OfflineSenseVoiceModelConfig senseVoice = OfflineSenseVoiceModelConfig.builder()
                    .setModel(modelDirectory.resolve(modelSpec.modelFile()).toString())
                    .setLanguage(senseVoiceLanguage(languageHint))
                    .setInverseTextNormalization(true)
                    .build();
                modelBuilder.setSenseVoice(senseVoice);
            }
            case OMNILINGUAL_CTC -> {
                OfflineOmnilingualAsrCtcModelConfig omnilingual = OfflineOmnilingualAsrCtcModelConfig.builder()
                    .setModel(modelDirectory.resolve(modelSpec.modelFile()).toString())
                    .build();
                modelBuilder.setOmnilingual(omnilingual);
            }
            case NEMO_TRANSDUCER -> {
                // NeMo transducers take no language hint: OfflineTransducerModelConfig has no
                // language field, and Parakeet identifies the language internally. sherpa-onnx
                // reports no language ID for this family either, so the transcript language stays
                // null and the caller's text language detection applies.
                OfflineTransducerModelConfig transducer = OfflineTransducerModelConfig.builder()
                    .setEncoder(modelDirectory.resolve(modelSpec.encoderFile()).toString())
                    .setDecoder(modelDirectory.resolve(modelSpec.decoderFile()).toString())
                    .setJoiner(modelDirectory.resolve(modelSpec.joinerFile()).toString())
                    .build();
                modelBuilder.setTransducer(transducer).setModelType("nemo_transducer");
            }
        }
        FeatureConfig feature = FeatureConfig.builder().setSampleRate(SAMPLE_RATE).setFeatureDim(80).build();
        return OfflineRecognizerConfig.builder()
            .setFeatureConfig(feature)
            .setOfflineModelConfig(modelBuilder.build())
            .build();
    }

    private void validateModelFiles() {
        requireFile(modelSpec.tokensFile());
        switch (modelSpec.family()) {
            case WHISPER -> {
                requireFile(modelSpec.encoderFile());
                requireFile(modelSpec.decoderFile());
            }
            case SENSE_VOICE, OMNILINGUAL_CTC -> requireFile(modelSpec.modelFile());
            case NEMO_TRANSDUCER -> {
                requireFile(modelSpec.encoderFile());
                requireFile(modelSpec.decoderFile());
                requireFile(modelSpec.joinerFile());
            }
        }
    }

    private void requireFile(String fileName) {
        if (fileName == null || !Files.isRegularFile(modelDirectory.resolve(fileName))) {
            throw new IllegalArgumentException("Required model file was not found: " + fileName);
        }
    }

    private void markUnavailable(Throwable failure) {
        synchronized (submissionLock) {
            if (state == State.CLOSING || state == State.CLOSED) {
                return;
            }
            Throwable cause = failure;
            while (cause.getCause() != null && (cause instanceof ExceptionInInitializerError || cause instanceof java.util.concurrent.ExecutionException)) {
                cause = cause.getCause();
            }
            String message = cause.getMessage();
            unavailableReason = message == null || message.isBlank() ? cause.getClass().getSimpleName() : message;
            state = State.UNAVAILABLE;
        }
    }

    private static boolean shouldSuppressWhisperOutput(float[] samples, String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        if (samples.length >= SAMPLE_RATE * 2) {
            return false;
        }
        String normalized = text.toLowerCase(Locale.ROOT)
            .replaceAll("[^\\p{L}\\p{N}]+", " ")
            .trim();
        return WHISPER_SHORT_HALLUCINATIONS.contains(normalized);
    }

    private static String whisperLanguage(String hint) {
        String language = primaryLanguage(hint);
        if (language.equals("auto")) {
            // The settings dropdown stores "auto"; Whisper expects an empty language to detect.
            return "";
        }
        if (language.equals("jp")) {
            return "ja";
        }
        if (language.equals("yue")) {
            // The bundled Whisper encoders have no yue token, so Cantonese falls back to Chinese.
            return "zh";
        }
        return language;
    }

    private static String senseVoiceLanguage(String hint) {
        String language = primaryLanguage(hint);
        if (language.equals("yue") || language.equals("zh-yue")) {
            return "yue";
        }
        // An empty hint requests SenseVoice auto-detection for unsupported API or legacy codes.
        return switch (language) {
            case "zh", "en", "ja", "ko" -> language;
            default -> "";
        };
    }

    private static String primaryLanguage(String hint) {
        if (hint == null || hint.isBlank()) {
            return "";
        }
        String normalized = hint.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        if (normalized.equals("zh-yue") || normalized.startsWith("yue-")) {
            return "yue";
        }
        return normalized.split("-", 2)[0];
    }

    private static String emptyToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static LocalTranscript emptyTranscript() {
        return new LocalTranscript("", null);
    }

    @Override
    public void close() {
        Future<?> release;
        synchronized (submissionLock) {
            if (!closeSubmitted) {
                closeSubmitted = true;
                state = State.CLOSING;
                // Queued decodes are dropped so the release task fits in the one-slot queue. The
                // busy marker is left alone: a cancelled task may already be running its native
                // call, and a closed engine is never dispatched to again.
                for (Runnable queuedTask : engineThread.getQueue()) {
                    if (queuedTask instanceof Future<?> queuedFuture) {
                        queuedFuture.cancel(false);
                        engineThread.remove(queuedTask);
                    }
                }
                releaseTask = engineThread.submit(this::releaseOnEngineThread);
                engineThread.shutdown();
            }
            release = releaseTask;
        }
        try {
            release.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException failure) {
            markUnavailable(failure.getCause());
        } catch (RejectedExecutionException ignored) {
            state = State.CLOSED;
        }
    }

    private void releaseOnEngineThread() {
        try {
            if (recognizer != null) {
                recognizer.release();
            }
        } catch (LinkageError | RuntimeException failure) {
            unavailableReason = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
        } finally {
            recognizer = null;
            state = State.CLOSED;
        }
    }
}

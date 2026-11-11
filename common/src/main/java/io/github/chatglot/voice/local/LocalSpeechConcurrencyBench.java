package io.github.chatglot.voice.local;

import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.LibraryUtils;
import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineOmnilingualAsrCtcModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig;
import io.github.chatglot.voice.segment.SpeechAudioProcessor;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Dev-only throughput bench for several simultaneous local speakers. Not used by the mod at runtime.
 *
 * <p>Speakers submit utterances at the moment their speech ends, so the timeline models real use. Every
 * configuration runs the same clip order, so the rows are comparable. The bench owns the queue in front of
 * each engine and feeds it serially, which avoids {@link LocalSpeechEngine}'s single-slot queue dropping
 * utterances before they can be measured.
 */
public final class LocalSpeechConcurrencyBench {
    private static final int SAMPLE_RATE = LocalSpeechBench.SAMPLE_RATE;
    private static final double DEADLINE_SECONDS = 8.0;
    private static final int[] SPEAKER_COUNTS = {1, 3, 5, 10};
    private static final int[] SHORT_UTTERANCE_MILLIS = {1_200, 1_500, 1_800};
    private static final long BATCH_FILL_NANOS = 20_000_000L;
    private static final long RSS_SAMPLE_MILLIS = 500L;

    private LocalSpeechConcurrencyBench() {}

    public static void main(String[] args) throws Exception {
        if (args.length < 2 || args.length > 4) {
            throw new IllegalArgumentException(
                "Usage: concurrency <modelDir> <manifest.tsv> [utterancesPerSpeaker=3] [results.tsv]"
            );
        }
        Path modelDirectory = Path.of(args[0]).toAbsolutePath().normalize();
        Path manifest = Path.of(args[1]).toAbsolutePath().normalize();
        int utterancesPerSpeaker = args.length >= 3 ? Integer.parseInt(args[2]) : 3;
        Path resultFile = args.length >= 4 ? Path.of(args[3]).toAbsolutePath().normalize() : null;
        if (!Files.isDirectory(modelDirectory)) {
            throw new IllegalArgumentException("Model directory was not found: " + modelDirectory);
        }
        if (utterancesPerSpeaker < 1) {
            throw new IllegalArgumentException("utterancesPerSpeaker must be positive");
        }
        LocalSpeechModelCatalog.ModelSpec modelSpec = LocalSpeechModelCatalog.inferSpecForDirectory(modelDirectory)
            .orElseThrow(() -> new IllegalArgumentException("Unsupported model directory: " + modelDirectory));
        String modelName = modelDirectory.getFileName().toString();

        // The engine loads the native library during initialization; the batch comparison bypasses the
        // engine, so load it once here as well (the loader is idempotent).
        LibraryUtils.load();

        List<Clip> fullClips = loadClips(manifest);
        List<Clip> shortClips = cutShortClips(fullClips);
        MachineInfo machine = MachineInfo.detect();
        System.out.printf(
            Locale.ROOT,
            "MACHINE\t%s\t%d\t%d\t%d%n",
            machine.cpuModel(),
            machine.physicalCores(),
            machine.logicalCores(),
            Runtime.getRuntime().availableProcessors()
        );
        System.out.printf(
            Locale.ROOT,
            "BENCH\tmodel=%s\tfamily=%s\tclips=%d\tutterancesPerSpeaker=%d\tdeadline=%.1f%n",
            modelName,
            modelSpec.family(),
            fullClips.size(),
            utterancesPerSpeaker,
            DEADLINE_SECONDS
        );

        if (resultFile != null) {
            Path parent = resultFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        }
        try (BufferedWriter writer = resultFile == null
            ? null
            : Files.newBufferedWriter(resultFile, StandardCharsets.UTF_8)) {
            if (writer != null) {
                writer.write(
                    "row\tmodel\tconfig\tengines\tthreads\tbatch\tspeakers\tpattern\ttasks\tutterances_per_second"
                        + "\tqueue_p50\tqueue_p95\tqueue_p99\tdecode_p50\tdecode_p95\tdecode_p99"
                        + "\tend_to_end_p50\tend_to_end_p95\tend_to_end_p99\tmiss_rate_8s\trss_peak_mib\tcpu_percent\twall_seconds"
                );
                writer.newLine();
            }
            try (RssSampler rss = RssSampler.start()) {
                for (Configuration configuration : configurations(modelSpec.family())) {
                    runConfiguration(
                        modelName,
                        configuration,
                        modelDirectory,
                        modelSpec,
                        fullClips,
                        shortClips,
                        utterancesPerSpeaker,
                        rss,
                        writer
                    );
                }
            }
        }
        if (resultFile != null) {
            System.out.println("RESULTS\t" + resultFile);
        }
    }

    private static List<Configuration> configurations(LocalSpeechModelCatalog.Family family) {
        List<Configuration> configurations = new ArrayList<>(List.of(
            new Configuration("1engine-1thread", 1, 1, 1),
            new Configuration("1engine-2threads", 1, 2, 1),
            new Configuration("1engine-4threads", 1, 4, 1),
            new Configuration("2engines-1thread", 2, 1, 1),
            new Configuration("2engines-2threads", 2, 2, 1)
        ));
        if (family == LocalSpeechModelCatalog.Family.SENSE_VOICE) {
            // Only SenseVoice can batch; Whisper's DecodeStreams still decodes stream by stream and the
            // Omnilingual CTC implementation disables batching entirely.
            configurations.add(new Configuration("1engine-2threads-batch4", 1, 2, 4));
            configurations.add(new Configuration("1engine-4threads-batch4", 1, 4, 4));
        }
        return configurations;
    }

    private static void runConfiguration(
        String modelName,
        Configuration configuration,
        Path modelDirectory,
        LocalSpeechModelCatalog.ModelSpec modelSpec,
        List<Clip> fullClips,
        List<Clip> shortClips,
        int utterancesPerSpeaker,
        RssSampler rss,
        BufferedWriter writer
    ) throws Exception {
        AtomicInteger completed = new AtomicInteger();
        AtomicInteger rotation = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        List<EngineWorker> workers = new ArrayList<>();
        List<AutoCloseable> resources = new ArrayList<>();
        long loadStarted = System.nanoTime();
        try {
            if (configuration.batchStreams() > 1) {
                BatchDecoder decoder = new BatchDecoder(modelDirectory, modelSpec, configuration.threadsPerEngine());
                resources.add(decoder);
                workers.add(new EngineWorker(
                    "bench-batch", decoder, configuration.batchStreams(), completed, failure
                ));
            } else {
                for (int index = 0; index < configuration.engines(); index++) {
                    LocalSpeechEngine engine = LocalSpeechEngine.start(
                        modelDirectory, modelSpec, configuration.threadsPerEngine()
                    );
                    resources.add(engine);
                    if (engine.awaitReady(Duration.ofMinutes(10)) != LocalSpeechEngine.State.AVAILABLE) {
                        throw new IllegalStateException(
                            configuration.label() + ": engine unavailable: " + engine.statusDescription()
                        );
                    }
                    workers.add(new EngineWorker(
                        "bench-engine-" + index, serialDecoder(engine), 1, completed, failure
                    ));
                }
            }
            double loadSeconds = LocalSpeechBench.elapsedSeconds(loadStarted);
            System.out.printf(
                Locale.ROOT,
                "CONFIG_LOAD\t%s\t%s\t%.2f\t%.1f%n",
                modelName,
                configuration.label(),
                loadSeconds,
                rss.currentMiB()
            );

            // One warmup decode per worker keeps first-call native initialization out of the timings.
            for (EngineWorker worker : workers) {
                worker.submit(new Task(fullClips.getFirst()));
            }
            awaitCompletion(completed, workers.size(), Duration.ofMinutes(10), failure);
            completed.set(0);

            List<Task> realisticTasks = new ArrayList<>();
            List<Scenario> realisticScenarios = new ArrayList<>();
            rss.resetPeak();
            long realisticCpuStarted = -1L;
            long realisticCpuEnded = -1L;
            for (int speakers : SPEAKER_COUNTS) {
                for (Pattern pattern : Pattern.values()) {
                    // The backlog scenario needs many queued utterances to expose capacity, so it runs at the
                    // largest speaker count only.
                    if (pattern == Pattern.BACKLOG && speakers != SPEAKER_COUNTS[SPEAKER_COUNTS.length - 1]) {
                        continue;
                    }
                    completed.set(0);
                    ConcurrentLinkedQueue<Task> tasks = new ConcurrentLinkedQueue<>();
                    List<Thread> threads = new ArrayList<>();
                    for (int speaker = 0; speaker < speakers; speaker++) {
                        Speaker runnable = new Speaker(
                            speaker, pattern, utterancesPerSpeaker, fullClips, shortClips, workers, tasks, rotation
                        );
                        Thread thread = new Thread(runnable, "bench-speaker-" + speaker);
                        thread.setDaemon(true);
                        threads.add(thread);
                    }
                    long scenarioCpuStarted = processCpuNanos();
                    long scenarioStarted = System.nanoTime();
                    for (Thread thread : threads) {
                        thread.start();
                    }
                    for (Thread thread : threads) {
                        thread.join();
                    }
                    awaitCompletion(completed, speakers * utterancesPerSpeaker, Duration.ofMinutes(30), failure);
                    long scenarioEnded = System.nanoTime();
                    long scenarioCpuEnded = processCpuNanos();
                    List<Task> scenarioTasks = new ArrayList<>(tasks);
                    Scenario scenario = Scenario.of(
                        speakers,
                        pattern,
                        scenarioTasks,
                        scenarioStarted,
                        scenarioEnded,
                        cpuPercent(scenarioCpuStarted, scenarioCpuEnded, scenarioEnded - scenarioStarted)
                    );
                    if (pattern.realTime()) {
                        // The deliberate overload scenario is reported on its own and stays out of the
                        // per-configuration aggregate, which models realistic speaker traffic.
                        if (realisticCpuStarted < 0L) {
                            realisticCpuStarted = scenarioCpuStarted;
                        }
                        realisticCpuEnded = scenarioCpuEnded;
                        realisticScenarios.add(scenario);
                        realisticTasks.addAll(scenarioTasks);
                    }
                    // Emit each scenario as it finishes so a long run reports progress.
                    emit(writer, "SCENARIO", modelName, configuration, scenario, rss.peakMiB());
                }
            }
            double configRssPeak = rss.peakMiB();
            long realisticStarted = minStart(realisticScenarios);
            long realisticEnded = maxEnd(realisticScenarios);
            double configCpuPercent = cpuPercent(
                realisticCpuStarted, realisticCpuEnded, realisticEnded - realisticStarted
            );

            emit(
                writer,
                "CONFIG",
                modelName,
                configuration,
                aggregate(realisticScenarios, realisticTasks, configCpuPercent),
                configRssPeak
            );
        } finally {
            for (EngineWorker worker : workers) {
                worker.close();
            }
            for (AutoCloseable resource : resources) {
                try {
                    resource.close();
                } catch (Exception releaseFailure) {
                    System.err.println("Failed to release benchmark resource: " + releaseFailure);
                }
            }
        }
    }

    private static Scenario aggregate(
        List<Scenario> scenarios,
        List<Task> allTasks,
        double cpuPercent
    ) {
        // The realistic window is exactly the span from the first to the last realistic scenario.
        return Scenario.of(0, null, allTasks, minStart(scenarios), maxEnd(scenarios), cpuPercent);
    }

    private static long minStart(List<Scenario> scenarios) {
        return scenarios.stream().mapToLong(Scenario::startedNanos).min().orElse(0L);
    }

    private static long maxEnd(List<Scenario> scenarios) {
        return scenarios.stream().mapToLong(Scenario::endedNanos).max().orElse(0L);
    }

    private static void emit(
        BufferedWriter writer,
        String row,
        String modelName,
        Configuration configuration,
        Scenario scenario,
        double rssPeakMiB
    ) throws IOException {
        String line = String.join(
            "\t",
            row,
            modelName,
            configuration.label(),
            Integer.toString(configuration.engines()),
            Integer.toString(configuration.threadsPerEngine()),
            Integer.toString(configuration.batchStreams()),
            scenario.speakers() == 0 ? "all" : Integer.toString(scenario.speakers()),
            scenario.pattern() == null ? "all" : scenario.pattern().name().toLowerCase(Locale.ROOT),
            Integer.toString(scenario.taskCount()),
            format("%.3f", scenario.utterancesPerSecond()),
            format("%.3f", scenario.queueWaitP50()),
            format("%.3f", scenario.queueWaitP95()),
            format("%.3f", scenario.queueWaitP99()),
            format("%.3f", scenario.decodeP50()),
            format("%.3f", scenario.decodeP95()),
            format("%.3f", scenario.decodeP99()),
            format("%.3f", scenario.endToEndP50()),
            format("%.3f", scenario.endToEndP95()),
            format("%.3f", scenario.endToEndP99()),
            format("%.4f", scenario.missRate()),
            format("%.1f", rssPeakMiB),
            format("%.0f", scenario.cpuPercent()),
            format("%.1f", scenario.wallSeconds())
        );
        System.out.println(line);
        if (writer != null) {
            writer.write(line);
            writer.newLine();
            writer.flush();
        }
    }

    private static String format(String pattern, double value) {
        return Double.isFinite(value) ? String.format(Locale.ROOT, pattern, value) : "n/a";
    }

    private static WorkerDecoder serialDecoder(LocalSpeechEngine engine) {
        return tasks -> {
            for (Task task : tasks) {
                // A null hint requests model language detection, matching the mod's default speech setting.
                engine.transcribe(task.clip.samples(), null);
                if (engine.state() != LocalSpeechEngine.State.AVAILABLE) {
                    // transcribe() returns an empty transcript instead of throwing once the engine fails.
                    throw new IllegalStateException(
                        "Local speech engine became unavailable: " + engine.statusDescription()
                    );
                }
            }
        };
    }

    private static List<Clip> loadClips(Path manifest) throws Exception {
        List<LocalSpeechBench.Utterance> utterances = LocalSpeechBench.readManifest(manifest);
        List<Clip> clips = new ArrayList<>();
        for (LocalSpeechBench.Utterance utterance : utterances) {
            Optional<short[]> processed = SpeechAudioProcessor.process(
                LocalSpeechBench.readPcm16MonoWav(utterance.path())
            );
            if (processed.isEmpty()) {
                continue;
            }
            short[] samples = processed.get();
            clips.add(new Clip(utterance.language(), samples, samples.length / (double) SAMPLE_RATE));
        }
        if (clips.isEmpty()) {
            throw new IOException("No clip survived the production speech gate: " + manifest);
        }
        return clips;
    }

    /** Cuts the already gated clips to 1.2-1.8 s so burst traffic has short utterances. */
    private static List<Clip> cutShortClips(List<Clip> clips) {
        List<Clip> shortClips = new ArrayList<>(clips.size());
        for (int index = 0; index < clips.size(); index++) {
            Clip clip = clips.get(index);
            int millis = SHORT_UTTERANCE_MILLIS[index % SHORT_UTTERANCE_MILLIS.length];
            int length = Math.min(clip.samples().length, SAMPLE_RATE * millis / 1_000);
            shortClips.add(new Clip(clip.language(), Arrays.copyOf(clip.samples(), length), length / (double) SAMPLE_RATE));
        }
        return shortClips;
    }

    /**
     * Picks the least loaded worker, counting queued and in-flight work. The rotation makes equal loads alternate
     * instead of always favouring the first worker.
     */
    private static EngineWorker leastLoaded(List<EngineWorker> workers, AtomicInteger rotation) {
        int start = Math.floorMod(rotation.getAndIncrement(), workers.size());
        EngineWorker best = workers.get(start);
        for (int offset = 1; offset < workers.size(); offset++) {
            EngineWorker candidate = workers.get((start + offset) % workers.size());
            if (candidate.load() < best.load()) {
                best = candidate;
            }
        }
        return best;
    }

    private static void awaitCompletion(
        AtomicInteger completed,
        int expected,
        Duration timeout,
        AtomicReference<Throwable> failure
    ) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (completed.get() < expected) {
            Throwable recorded = failure.get();
            if (recorded != null) {
                throw new IllegalStateException("Benchmark decode failed; results are invalid", recorded);
            }
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("Benchmark finished only " + completed.get() + " of " + expected + " decodes");
            }
            Thread.sleep(5L);
        }
        Throwable recorded = failure.get();
        if (recorded != null) {
            throw new IllegalStateException("Benchmark decode failed; results are invalid", recorded);
        }
    }

    private static double endToEndSeconds(Task task) {
        return (task.doneNanos - task.submitNanos) / 1_000_000_000.0;
    }

    private static long processCpuNanos() {
        return ProcessHandle.current().info().totalCpuDuration().map(Duration::toNanos).orElse(-1L);
    }

    private static double cpuPercent(long startedNanos, long endedNanos, long wallNanos) {
        if (startedNanos < 0L || endedNanos < 0L || wallNanos <= 0L) {
            return Double.NaN;
        }
        return (endedNanos - startedNanos) * 100.0 / wallNanos;
    }

    private static double[] percentiles(double[] values) {
        if (values.length == 0) {
            return new double[] {Double.NaN, Double.NaN, Double.NaN};
        }
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        return new double[] {percentile(sorted, 0.50), percentile(sorted, 0.95), percentile(sorted, 0.99)};
    }

    private static double percentile(double[] sorted, double fraction) {
        int index = (int) Math.ceil(fraction * sorted.length) - 1;
        return sorted[Math.min(Math.max(index, 0), sorted.length - 1)];
    }

    /**
     * Mirrors {@code LocalSpeechEngine.buildRecognizerConfig}: the engine does not expose its recognizer and
     * the batch comparison needs an identically configured one.
     */
    private static OfflineRecognizerConfig buildRecognizerConfig(
        Path modelDirectory,
        LocalSpeechModelCatalog.ModelSpec modelSpec,
        int numThreads
    ) {
        OfflineModelConfig.Builder modelBuilder = OfflineModelConfig.builder()
            .setTokens(modelDirectory.resolve(modelSpec.tokensFile()).toString())
            .setProvider("cpu")
            .setDebug(false)
            .setNumThreads(numThreads);
        switch (modelSpec.family()) {
            case WHISPER -> modelBuilder.setWhisper(OfflineWhisperModelConfig.builder()
                .setEncoder(modelDirectory.resolve(modelSpec.encoderFile()).toString())
                .setDecoder(modelDirectory.resolve(modelSpec.decoderFile()).toString())
                .setLanguage("")
                .setTask("transcribe")
                .build());
            case SENSE_VOICE -> modelBuilder.setSenseVoice(OfflineSenseVoiceModelConfig.builder()
                .setModel(modelDirectory.resolve(modelSpec.modelFile()).toString())
                .setLanguage("")
                .setInverseTextNormalization(true)
                .build());
            case OMNILINGUAL_CTC -> modelBuilder.setOmnilingual(OfflineOmnilingualAsrCtcModelConfig.builder()
                .setModel(modelDirectory.resolve(modelSpec.modelFile()).toString())
                .build());
        }
        FeatureConfig feature = FeatureConfig.builder().setSampleRate(SAMPLE_RATE).setFeatureDim(80).build();
        return OfflineRecognizerConfig.builder()
            .setFeatureConfig(feature)
            .setOfflineModelConfig(modelBuilder.build())
            .build();
    }

    private enum Pattern {
        BURSTS,
        CONTINUOUS,
        MIXED,
        /** Every speaker submits at once, which measures decode capacity instead of the offered load. */
        BACKLOG;

        Clip pick(List<Clip> fullClips, List<Clip> shortClips, int speaker, int utterance) {
            int index = Math.floorMod(speaker * 7 + utterance * 3 + ordinal() * 5, fullClips.size());
            return switch (this) {
                case BURSTS -> shortClips.get(index);
                case CONTINUOUS, BACKLOG -> fullClips.get(index);
                case MIXED -> utterance % 2 == 0 ? fullClips.get(index) : shortClips.get(index);
            };
        }

        boolean realTime() {
            return this != BACKLOG;
        }

        double gapSeconds(int utterance) {
            return switch (this) {
                case BURSTS -> utterance % 3 == 2 ? 3.0 : 0.6;
                case CONTINUOUS -> 0.15;
                case MIXED -> 1.0;
                case BACKLOG -> 0.0;
            };
        }
    }

    private record Configuration(String label, int engines, int threadsPerEngine, int batchStreams) {}

    private record Clip(String language, short[] samples, double seconds) {}

    private record Scenario(
        int speakers,
        Pattern pattern,
        int taskCount,
        double utterancesPerSecond,
        double queueWaitP50,
        double queueWaitP95,
        double queueWaitP99,
        double decodeP50,
        double decodeP95,
        double decodeP99,
        double endToEndP50,
        double endToEndP95,
        double endToEndP99,
        double missRate,
        double cpuPercent,
        double wallSeconds,
        long startedNanos,
        long endedNanos
    ) {
        static Scenario of(int speakers, Pattern pattern, List<Task> tasks, long startedNanos, long endedNanos, double cpuPercent) {
            double[] queueWait = new double[tasks.size()];
            double[] decode = new double[tasks.size()];
            double[] endToEnd = new double[tasks.size()];
            int missed = 0;
            for (int index = 0; index < tasks.size(); index++) {
                Task task = tasks.get(index);
                queueWait[index] = (task.dequeueNanos - task.submitNanos) / 1_000_000_000.0;
                decode[index] = (task.doneNanos - task.dequeueNanos) / 1_000_000_000.0;
                endToEnd[index] = endToEndSeconds(task);
                if (endToEnd[index] > DEADLINE_SECONDS) {
                    missed++;
                }
            }
            double[] queue = percentiles(queueWait);
            double[] decodePercentiles = percentiles(decode);
            double[] endToEndPercentiles = percentiles(endToEnd);
            double wallSeconds = (endedNanos - startedNanos) / 1_000_000_000.0;
            double utterancesPerSecond = wallSeconds <= 0.0 ? Double.NaN : tasks.size() / wallSeconds;
            return new Scenario(
                speakers,
                pattern,
                tasks.size(),
                utterancesPerSecond,
                queue[0],
                queue[1],
                queue[2],
                decodePercentiles[0],
                decodePercentiles[1],
                decodePercentiles[2],
                endToEndPercentiles[0],
                endToEndPercentiles[1],
                endToEndPercentiles[2],
                tasks.isEmpty() ? Double.NaN : missed / (double) tasks.size(),
                cpuPercent,
                wallSeconds,
                startedNanos,
                endedNanos
            );
        }
    }

    private static final class Task {
        private final Clip clip;
        private volatile long submitNanos;
        private volatile long dequeueNanos;
        private volatile long doneNanos;

        private Task(Clip clip) {
            this.clip = clip;
        }
    }

    private interface WorkerDecoder {
        void decode(List<Task> tasks) throws Exception;
    }

    private static final class Speaker implements Runnable {
        private final int index;
        private final Pattern pattern;
        private final int utterances;
        private final List<Clip> fullClips;
        private final List<Clip> shortClips;
        private final List<EngineWorker> workers;
        private final ConcurrentLinkedQueue<Task> tasks;
        private final AtomicInteger rotation;

        private Speaker(
            int index,
            Pattern pattern,
            int utterances,
            List<Clip> fullClips,
            List<Clip> shortClips,
            List<EngineWorker> workers,
            ConcurrentLinkedQueue<Task> tasks,
            AtomicInteger rotation
        ) {
            this.index = index;
            this.pattern = pattern;
            this.utterances = utterances;
            this.fullClips = fullClips;
            this.shortClips = shortClips;
            this.workers = workers;
            this.tasks = tasks;
            this.rotation = rotation;
        }

        @Override
        public void run() {
            for (int utterance = 0; utterance < utterances; utterance++) {
                Clip clip = pattern.pick(fullClips, shortClips, index, utterance);
                if (pattern.realTime()) {
                    // The utterance occupies real time, so it is submitted exactly when its speech ends.
                    pause(clip.seconds());
                }
                Task task = new Task(clip);
                task.submitNanos = System.nanoTime();
                tasks.add(task);
                leastLoaded(workers, rotation).submit(task);
                if (pattern.realTime()) {
                    // The gap is silence before the speaker's next utterance, not extra decode latency.
                    pause(pattern.gapSeconds(utterance));
                }
            }
        }
    }

    private static final class EngineWorker implements AutoCloseable {
        private final BlockingQueue<Task> queue = new LinkedBlockingQueue<>();
        private final WorkerDecoder decoder;
        private final int maxBatch;
        private final AtomicInteger completed;
        private final AtomicInteger inFlight = new AtomicInteger();
        private final AtomicReference<Throwable> failure;
        private final Thread thread;
        private volatile boolean stopping;

        private EngineWorker(
            String name,
            WorkerDecoder decoder,
            int maxBatch,
            AtomicInteger completed,
            AtomicReference<Throwable> failure
        ) {
            this.decoder = decoder;
            this.maxBatch = maxBatch;
            this.completed = completed;
            this.failure = failure;
            this.thread = new Thread(this::loop, name);
            this.thread.setDaemon(true);
            this.thread.start();
        }

        private void submit(Task task) {
            inFlight.incrementAndGet();
            queue.add(task);
        }

        /** Queued plus in-flight utterances, so a worker that is busy decoding does not look idle. */
        private int load() {
            return inFlight.get();
        }

        private void loop() {
            List<Task> batch = new ArrayList<>();
            while (true) {
                Task first;
                try {
                    first = queue.poll(20L, TimeUnit.MILLISECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
                if (first == null) {
                    if (stopping) {
                        return;
                    }
                    continue;
                }
                batch.clear();
                batch.add(first);
                if (maxBatch > 1) {
                    long fillDeadline = System.nanoTime() + BATCH_FILL_NANOS;
                    while (batch.size() < maxBatch) {
                        long remaining = fillDeadline - System.nanoTime();
                        if (remaining <= 0L) {
                            break;
                        }
                        Task next;
                        try {
                            next = queue.poll(remaining, TimeUnit.NANOSECONDS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                        if (next == null) {
                            break;
                        }
                        batch.add(next);
                    }
                }
                long decodeStarted = System.nanoTime();
                for (Task task : batch) {
                    task.dequeueNanos = decodeStarted;
                }
                try {
                    decoder.decode(batch);
                } catch (Exception decodeFailure) {
                    // A failed decode must not be reported as fast successful throughput.
                    this.failure.compareAndSet(null, decodeFailure);
                    return;
                }
                long decodeEnded = System.nanoTime();
                for (Task task : batch) {
                    task.doneNanos = decodeEnded;
                    completed.incrementAndGet();
                    inFlight.decrementAndGet();
                }
            }
        }

        @Override
        public void close() {
            stopping = true;
            try {
                thread.join(5_000L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** SenseVoice-only multi-stream batch path; {@link LocalSpeechEngine} exposes no batch API. */
    private static final class BatchDecoder implements WorkerDecoder, AutoCloseable {
        private final OfflineRecognizer recognizer;

        private BatchDecoder(Path modelDirectory, LocalSpeechModelCatalog.ModelSpec modelSpec, int numThreads) {
            this.recognizer = new OfflineRecognizer(buildRecognizerConfig(modelDirectory, modelSpec, numThreads));
        }

        @Override
        public void decode(List<Task> tasks) {
            List<OfflineStream> streams = new ArrayList<>(tasks.size());
            try {
                for (Task task : tasks) {
                    short[] samples = task.clip.samples();
                    float[] normalized = new float[samples.length];
                    for (int index = 0; index < samples.length; index++) {
                        normalized[index] = samples[index] / 32768.0f;
                    }
                    OfflineStream stream = recognizer.createStream();
                    stream.acceptWaveform(normalized, SAMPLE_RATE);
                    streams.add(stream);
                }
                recognizer.decode(streams.toArray(new OfflineStream[0]));
                for (OfflineStream stream : streams) {
                    recognizer.getResult(stream);
                }
            } finally {
                for (OfflineStream stream : streams) {
                    stream.release();
                }
            }
        }

        @Override
        public void close() {
            recognizer.release();
        }
    }

    /** Samples this process's working set through one long-lived PowerShell helper. */
    private static final class RssSampler implements AutoCloseable {
        private final Process process;
        private final Thread reader;
        private final AtomicLong current = new AtomicLong(-1L);
        private final AtomicLong peak = new AtomicLong(-1L);

        private RssSampler(Process process) {
            this.process = process;
            this.reader = new Thread(this::read, "bench-rss-sampler");
            this.reader.setDaemon(true);
            this.reader.start();
        }

        private static RssSampler start() {
            String command = "$targetPid=" + ProcessHandle.current().pid() + ";"
                + "while ($true) {"
                + " $process = Get-Process -Id $targetPid -ErrorAction SilentlyContinue;"
                + " if (-not $process) { break };"
                + " [Console]::Out.WriteLine([string]$process.WorkingSet64);"
                + " [Console]::Out.Flush();"
                + " Start-Sleep -Milliseconds " + RSS_SAMPLE_MILLIS + " }";
            try {
                Process process = new ProcessBuilder(
                    "powershell.exe", "-NoProfile", "-NonInteractive", "-Command", command
                ).redirectErrorStream(false).start();
                return new RssSampler(process);
            } catch (IOException failure) {
                System.err.println("RSS sampling unavailable: " + failure);
                return new RssSampler(null);
            }
        }

        private void read() {
            if (process == null) {
                return;
            }
            try (BufferedReader lines = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)
            )) {
                String line;
                while ((line = lines.readLine()) != null) {
                    try {
                        long bytes = Long.parseLong(line.strip());
                        current.set(bytes);
                        peak.accumulateAndGet(bytes, Math::max);
                    } catch (NumberFormatException ignored) {
                        // Ignore non-numeric helper output.
                    }
                }
            } catch (IOException ignored) {
                // The helper exits when the benchmark process ends.
            }
        }

        private void resetPeak() {
            peak.set(current.get());
        }

        private double currentMiB() {
            long bytes = current.get();
            return bytes <= 0L ? Double.NaN : bytes / (1024.0 * 1024.0);
        }

        private double peakMiB() {
            long bytes = peak.get();
            return bytes <= 0L ? Double.NaN : bytes / (1024.0 * 1024.0);
        }

        @Override
        public void close() {
            if (process != null) {
                process.destroyForcibly();
            }
            try {
                reader.join(2_000L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private record MachineInfo(String cpuModel, int physicalCores, int logicalCores) {
        private static MachineInfo detect() {
            String command = "$cpu = Get-CimInstance Win32_Processor | Select-Object -First 1;"
                + " Write-Output ($cpu.Name + '|' + $cpu.NumberOfCores + '|' + $cpu.NumberOfLogicalProcessors)";
            try {
                Process process = new ProcessBuilder(
                    "powershell.exe", "-NoProfile", "-NonInteractive", "-Command", command
                ).redirectErrorStream(true).start();
                String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
                if (process.waitFor() == 0 && !output.isBlank()) {
                    String[] parts = output.split("\\|");
                    if (parts.length == 3) {
                        return new MachineInfo(
                            parts[0].strip(),
                            Integer.parseInt(parts[1].strip()),
                            Integer.parseInt(parts[2].strip())
                        );
                    }
                }
            } catch (IOException | InterruptedException | NumberFormatException failure) {
                if (failure instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
            }
            String identifier = System.getenv("PROCESSOR_IDENTIFIER");
            return new MachineInfo(
                identifier == null ? System.getProperty("os.arch", "unknown") : identifier,
                -1,
                Runtime.getRuntime().availableProcessors()
            );
        }
    }

    private static void pause(double seconds) {
        long millis = Math.round(seconds * 1_000.0);
        if (millis <= 0L) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}

package io.github.chatglot.voice.local;

import io.github.chatglot.voice.segment.SpeechAudioProcessor;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;

/** Run local speech-model measurements against WAV files or a transcript manifest. */
public final class LocalSpeechBench {
    static final int SAMPLE_RATE = 16_000;
    private static final String MANIFEST_HEADER = "language\tpath\treference";
    private static final String CONCURRENCY_SUBCOMMAND = "concurrency";

    private LocalSpeechBench() {}

    public static void main(String[] args) throws Exception {
        if (args.length >= 1 && args[0].equals(CONCURRENCY_SUBCOMMAND)) {
            LocalSpeechConcurrencyBench.main(Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        if (args.length < 2 || args.length > 6) {
            throw new IllegalArgumentException(
                "Usage: <modelId|modelDir> <wav|folder|manifest.tsv> [lang|hint|auto] [repeats=3] [numThreads=2] [results.tsv]"
                    + " | concurrency <modelDir> <manifest.tsv> [utterancesPerSpeaker=3] [results.tsv]"
            );
        }
        String modelArgument = args[0];
        Path input = Path.of(args[1]).toAbsolutePath().normalize();
        boolean manifestMode = input.toString().toLowerCase(Locale.ROOT).endsWith(".tsv");
        String modeOrLanguage = args.length >= 3 ? args[2] : null;
        int repeats = args.length >= 4 ? Integer.parseInt(args[3]) : 3;
        int numThreads = args.length >= 5 ? Integer.parseInt(args[4]) : 2;
        Path resultFile = args.length >= 6 ? Path.of(args[5]).toAbsolutePath().normalize() : null;
        if (repeats < 1 || numThreads < 1) {
            throw new IllegalArgumentException("repeats and numThreads must be positive");
        }

        LocalSpeechModelCatalog.ModelSpec modelSpec;
        String modelName;
        Path modelDirectory;
        var catalogModel = LocalSpeechModelCatalog.find(modelArgument);
        if (catalogModel.isPresent()) {
            var model = catalogModel.get();
            modelSpec = model.spec();
            modelName = model.displayName();
            LocalSpeechModelInstaller installer = new LocalSpeechModelInstaller(Path.of("build/voice-models"));
            long downloadStarted = System.nanoTime();
            modelDirectory = installer.install(model.id(), progress -> printProgress(model.id(), progress), () -> false);
            System.out.printf(Locale.ROOT, "Model files ready in %.2f s (%s)%n", elapsedSeconds(downloadStarted), modelDirectory);
        } else {
            modelDirectory = Path.of(modelArgument).toAbsolutePath().normalize();
            modelSpec = LocalSpeechModelCatalog.inferSpecForDirectory(modelDirectory)
                .orElseThrow(() -> new IllegalArgumentException("Model directory does not match a supported model family: " + modelDirectory));
            if (modelSpec.family() == LocalSpeechModelCatalog.Family.SENSE_VOICE
                && Files.isRegularFile(modelDirectory.resolve("config.json"))) {
                // SenseVoice and Omnilingual share model.int8.onnx and tokens.txt; config.json disambiguates them.
                modelSpec = new LocalSpeechModelCatalog.ModelSpec(
                    LocalSpeechModelCatalog.Family.OMNILINGUAL_CTC,
                    null,
                    null,
                    "model.int8.onnx",
                    "tokens.txt"
                );
            }
            modelName = modelDirectory.getFileName().toString();
        }

        if (manifestMode) {
            String mode = modeOrLanguage == null ? "hint" : modeOrLanguage.toLowerCase(Locale.ROOT);
            if (!mode.equals("hint") && !mode.equals("auto")) {
                throw new IllegalArgumentException("Manifest mode must be 'hint' or 'auto'");
            }
            runManifest(modelName, modelDirectory, modelSpec, input, mode, repeats, numThreads, resultFile);
        } else {
            List<Path> wavFiles = findWavFiles(input);
            if (wavFiles.isEmpty()) {
                throw new IOException("No WAV files found at " + input);
            }
            runWavFiles(modelName, modelDirectory, modelSpec, wavFiles, modeOrLanguage, numThreads);
        }
    }

    private static void runManifest(
        String modelName,
        Path modelDirectory,
        LocalSpeechModelCatalog.ModelSpec modelSpec,
        Path manifest,
        String mode,
        int repeats,
        int numThreads,
        Path resultFile
    ) throws Exception {
        List<Utterance> utterances = readManifest(manifest);
        if (utterances.isEmpty()) {
            throw new IOException("Transcript manifest has no utterances: " + manifest);
        }
        if (resultFile != null) {
            Path parent = resultFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        }

        long loadStarted = System.nanoTime();
        System.out.printf(
            Locale.ROOT,
            "BENCH\tmodel=%s\tfamily=%s\tmode=%s\tthreads=%d\trepeats=%d\titems=%d%n",
            modelName,
            modelSpec.family(),
            mode,
            numThreads,
            repeats,
            utterances.size()
        );
        try (LocalSpeechEngine engine = LocalSpeechEngine.start(modelDirectory, modelSpec, numThreads)) {
            LocalSpeechEngine.State state = engine.awaitReady(Duration.ofMinutes(10));
            double loadSeconds = elapsedSeconds(loadStarted);
            System.out.printf(Locale.ROOT, "Model load: %.2f s; state: %s%n", loadSeconds, engine.statusDescription());
            System.out.printf(Locale.ROOT, "LOAD_SECONDS\t%.3f%n", loadSeconds);
            String rss = readProcessRss();
            System.out.printf(Locale.ROOT, "RSS_AFTER_LOAD_MIB\t%s%n", rss);
            if (state != LocalSpeechEngine.State.AVAILABLE) {
                System.err.println(engine.statusDescription());
                return;
            }

            Map<String, Aggregate> aggregates = new HashMap<>();
            Map<String, List<short[]>> acceptedByLanguage = new HashMap<>();
            try (BufferedWriter writer = resultFile == null
                ? null
                : Files.newBufferedWriter(resultFile, StandardCharsets.UTF_8)) {
                if (writer != null) {
                    writer.write("language\tfile\tseconds\treference\thypothesis\tlanguage_id\tgate_accepted\trtf_min\tdecode_seconds_min");
                    writer.newLine();
                }
                for (Utterance utterance : utterances) {
                    short[] sourceSamples = readPcm16MonoWav(utterance.path());
                    Optional<short[]> processed = SpeechAudioProcessor.process(sourceSamples);
                    boolean gateAccepted = processed.isPresent();
                    short[] samples = processed.orElseGet(() -> new short[0]);
                    double audioSeconds = samples.length / (double) SAMPLE_RATE;
                    double minRtf = Double.POSITIVE_INFINITY;
                    double minDecodeSeconds = Double.POSITIVE_INFINITY;
                    LocalTranscript transcript = new LocalTranscript("", null);
                    if (gateAccepted) {
                        acceptedByLanguage.computeIfAbsent(utterance.language(), ignored -> new ArrayList<>()).add(samples);
                        for (int run = 0; run < repeats; run++) {
                            long decodeStarted = System.nanoTime();
                            transcript = engine.transcribe(samples, mode.equals("hint") ? utterance.language() : null);
                            double decodeSeconds = elapsedSeconds(decodeStarted);
                            double rtf = audioSeconds == 0.0 ? 0.0 : decodeSeconds / audioSeconds;
                            if (rtf < minRtf) {
                                minRtf = rtf;
                                minDecodeSeconds = decodeSeconds;
                            }
                        }
                    }

                    String hypothesis = transcript.text();
                    if (modelSpec.family() == LocalSpeechModelCatalog.Family.SENSE_VOICE) {
                        hypothesis = hypothesis.replaceAll("<\\|[^|]*\\|>", "");
                    }
                    boolean characterMetric = usesCharacterErrorRate(utterance.language());
                    Score score = score(utterance.reference(), hypothesis, characterMetric);
                    Aggregate aggregate = aggregates.computeIfAbsent(utterance.language(), ignored -> new Aggregate());
                    aggregate.errors += score.errors();
                    aggregate.units += score.referenceUnits();
                    aggregate.samples++;
                    if (gateAccepted) {
                        aggregate.acceptedSamples++;
                        aggregate.rtfTotal += minRtf;
                    } else {
                        aggregate.gateRejected++;
                    }
                    if (transcript.language() != null && !transcript.language().isBlank()) {
                        aggregate.languageIdReported++;
                        if (languageMatches(utterance.language(), transcript.language())) {
                            aggregate.languageIdCorrect++;
                        }
                    }

                    if (writer != null) {
                        writer.write(String.join(
                            "\t",
                            tsvSafe(utterance.language()),
                            tsvSafe(utterance.path().toString()),
                            String.format(Locale.ROOT, "%.3f", audioSeconds),
                            tsvSafe(utterance.reference()),
                            tsvSafe(hypothesis),
                            tsvSafe(transcript.language() == null ? "" : transcript.language()),
                            Boolean.toString(gateAccepted),
                            gateAccepted ? String.format(Locale.ROOT, "%.6f", minRtf) : "",
                            gateAccepted ? String.format(Locale.ROOT, "%.6f", minDecodeSeconds) : ""
                        ));
                        writer.newLine();
                    }
                }
            }

            for (String language : aggregates.keySet().stream().sorted().toList()) {
                Aggregate aggregate = aggregates.get(language);
                String metric = usesCharacterErrorRate(language) ? "CER" : "WER";
                double errorRate = aggregate.units == 0 ? 0.0 : aggregate.errors / (double) aggregate.units;
                double meanRtf = aggregate.acceptedSamples == 0 ? 0.0 : aggregate.rtfTotal / aggregate.acceptedSamples;
                String languageId = aggregate.languageIdReported == 0
                    ? "not-reported"
                    : String.format(Locale.ROOT, "%d/%d", aggregate.languageIdCorrect, aggregate.languageIdReported);
                System.out.printf(
                    Locale.ROOT,
                    "SUMMARY\t%s\t%s\t%.6f\t%d\t%d\t%.6f\t%s%n",
                    language,
                    metric,
                    errorRate,
                    aggregate.errors,
                    aggregate.units,
                    meanRtf,
                    languageId
                );
                System.out.printf(
                    Locale.ROOT,
                    "GATE_REJECTED\t%s\t%d\t%d%n",
                    language,
                    aggregate.gateRejected,
                    aggregate.samples
                );
            }
            boolean languageIdAvailable = aggregates.values().stream().anyMatch(aggregate -> aggregate.languageIdReported > 0);
            System.out.println("LANGUAGE_ID_AVAILABLE\t" + languageIdAvailable);
            LatencyInput latencyInput = buildSixSecondInput(acceptedByLanguage);
            if (latencyInput != null) {
                double[] latencySeconds = new double[repeats];
                for (int run = 0; run < repeats; run++) {
                    long decodeStarted = System.nanoTime();
                    engine.transcribe(latencyInput.samples(), mode.equals("hint") ? latencyInput.language() : null);
                    latencySeconds[run] = elapsedSeconds(decodeStarted);
                }
                Arrays.sort(latencySeconds);
                System.out.printf(Locale.ROOT, "LATENCY_6S_SECONDS\t%.3f%n", latencySeconds[latencySeconds.length / 2]);
            } else {
                System.out.println("LATENCY_6S_SECONDS\tunavailable-no-accepted-clips");
            }
            System.out.println("RSS_AFTER_RUN_MIB\t" + readProcessRss());
            if (resultFile != null) {
                System.out.println("RESULTS\t" + resultFile);
            }
        }
    }

    private static void runWavFiles(
        String modelName,
        Path modelDirectory,
        LocalSpeechModelCatalog.ModelSpec modelSpec,
        List<Path> wavFiles,
        String language,
        int numThreads
    ) throws Exception {
        long loadStarted = System.nanoTime();
        System.out.println("Model: " + modelName + " (" + modelSpec.family() + ")");
        try (LocalSpeechEngine engine = LocalSpeechEngine.start(modelDirectory, modelSpec, numThreads)) {
            LocalSpeechEngine.State state = engine.awaitReady(Duration.ofMinutes(10));
            double loadSeconds = elapsedSeconds(loadStarted);
            System.out.printf(Locale.ROOT, "Model load: %.2f s; state: %s%n", loadSeconds, engine.statusDescription());
            printMemory();
            if (state != LocalSpeechEngine.State.AVAILABLE) {
                System.err.println(engine.statusDescription());
                return;
            }
            for (Path wavFile : wavFiles) {
                Optional<short[]> processed = SpeechAudioProcessor.process(readPcm16MonoWav(wavFile));
                if (processed.isEmpty()) {
                    System.out.println(wavFile + " | gate=rejected");
                    continue;
                }
                short[] samples = processed.get();
                double audioSeconds = samples.length / (double) SAMPLE_RATE;
                long decodeStarted = System.nanoTime();
                LocalTranscript transcript = engine.transcribe(samples, language);
                double decodeSeconds = elapsedSeconds(decodeStarted);
                double rtf = audioSeconds == 0.0 ? 0.0 : decodeSeconds / audioSeconds;
                System.out.printf(
                    Locale.ROOT,
                    "%s | text=%s | language=%s | audio=%.3f s | decode=%.3f s | RTF=%.3f%n",
                    wavFile,
                    transcript.text().replace('\n', ' ').replace('\r', ' '),
                    transcript.language() == null ? "unknown" : transcript.language(),
                    audioSeconds,
                    decodeSeconds,
                    rtf
                );
                printMemory();
            }
        }
    }

    private static LatencyInput buildSixSecondInput(Map<String, List<short[]>> acceptedByLanguage) {
        var source = acceptedByLanguage.entrySet().stream()
            .filter(entry -> entry.getKey().equalsIgnoreCase("en") || entry.getKey().toLowerCase(Locale.ROOT).startsWith("en-"))
            .findFirst()
            .orElseGet(() -> acceptedByLanguage.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .findFirst()
                .orElse(null));
        if (source == null || source.getValue().isEmpty()) {
            return null;
        }
        List<short[]> clips = source.getValue();

        short[] sixSeconds = new short[SAMPLE_RATE * 6];
        int position = 0;
        int clipIndex = 0;
        while (position < sixSeconds.length) {
            short[] clip = clips.get(clipIndex++ % clips.size());
            int copied = Math.min(clip.length, sixSeconds.length - position);
            System.arraycopy(clip, 0, sixSeconds, position, copied);
            position += copied;
            if (position < sixSeconds.length) {
                position = Math.min(sixSeconds.length, position + SAMPLE_RATE / 10);
            }
        }
        return new LatencyInput(source.getKey(), sixSeconds);
    }

    static List<Utterance> readManifest(Path manifest) throws IOException {
        List<String> lines = Files.readAllLines(manifest, StandardCharsets.UTF_8);
        if (lines.isEmpty() || !lines.getFirst().equals(MANIFEST_HEADER)) {
            throw new IOException("Expected manifest header: " + MANIFEST_HEADER);
        }
        List<Utterance> utterances = new ArrayList<>();
        for (int lineNumber = 1; lineNumber < lines.size(); lineNumber++) {
            String line = lines.get(lineNumber);
            if (line.isBlank()) {
                continue;
            }
            String[] columns = line.split("\\t", 3);
            if (columns.length != 3 || columns[0].isBlank() || columns[1].isBlank()) {
                throw new IOException("Invalid manifest line " + (lineNumber + 1));
            }
            utterances.add(new Utterance(columns[0], Path.of(columns[1]).toAbsolutePath().normalize(), columns[2]));
        }
        return utterances;
    }

    private static Score score(String reference, String hypothesis, boolean characterMetric) {
        List<String> referenceUnits = units(reference, characterMetric);
        List<String> hypothesisUnits = units(hypothesis, characterMetric);
        return new Score(editDistance(referenceUnits, hypothesisUnits), referenceUnits.size());
    }

    private static List<String> units(String text, boolean characterMetric) {
        String normalized = normalize(text, characterMetric);
        if (normalized.isEmpty()) {
            return List.of();
        }
        if (!characterMetric) {
            return List.of(normalized.split(" "));
        }
        return normalized.codePoints().mapToObj(codePoint -> new String(Character.toChars(codePoint))).toList();
    }

    private static String normalize(String text, boolean characterMetric) {
        String folded = java.text.Normalizer.normalize(text == null ? "" : text, java.text.Normalizer.Form.NFKC)
            .toLowerCase(Locale.ROOT);
        StringBuilder normalized = new StringBuilder();
        boolean pendingSpace = false;
        for (int offset = 0; offset < folded.length();) {
            int codePoint = folded.codePointAt(offset);
            offset += Character.charCount(codePoint);
            int type = Character.getType(codePoint);
            if (isPunctuation(type)) {
                continue;
            }
            if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) {
                if (!characterMetric && normalized.length() > 0) {
                    pendingSpace = true;
                }
                continue;
            }
            if (pendingSpace) {
                normalized.append(' ');
                pendingSpace = false;
            }
            normalized.appendCodePoint(codePoint);
        }
        return normalized.toString().strip();
    }

    private static boolean isPunctuation(int type) {
        return switch (type) {
            case Character.CONNECTOR_PUNCTUATION,
                Character.DASH_PUNCTUATION,
                Character.START_PUNCTUATION,
                Character.END_PUNCTUATION,
                Character.OTHER_PUNCTUATION,
                Character.INITIAL_QUOTE_PUNCTUATION,
                Character.FINAL_QUOTE_PUNCTUATION -> true;
            default -> false;
        };
    }

    private static int editDistance(List<String> reference, List<String> hypothesis) {
        int[] previous = new int[hypothesis.size() + 1];
        int[] current = new int[hypothesis.size() + 1];
        for (int column = 0; column <= hypothesis.size(); column++) {
            previous[column] = column;
        }
        for (int row = 1; row <= reference.size(); row++) {
            current[0] = row;
            for (int column = 1; column <= hypothesis.size(); column++) {
                int substitution = previous[column - 1] + (reference.get(row - 1).equals(hypothesis.get(column - 1)) ? 0 : 1);
                current[column] = Math.min(Math.min(previous[column] + 1, current[column - 1] + 1), substitution);
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[hypothesis.size()];
    }

    private static boolean usesCharacterErrorRate(String language) {
        return switch (language.toLowerCase(Locale.ROOT).split("[-_]")[0]) {
            case "ja", "zh", "ko" -> true;
            default -> false;
        };
    }

    private static boolean languageMatches(String expected, String detected) {
        String expectedPrimary = expected.toLowerCase(Locale.ROOT).split("[-_]")[0];
        String detectedPrimary = detected.toLowerCase(Locale.ROOT)
            .replace("<|", "")
            .replace("|>", "")
            .replace('_', '-')
            .split("[- ]", 2)[0];
        if (expectedPrimary.equals("zh") && (detectedPrimary.equals("cmn") || detectedPrimary.equals("yue"))) {
            return true;
        }
        return expectedPrimary.equals(detectedPrimary);
    }

    private static String tsvSafe(String value) {
        return value.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    private static List<Path> findWavFiles(Path input) throws IOException {
        if (Files.isRegularFile(input)) {
            return input.toString().toLowerCase(Locale.ROOT).endsWith(".wav") ? List.of(input) : List.of();
        }
        if (!Files.isDirectory(input)) {
            return List.of();
        }
        try (Stream<Path> paths = Files.walk(input)) {
            return paths.filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".wav"))
                .sorted()
                .toList();
        }
    }

    static short[] readPcm16MonoWav(Path path) throws Exception {
        try (AudioInputStream audio = AudioSystem.getAudioInputStream(path.toFile())) {
            AudioFormat format = audio.getFormat();
            if (!AudioFormat.Encoding.PCM_SIGNED.equals(format.getEncoding())
                || format.getSampleRate() != SAMPLE_RATE
                || format.getSampleSizeInBits() != 16
                || format.getChannels() != 1
                || format.getFrameSize() != 2
                || format.isBigEndian()) {
                throw new IOException("Expected 16 kHz mono PCM16 little-endian WAV: " + path + " (" + format + ")");
            }
            byte[] bytes = audio.readAllBytes();
            if ((bytes.length & 1) != 0) {
                throw new IOException("PCM16 WAV has an incomplete sample: " + path);
            }
            short[] samples = new short[bytes.length / 2];
            for (int index = 0; index < samples.length; index++) {
                int low = bytes[index * 2] & 0xff;
                int high = bytes[index * 2 + 1] << 8;
                samples[index] = (short) (low | high);
            }
            return samples;
        }
    }

    private static void printProgress(String modelId, LocalSpeechModelInstaller.DownloadProgress progress) {
        int percent = progress.totalBytes() == 0 ? 100 : (int) (progress.downloadedBytes() * 100 / progress.totalBytes());
        System.out.printf(Locale.ROOT, "%s %s %d%% (%d/%d bytes)%n", modelId, progress.fileName(), percent, progress.downloadedBytes(), progress.totalBytes());
    }

    private static void printMemory() {
        Runtime runtime = Runtime.getRuntime();
        long usedHeap = runtime.totalMemory() - runtime.freeMemory();
        System.out.printf(Locale.ROOT, "Memory: heap-used=%d MiB; RSS=%s MiB%n", usedHeap / (1024 * 1024), readProcessRss());
    }

    private static String readProcessRss() {
        Path status = Path.of("/proc/self/status");
        if (Files.isRegularFile(status)) {
            try (Stream<String> lines = Files.lines(status)) {
                return lines.filter(line -> line.startsWith("VmRSS:"))
                    .map(line -> line.substring("VmRSS:".length()).trim().split("\\s+")[0])
                    .map(kibibytes -> String.format(Locale.ROOT, "%.1f", Long.parseLong(kibibytes) / 1024.0))
                    .findFirst()
                    .orElse("unavailable");
            } catch (IOException | NumberFormatException ignored) {
                return "unavailable";
            }
        }
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            return "unavailable";
        }
        Process process = null;
        try {
            String command = "(Get-Process -Id " + ProcessHandle.current().pid() + ").WorkingSet64";
            process = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", command)
                .redirectErrorStream(true)
                .start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            if (process.waitFor() != 0) {
                return "unavailable";
            }
            return String.format(Locale.ROOT, "%.1f", Long.parseLong(output) / (1024.0 * 1024.0));
        } catch (InterruptedException interrupted) {
            if (process != null) {
                process.destroyForcibly();
            }
            Thread.currentThread().interrupt();
            return "unavailable";
        } catch (IOException | NumberFormatException ignored) {
            if (process != null) {
                process.destroyForcibly();
            }
            return "unavailable";
        }
    }

    static double elapsedSeconds(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000_000.0;
    }

    record Utterance(String language, Path path, String reference) {}

    private record LatencyInput(String language, short[] samples) {}

    private record Score(int errors, int referenceUnits) {}

    private static final class Aggregate {
        private int errors;
        private int units;
        private int samples;
        private int acceptedSamples;
        private int gateRejected;
        private int languageIdCorrect;
        private int languageIdReported;
        private double rtfTotal;
    }
}

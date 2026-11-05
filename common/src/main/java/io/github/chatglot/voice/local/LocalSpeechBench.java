package io.github.chatglot.voice.local;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;

/**
 * Run with {@code :common:voiceBench --args="<modelId|modelDir> <wav|folder> [lang]"}.
 * Model IDs are installed under {@code build/voice-models} only because this task was invoked.
 */
public final class LocalSpeechBench {
    private static final int SAMPLE_RATE = 16_000;

    private LocalSpeechBench() {}

    public static void main(String[] args) throws Exception {
        if (args.length < 2 || args.length > 3) {
            throw new IllegalArgumentException("Usage: <modelId|modelDir> <wav|folder> [lang]");
        }
        String modelArgument = args[0];
        Path input = Path.of(args[1]).toAbsolutePath().normalize();
        String language = args.length == 3 ? args[2] : null;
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
            modelName = modelDirectory.getFileName().toString();
        }

        List<Path> wavFiles = findWavFiles(input);
        if (wavFiles.isEmpty()) {
            throw new IOException("No WAV files found at " + input);
        }
        long loadStarted = System.nanoTime();
        System.out.println("Model: " + modelName + " (" + modelSpec.family() + ")");
        try (LocalSpeechEngine engine = LocalSpeechEngine.start(modelDirectory, modelSpec)) {
            LocalSpeechEngine.State state = engine.awaitReady(Duration.ofMinutes(10));
            double loadSeconds = elapsedSeconds(loadStarted);
            System.out.printf(Locale.ROOT, "Model load: %.2f s; state: %s%n", loadSeconds, engine.statusDescription());
            printMemory();
            if (state != LocalSpeechEngine.State.AVAILABLE) {
                System.err.println(engine.statusDescription());
                return;
            }
            for (Path wavFile : wavFiles) {
                float[] samples = readPcm16MonoWav(wavFile);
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

    private static float[] readPcm16MonoWav(Path path) throws Exception {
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
            float[] samples = new float[bytes.length / 2];
            for (int index = 0; index < samples.length; index++) {
                int low = bytes[index * 2] & 0xff;
                int high = bytes[index * 2 + 1] << 8;
                samples[index] = (short) (low | high) / 32768.0f;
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
        String rss = readLinuxRss();
        System.out.printf(Locale.ROOT, "Memory: heap-used=%d MiB; RSS=%s%n", usedHeap / (1024 * 1024), rss);
    }

    private static String readLinuxRss() {
        Path status = Path.of("/proc/self/status");
        if (!Files.isRegularFile(status)) {
            return "unavailable";
        }
        try (Stream<String> lines = Files.lines(status)) {
            return lines.filter(line -> line.startsWith("VmRSS:"))
                .map(line -> line.substring("VmRSS:".length()).trim())
                .findFirst()
                .orElse("unavailable");
        } catch (IOException ignored) {
            return "unavailable";
        }
    }

    private static double elapsedSeconds(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000_000.0;
    }
}

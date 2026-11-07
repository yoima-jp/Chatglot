package io.github.chatglot.fabric.voicemultiplayer;

import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.LibraryUtils;
import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig;
import io.github.chatglot.voice.VoiceAudioFrame;
import io.github.chatglot.voice.VoiceSpeaker;
import io.github.chatglot.voice.VoiceUtterance;
import io.github.chatglot.voice.local.LocalSpeechEngine;
import io.github.chatglot.voice.local.LocalSpeechModelCatalog;
import io.github.chatglot.voice.local.LocalTranscript;
import io.github.chatglot.voice.segment.AudioSegmenter;
import io.github.chatglot.voice.segment.PcmResampler;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.UnsupportedAudioFileException;

/** Runs a one-off comparison against the SAPI and pinned FLEURS clips outside the release source set. */
public final class VoiceMultiplayerAsrCheck {
    private static final int RATE = 16_000;
    private static final int SOURCE_RATE = 48_000;
    private static final int FRAME_SAMPLES_48K = 960;
    private static final long FRAME_NANOS = 20_000_000L;
    private static final List<Integer> TAIL_PADDING_VALUES = List.of(0, 300, 1_000);

    private VoiceMultiplayerAsrCheck() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 4) {
            throw new IllegalArgumentException("Expected base model dir, small model dir, audio dir, and output dir");
        }
        Path baseDirectory = Path.of(args[0]).toAbsolutePath().normalize();
        Path smallDirectory = Path.of(args[1]).toAbsolutePath().normalize();
        Path audioDirectory = Path.of(args[2]).toAbsolutePath().normalize();
        Path outputDirectory = Path.of(args[3]).toAbsolutePath().normalize();
        Files.createDirectories(outputDirectory);

        Map<String, String> fleursReferences = readFleursReferences(audioDirectory.resolve("fleurs-manifest.tsv"));
        List<Clip> clips = loadClips(audioDirectory, fleursReferences);
        List<PreparedClip> prepared = new ArrayList<>();
        for (Clip clip : clips) {
            short[] sourceSamples = readPcm48kMono(clip.path());
            short[] raw16k = PcmResampler.downsample48kTo16k(sourceSamples);
            short[] production16k = segment(sourceSamples);
            PreparedClip value = new PreparedClip(clip, raw16k, production16k);
            prepared.add(value);
            if (clip.name().startsWith("sapi-ja-")) {
                writeWav(outputDirectory.resolve(clip.name() + ".raw16k.wav"), raw16k);
                writeWav(outputDirectory.resolve(clip.name() + ".production16k.wav"), production16k);
            }
            System.out.printf(Locale.ROOT,
                "AUDIO\t%s\tsource=%.3fs\traw16k=%.3fs\tproduction16k=%.3fs\t"
                    + "sourceSha256=%s\trawRms=%.2f\tproductionRms=%.2f\tproductionPeak=%d\t"
                    + "productionLastNonzeroMs=%.1f%n",
                clip.name(), sourceSamples.length / (double) SOURCE_RATE,
                raw16k.length / (double) RATE, production16k.length / (double) RATE,
                sha256(sourceSamples), rms(raw16k), rms(production16k), peak(production16k),
                lastNonzeroMillis(production16k));
        }

        Path resultPath = outputDirectory.resolve("asr-comparison.tsv");
        List<ModelRun> models = List.of(
            new ModelRun("whisper-base", baseDirectory, 2),
            new ModelRun("whisper-small", smallDirectory, 4)
        );
        try (var writer = Files.newBufferedWriter(resultPath, StandardCharsets.UTF_8)) {
            writer.write("model\tinput\tlanguage\ttailPaddings\tclip\tdurationSeconds\treference\ttranscript\texact\tWER\tCER");
            writer.newLine();
            for (ModelRun model : models) {
                runDefault(model, prepared, writer);
            }
            runTailPaddingVariants(baseDirectory, prepared, writer);
        }
        System.out.println("RESULTS\t" + resultPath);
    }

    private static void runDefault(ModelRun model, List<PreparedClip> clips, java.io.BufferedWriter writer)
        throws Exception {
        LocalSpeechModelCatalog.ModelSpec spec = LocalSpeechModelCatalog.identifyDirectory(model.directory())
            .orElseThrow(() -> new IllegalArgumentException("Incomplete " + model.id() + " directory: " + model.directory()))
            .spec();
        long loadStarted = System.nanoTime();
        try (LocalSpeechEngine engine = LocalSpeechEngine.start(model.directory(), spec, model.threads())) {
            LocalSpeechEngine.State state = engine.awaitReady(Duration.ofMinutes(10));
            System.out.printf(Locale.ROOT, "MODEL\t%s\tstate=%s\tloadSeconds=%.2f\tthreads=%d\n",
                model.id(), engine.statusDescription(), (System.nanoTime() - loadStarted) / 1_000_000_000.0D,
                model.threads());
            if (state != LocalSpeechEngine.State.AVAILABLE) {
                throw new IllegalStateException(engine.statusDescription());
            }
            for (PreparedClip clip : clips) {
                for (InputPcm input : inputs(clip)) {
                    for (String language : languageModes(clip.clip())) {
                        String hint = language.equals("auto") ? null : language;
                        LocalTranscript result = engine.transcribe(input.samples(), hint);
                        writeResult(writer, model.id(), input.name(), language, "engine-default", clip, input.samples(),
                            result.text());
                    }
                }
            }
        }
    }

    private static void runTailPaddingVariants(
        Path modelDirectory,
        List<PreparedClip> clips,
        java.io.BufferedWriter writer
    ) throws Exception {
        List<PreparedClip> targetClips = clips.stream()
            .filter(clip -> clip.clip().name().startsWith("sapi-ja-"))
            .toList();
        for (int tailPaddings : TAIL_PADDING_VALUES) {
            try (TailRecognizer recognizer = new TailRecognizer(modelDirectory, 2, tailPaddings)) {
                for (PreparedClip clip : targetClips) {
                    for (String language : List.of("auto", "ja")) {
                        String hint = language.equals("auto") ? null : language;
                        String transcript = recognizer.transcribe(clip.production16k(), hint);
                        writeResult(writer, "whisper-base", "production", language,
                            Integer.toString(tailPaddings), clip, clip.production16k(), transcript);
                    }
                }
            }
        }
    }

    private static List<InputPcm> inputs(PreparedClip clip) {
        return List.of(
            new InputPcm("raw16k", clip.raw16k()),
            new InputPcm("production", clip.production16k())
        );
    }

    private static List<String> languageModes(Clip clip) {
        return clip.language().equals("ja") ? List.of("auto", "ja") : List.of("auto");
    }

    private static void writeResult(
        java.io.BufferedWriter writer,
        String model,
        String input,
        String language,
        String tailPaddings,
        PreparedClip clip,
        short[] samples,
        String transcript
    ) throws Exception {
        boolean exact = normalize(clip.clip().reference()).equals(normalize(transcript));
        String row = String.join("\t", model, input, language, tailPaddings, clip.clip().name(),
            String.format(Locale.ROOT, "%.3f", samples.length / (double) RATE),
            clean(clip.clip().reference()), clean(transcript), Boolean.toString(exact),
            String.format(Locale.ROOT, "%.6f", errorRate(clip.clip().reference(), transcript, false)),
            String.format(Locale.ROOT, "%.6f", errorRate(clip.clip().reference(), transcript, true)));
        writer.write(row);
        writer.newLine();
        writer.flush();
        System.out.printf("ASR\t%s%n", row);
    }

    private static List<Clip> loadClips(Path directory, Map<String, String> fleursReferences) throws Exception {
        List<Clip> clips = new ArrayList<>();
        for (String name : List.of(
            "sapi-en-01.wav", "sapi-en-02.wav", "sapi-en-03.wav", "sapi-ja-01.wav", "sapi-ja-02.wav",
            "fleurs-en-01.wav", "fleurs-en-02.wav", "fleurs-ja-01.wav", "fleurs-ja-02.wav"
        )) {
            Path path = directory.resolve(name);
            if (!Files.isRegularFile(path)) {
                throw new IllegalArgumentException("Missing audio fixture: " + path);
            }
            String reference = name.startsWith("fleurs-")
                ? fleursReferences.get(name)
                : sapiReference(name);
            if (reference == null) {
                throw new IllegalArgumentException("Missing reference text for " + name);
            }
            String language = name.contains("-ja-") ? "ja" : "en";
            clips.add(new Clip(name.substring(0, name.length() - 4), path, language, reference));
        }
        return clips;
    }

    private static String sapiReference(String name) {
        return switch (name) {
            case "sapi-en-01.wav" -> "Hello, this is a live voice caption test.";
            case "sapi-en-02.wav" -> "The green train arrives at the station just before noon.";
            case "sapi-en-03.wav" -> "Please leave the silver lantern beside the old stone bridge.";
            case "sapi-ja-01.wav" -> "今日は空がよく晴れていて、遠くの山まできれいに見えます。";
            case "sapi-ja-02.wav" -> "明日の午後、駅前の小さなカフェで会いましょう。";
            default -> null;
        };
    }

    private static Map<String, String> readFleursReferences(Path manifest) throws Exception {
        Map<String, String> references = new HashMap<>();
        for (String line : Files.readAllLines(manifest, StandardCharsets.UTF_8).stream().skip(1).toList()) {
            if (line.isBlank()) {
                continue;
            }
            String[] fields = line.split("\t", 3);
            String fileName = Path.of(fields[1]).getFileName().toString();
            String clipName = "fleurs-" + fields[0] + "-" + fileName;
            references.put(clipName, fields[2]);
        }
        return references;
    }

    private static short[] readPcm48kMono(Path path) throws Exception {
        try (AudioInputStream stream = AudioSystem.getAudioInputStream(path.toFile())) {
            AudioFormat format = stream.getFormat();
            if (format.getSampleRate() != SOURCE_RATE || format.getChannels() != 1
                || format.getSampleSizeInBits() != 16 || format.isBigEndian()
                || !AudioFormat.Encoding.PCM_SIGNED.equals(format.getEncoding())) {
                throw new UnsupportedAudioFileException("Expected 48 kHz mono signed PCM16 WAV: " + format);
            }
            byte[] bytes = stream.readAllBytes();
            short[] samples = new short[bytes.length / 2];
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples);
            return samples;
        }
    }

    private static short[] segment(short[] samples48k) {
        AudioSegmenter segmenter = new AudioSegmenter();
        VoiceSpeaker speaker = new VoiceSpeaker("diagnostic", null, VoiceSpeaker.Kind.LOCATIONAL, "diagnostic");
        long firstFrameNanos = 1_000_000_000L;
        long sequence = 0L;
        for (int offset = 0; offset < samples48k.length; offset += FRAME_SAMPLES_48K) {
            int end = Math.min(samples48k.length, offset + FRAME_SAMPLES_48K);
            short[] frame = Arrays.copyOfRange(samples48k, offset, end);
            segmenter.accept(new VoiceAudioFrame(
                speaker, frame, firstFrameNanos + sequence * FRAME_NANOS, 0L, sequence
            ));
            sequence++;
        }
        List<VoiceUtterance> utterances = segmenter.flushExpired(
            firstFrameNanos + sequence * FRAME_NANOS + AudioSegmenter.GAP_TIMEOUT_NANOS
        );
        if (utterances.size() != 1) {
            throw new IllegalStateException("Expected exactly one processed utterance; got " + utterances.size());
        }
        return utterances.getFirst().pcm16kMono();
    }

    private static void writeWav(Path path, short[] samples) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(samples.length * 2);
        for (short sample : samples) {
            bytes.write(sample & 0xff);
            bytes.write((sample >>> 8) & 0xff);
        }
        AudioFormat format = new AudioFormat(RATE, 16, 1, true, false);
        try (AudioInputStream stream = new AudioInputStream(
            new ByteArrayInputStream(bytes.toByteArray()), format, samples.length
        )) {
            AudioSystem.write(stream, javax.sound.sampled.AudioFileFormat.Type.WAVE, path.toFile());
        }
    }

    private static double rms(short[] samples) {
        double sumSquares = 0.0D;
        for (short sample : samples) {
            sumSquares += sample * (double) sample;
        }
        return samples.length == 0 ? 0.0D : Math.sqrt(sumSquares / samples.length);
    }

    private static int peak(short[] samples) {
        int peak = 0;
        for (short sample : samples) {
            peak = Math.max(peak, Math.abs((int) sample));
        }
        return peak;
    }

    private static double lastNonzeroMillis(short[] samples) {
        for (int index = samples.length - 1; index >= 0; index--) {
            if (Math.abs((int) samples[index]) > 2) {
                return (index + 1) * 1_000.0D / RATE;
            }
        }
        return 0.0D;
    }

    private static String sha256(short[] samples) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        ByteBuffer bytes = ByteBuffer.allocate(samples.length * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (short sample : samples) {
            bytes.putShort(sample);
        }
        return java.util.HexFormat.of().formatHex(digest.digest(bytes.array()));
    }

    private static double errorRate(String reference, String hypothesis, boolean characters) {
        List<String> expected = units(reference, characters);
        List<String> actual = units(hypothesis, characters);
        if (expected.isEmpty()) {
            return actual.isEmpty() ? 0.0D : 1.0D;
        }
        int[] previous = new int[actual.size() + 1];
        for (int column = 0; column <= actual.size(); column++) {
            previous[column] = column;
        }
        for (int row = 1; row <= expected.size(); row++) {
            int[] current = new int[actual.size() + 1];
            current[0] = row;
            for (int column = 1; column <= actual.size(); column++) {
                int substitution = previous[column - 1]
                    + (expected.get(row - 1).equals(actual.get(column - 1)) ? 0 : 1);
                current[column] = Math.min(Math.min(previous[column] + 1, current[column - 1] + 1), substitution);
            }
            previous = current;
        }
        return previous[actual.size()] / (double) expected.size();
    }

    private static List<String> units(String text, boolean characters) {
        String normalized = normalize(text);
        if (normalized.isEmpty()) {
            return List.of();
        }
        return characters
            ? normalized.replace(" ", "").codePoints()
                .mapToObj(codePoint -> new String(Character.toChars(codePoint))).toList()
            : List.of(normalized.split(" "));
    }

    private static String normalize(String text) {
        return java.text.Normalizer.normalize(text == null ? "" : text, java.text.Normalizer.Form.NFKC)
            .toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim().replaceAll("\\s+", " ");
    }

    private static String clean(String text) {
        return text == null ? "" : text.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    private static final class TailRecognizer implements AutoCloseable {
        private final Path modelDirectory;
        private final LocalSpeechModelCatalog.ModelSpec spec;
        private final int numThreads;
        private final int tailPaddings;
        private final OfflineRecognizer recognizer;

        private TailRecognizer(Path modelDirectory, int numThreads, int tailPaddings) throws Exception {
            this.modelDirectory = modelDirectory;
            this.spec = LocalSpeechModelCatalog.identifyDirectory(modelDirectory)
                .orElseThrow(() -> new IllegalArgumentException("Incomplete whisper-base directory: " + modelDirectory))
                .spec();
            this.numThreads = numThreads;
            this.tailPaddings = tailPaddings;
            LibraryUtils.load();
            recognizer = new OfflineRecognizer(buildConfig(modelDirectory, spec, numThreads, tailPaddings, null));
            System.out.println("TAIL_CONFIG\twhisper-base\ttailPaddings=" + tailPaddings);
        }

        private String transcribe(short[] samples, String languageHint) {
            OfflineStream stream = null;
            try {
                recognizer.setConfig(buildConfig(modelDirectory, spec, numThreads, tailPaddings, languageHint));
                float[] waveform = new float[samples.length];
                for (int index = 0; index < samples.length; index++) {
                    waveform[index] = samples[index] / 32768.0F;
                }
                stream = recognizer.createStream();
                stream.acceptWaveform(waveform, RATE);
                recognizer.decode(stream);
                return recognizer.getResult(stream).getText();
            } catch (Exception failure) {
                throw new IllegalStateException("Whisper decode failed", failure);
            } finally {
                if (stream != null) {
                    stream.release();
                }
            }
        }

        @Override
        public void close() {
            recognizer.release();
        }
    }

    private static OfflineRecognizerConfig buildConfig(
        Path modelDirectory,
        LocalSpeechModelCatalog.ModelSpec spec,
        int numThreads,
        int tailPaddings,
        String languageHint
    ) {
        OfflineWhisperModelConfig whisper = OfflineWhisperModelConfig.builder()
            .setEncoder(modelDirectory.resolve(spec.encoderFile()).toString())
            .setDecoder(modelDirectory.resolve(spec.decoderFile()).toString())
            .setLanguage(languageHint == null ? "" : languageHint)
            .setTask("transcribe")
            .setTailPaddings(tailPaddings)
            .build();
        OfflineModelConfig model = OfflineModelConfig.builder()
            .setTokens(modelDirectory.resolve(spec.tokensFile()).toString())
            .setProvider("cpu")
            .setDebug(false)
            .setNumThreads(numThreads)
            .setWhisper(whisper)
            .build();
        FeatureConfig feature = FeatureConfig.builder().setSampleRate(RATE).setFeatureDim(80).build();
        return OfflineRecognizerConfig.builder().setFeatureConfig(feature).setOfflineModelConfig(model).build();
    }

    private record Clip(String name, Path path, String language, String reference) {
    }

    private record PreparedClip(Clip clip, short[] raw16k, short[] production16k) {
    }

    private record ModelRun(String id, Path directory, int threads) {
    }

    private record InputPcm(String name, short[] samples) {
    }
}

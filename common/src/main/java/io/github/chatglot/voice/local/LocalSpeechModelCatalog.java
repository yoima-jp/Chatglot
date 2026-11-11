package io.github.chatglot.voice.local;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Pinned, downloadable model metadata; models are never downloaded by this catalog. */
public final class LocalSpeechModelCatalog {
    public enum Family {
        WHISPER,
        SENSE_VOICE,
        OMNILINGUAL_CTC,
        NEMO_TRANSDUCER
    }

    public enum FileRole {
        ENCODER,
        DECODER,
        JOINER,
        MODEL,
        TOKENS,
        LICENSE,
        CONFIG
    }

    /** Paths required by sherpa-onnx for one model family. */
    public record ModelSpec(
        Family family,
        String encoderFile,
        String decoderFile,
        String modelFile,
        String tokensFile,
        String joinerFile
    ) {
        public ModelSpec {
            Objects.requireNonNull(family, "family");
            Objects.requireNonNull(tokensFile, "tokensFile");
            if (family == Family.WHISPER || family == Family.NEMO_TRANSDUCER) {
                Objects.requireNonNull(encoderFile, "encoderFile");
                Objects.requireNonNull(decoderFile, "decoderFile");
            } else {
                Objects.requireNonNull(modelFile, "modelFile");
            }
            if (family == Family.NEMO_TRANSDUCER) {
                Objects.requireNonNull(joinerFile, "joinerFile");
            }
        }

        /** Single-graph families and Whisper; NeMo transducers use the six-argument form. */
        public ModelSpec(Family family, String encoderFile, String decoderFile, String modelFile, String tokensFile) {
            this(family, encoderFile, decoderFile, modelFile, tokensFile, null);
        }
    }

    /** One immutable file in a model snapshot, pinned to a Hugging Face revision and SHA-256. */
    public record ModelFile(FileRole role, String fileName, String url, String sha256, long sizeBytes) {
        public ModelFile {
            Objects.requireNonNull(role, "role");
            Objects.requireNonNull(fileName, "fileName");
            Objects.requireNonNull(url, "url");
            Objects.requireNonNull(sha256, "sha256");
            if (fileName.isBlank() || fileName.contains("/") || fileName.contains("\\") || fileName.equals("..")) {
                throw new IllegalArgumentException("Model file name must be a single path component");
            }
            if (!sha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Model file SHA-256 must be 64 lowercase hex characters");
            }
            if (sizeBytes < 0) {
                throw new IllegalArgumentException("Model file size cannot be negative");
            }
        }
    }

    /** Immutable display, license, family, and file information for a model. */
    public record Model(
        String id,
        String displayName,
        Family family,
        String languages,
        long approximateDownloadBytes,
        String license,
        ModelSpec spec,
        List<ModelFile> files
    ) {
        public Model {
            files = List.copyOf(files);
        }

        public Optional<ModelFile> file(FileRole role) {
            return files.stream().filter(file -> file.role() == role).findFirst();
        }
    }

    private static final List<Model> MODELS = List.of(
        whisper(
            "whisper-tiny", "Whisper Tiny (multilingual)", "Multilingual; automatic language detection",
            103_610_003L, "MIT", "csukuangfj/sherpa-onnx-whisper-tiny",
            "65176e2deb88badc814a94058666cadccc29b61c", "tiny",
            "d24fb083ae3b1041fc24e97971d60e280c9342201fbb67b0ab428a8b4a51a434",
            12_937_772L,
            "d2fece8dd42771f1df975c6c0445770d0c292bf7547c2cae04a6c0cc57540925",
            89_855_401L,
            "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126",
            816_730L
        ),
        whisper(
            "whisper-base", "Whisper Base (multilingual)", "Multilingual; automatic language detection",
            160_609_290L, "MIT", "csukuangfj/sherpa-onnx-whisper-base",
            "bb53ee204431c90d314c1cc08d28d23e5b7927cc", "base",
            "0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11",
            29_120_534L,
            "9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d",
            130_672_026L,
            "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126",
            816_730L
        ),
        whisper(
            "whisper-small", "Whisper Small (multilingual)", "Multilingual; automatic language detection",
            375_485_327L, "MIT", "csukuangfj/sherpa-onnx-whisper-small",
            "8f3c18b358db4d1f2fc1eae49d75cd20989e4309", "small",
            "4cbe7b22fa9026b843b60a68640c747de05bafb1a11b57edc0e66c232d9f33a9",
            112_442_483L,
            "acad50b5c782696e91b55914cc5ab4f756f1532f76e22aa6fc615f39fb69a8ee",
            262_226_114L,
            "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126",
            816_730L
        ),
        model(
            "sense-voice-small", "SenseVoice Small", Family.SENSE_VOICE,
            "Chinese, English, Japanese, Korean, Cantonese", 239_549_806L,
            "FunASR Model Open Source License Agreement v1.1",
            new ModelSpec(Family.SENSE_VOICE, null, null, "model.int8.onnx", "tokens.txt"),
            List.of(
                file(FileRole.MODEL, "model.int8.onnx", "csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17", "2365baeacb507f821a0c8120fcee3d484dba7a07", "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51", 239_233_841L),
                file(FileRole.TOKENS, "tokens.txt", "csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17", "2365baeacb507f821a0c8120fcee3d484dba7a07", "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc", 315_894L),
                file(FileRole.LICENSE, "LICENSE", "csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17", "2365baeacb507f821a0c8120fcee3d484dba7a07", "221c6df10b0931a5629adad671ea48fb7747e034c414b6d2bfa275bc3dd4ea17", 71L)
            )
        ),
        model(
            "omnilingual-300m", "Omnilingual ASR CTC 300M (INT8)",
            Family.OMNILINGUAL_CTC, "1,600+ languages; no language hint or punctuation",
            328_185_583L, "Apache-2.0",
            new ModelSpec(Family.OMNILINGUAL_CTC, null, null, "model.int8.onnx", "tokens.txt"),
            List.of(
                file(FileRole.MODEL, "model.int8.onnx", "OpenVoiceOS/omnilingual-asr-ctc-300m-onnx", "bc55e1de19af8a907b0a010d06fc4637a2d5bf0c", "38a6cc569d46eb382f27d85b3208b883e834ff281b2057a606ec79e4ae501545", 328_094_283L),
                file(FileRole.TOKENS, "tokens.txt", "OpenVoiceOS/omnilingual-asr-ctc-300m-onnx", "bc55e1de19af8a907b0a010d06fc4637a2d5bf0c", "7d99997ef207ff14c2cfe825f2aa037528ea250113cc3c6392bfe49326884ba6", 90_630L),
                file(FileRole.CONFIG, "config.json", "OpenVoiceOS/omnilingual-asr-ctc-300m-onnx", "bc55e1de19af8a907b0a010d06fc4637a2d5bf0c", "c10a5f96010f25ddf32e84c389621db85bbeef4b458ec499931236f4552d6fe4", 89L),
                file(FileRole.LICENSE, "LICENSE", "OpenVoiceOS/omnilingual-asr-ctc-300m-onnx", "bc55e1de19af8a907b0a010d06fc4637a2d5bf0c", "a70a523bafbb595c2844104feb313d204904dac91c3d186c05f22a10a71c7a94", 581L)
            )
        ),
        model(
            "parakeet-tdt-0.6b-v3", "Parakeet TDT 0.6B v3 (INT8)",
            Family.NEMO_TRANSDUCER, "25 European languages; no language hint or language ID",
            670_576_784L, "CC-BY-4.0",
            new ModelSpec(
                Family.NEMO_TRANSDUCER, "encoder.int8.onnx", "decoder.int8.onnx", null, "tokens.txt", "joiner.int8.onnx"
            ),
            List.of(
                file(FileRole.ENCODER, "encoder.int8.onnx", "csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8", "ed5d745623472f97cfc2e6c2916ee248798fc5a8", "1afbe69c1ffdabee94755f42e4daf1d93549131a3da11356bda84fcef0f2c479", 652_282_294L),
                file(FileRole.DECODER, "decoder.int8.onnx", "csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8", "ed5d745623472f97cfc2e6c2916ee248798fc5a8", "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5", 11_845_274L),
                file(FileRole.JOINER, "joiner.int8.onnx", "csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8", "ed5d745623472f97cfc2e6c2916ee248798fc5a8", "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98", 6_355_277L),
                file(FileRole.TOKENS, "tokens.txt", "csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8", "ed5d745623472f97cfc2e6c2916ee248798fc5a8", "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d", 93_939L)
            )
        )
    );

    private LocalSpeechModelCatalog() {}

    public static List<Model> models() {
        return MODELS;
    }

    public static Optional<Model> find(String id) {
        return MODELS.stream().filter(model -> model.id().equals(id)).findFirst();
    }

    /** Identifies a complete catalog model directory by its required family files. */
    public static Optional<Model> identifyDirectory(Path directory) {
        if (directory == null || !Files.isDirectory(directory)) {
            return Optional.empty();
        }
        return MODELS.stream().filter(model -> model.files().stream()
            .filter(file -> file.role() != FileRole.LICENSE && file.role() != FileRole.CONFIG)
            .allMatch(file -> Files.isRegularFile(directory.resolve(file.fileName()))))
            .filter(model -> model.family() != Family.OMNILINGUAL_CTC
                || (Files.isRegularFile(directory.resolve("config.json")) && Files.isRegularFile(directory.resolve("LICENSE"))))
            .filter(model -> model.family() != Family.SENSE_VOICE || Files.isRegularFile(directory.resolve("LICENSE")))
            .findFirst();
    }

    /** Infers one supported model layout from a local model directory. */
    public static Optional<ModelSpec> inferSpecForDirectory(Path directory) throws java.io.IOException {
        Optional<Model> catalogModel = identifyDirectory(directory);
        if (catalogModel.isPresent()) {
            return Optional.of(catalogModel.get().spec());
        }
        if (directory == null || !Files.isDirectory(directory)) {
            return Optional.empty();
        }
        if (Files.isRegularFile(directory.resolve("model.int8.onnx")) || Files.isRegularFile(directory.resolve("model.onnx"))) {
            if (!Files.isRegularFile(directory.resolve("tokens.txt"))) {
                return Optional.empty();
            }
            String modelFile = Files.isRegularFile(directory.resolve("model.int8.onnx")) ? "model.int8.onnx" : "model.onnx";
            Family family = Files.isRegularFile(directory.resolve("config.json")) ? Family.OMNILINGUAL_CTC : Family.SENSE_VOICE;
            return Optional.of(new ModelSpec(family, null, null, modelFile, "tokens.txt"));
        }

        try (var paths = Files.list(directory)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                String fileName = path.getFileName().toString();
                int encoderIndex = fileName.indexOf("encoder");
                if (encoderIndex < 0 || !(fileName.endsWith(".onnx") || fileName.endsWith(".int8.onnx"))) {
                    continue;
                }
                String prefix = fileName.substring(0, encoderIndex);
                String suffix = fileName.substring(encoderIndex + "encoder".length());
                String decoder = prefix + "decoder" + suffix;
                if (!Files.isRegularFile(directory.resolve(decoder))) {
                    continue;
                }
                String prefixedTokens = prefix.isEmpty() ? "tokens.txt" : prefix.substring(0, prefix.length() - 1) + "-tokens.txt";
                String tokens = Files.isRegularFile(directory.resolve(prefixedTokens)) ? prefixedTokens : "tokens.txt";
                if (Files.isRegularFile(directory.resolve(tokens))) {
                    // A joiner graph identifies a transducer snapshot (NeMo exports such as Parakeet);
                    // Whisper snapshots only carry the encoder/decoder pair.
                    String joiner = prefix + "joiner" + suffix;
                    if (Files.isRegularFile(directory.resolve(joiner))) {
                        return Optional.of(new ModelSpec(Family.NEMO_TRANSDUCER, fileName, decoder, null, tokens, joiner));
                    }
                    return Optional.of(new ModelSpec(Family.WHISPER, fileName, decoder, null, tokens));
                }
            }
        }
        return Optional.empty();
    }

    private static Model whisper(
        String id,
        String displayName,
        String languages,
        long approximateBytes,
        String license,
        String repo,
        String revision,
        String prefix,
        String encoderSha256,
        long encoderBytes,
        String decoderSha256,
        long decoderBytes,
        String tokensSha256,
        long tokensBytes
    ) {
        return model(
            id, displayName, Family.WHISPER, languages, approximateBytes, license,
            new ModelSpec(Family.WHISPER, prefix + "-encoder.int8.onnx", prefix + "-decoder.int8.onnx", null, prefix + "-tokens.txt"),
            List.of(
                file(FileRole.ENCODER, prefix + "-encoder.int8.onnx", repo, revision, encoderSha256, encoderBytes),
                file(FileRole.DECODER, prefix + "-decoder.int8.onnx", repo, revision, decoderSha256, decoderBytes),
                file(FileRole.TOKENS, prefix + "-tokens.txt", repo, revision, tokensSha256, tokensBytes)
            )
        );
    }

    private static Model model(
        String id,
        String displayName,
        Family family,
        String languages,
        long approximateBytes,
        String license,
        ModelSpec spec,
        List<ModelFile> files
    ) {
        return new Model(id, displayName, family, languages, approximateBytes, license, spec, files);
    }

    private static ModelFile file(
        FileRole role,
        String fileName,
        String repo,
        String revision,
        String sha256,
        long sizeBytes
    ) {
        return new ModelFile(
            role,
            fileName,
            "https://huggingface.co/" + repo + "/resolve/" + revision + "/" + fileName,
            sha256,
            sizeBytes
        );
    }
}

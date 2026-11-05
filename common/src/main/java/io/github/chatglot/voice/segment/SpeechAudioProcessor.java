package io.github.chatglot.voice.segment;

import java.util.Optional;

/** Applies the production speech gate, silence trim, and utterance-wide level normalization. */
public final class SpeechAudioProcessor {
    // 320 samples make each activity measurement a 20 ms window at the recognizer's 16 kHz rate.
    public static final int FRAME_SAMPLES = 320;
    private static final SpeechActivityDetector DEFAULT_DETECTOR = new RmsSpeechActivityDetector();

    private SpeechAudioProcessor() {}

    public static Optional<short[]> process(short[] samples) {
        return process(samples, DEFAULT_DETECTOR);
    }

    static Optional<short[]> process(short[] samples, SpeechActivityDetector detector) {
        Optional<SpeechActivityDetector.Activity> detected = detector.detect(samples, 0, samples.length, FRAME_SAMPLES);
        if (detected.isEmpty()) {
            return Optional.empty();
        }
        SpeechActivityDetector.Activity activity = detected.get();
        short[] trimmed = new short[activity.endSample() - activity.startSample()];
        System.arraycopy(samples, activity.startSample(), trimmed, 0, trimmed.length);
        return Optional.of(SpeechLevelNormalizer.normalize(trimmed));
    }
}

package io.github.chatglot.voice.segment;

import java.util.Optional;

/** Applies the production speech gate, silence trim, and utterance-wide level normalization. */
public final class SpeechAudioProcessor {
    // 320 samples make each activity measurement a 20 ms window at the recognizer's 16 kHz rate.
    public static final int FRAME_SAMPLES = 320;
    private static final int SAMPLE_RATE = 16_000;
    // Preserve low-level SAPI phonemes that remain audible after the 18% activity cutoff.
    private static final double MINIMUM_QUIET_TAIL_RMS = 100.0D;
    // Bound recovery to a short post-speech window so later background noise is not retained.
    private static final int QUIET_TAIL_SCAN_MILLIS = 500;
    // Whisper needs this much recorded post-phoneme context to decode soft final syllables; quiet FLEURS tails stay trimmed.
    private static final int QUIET_TAIL_PADDING_MILLIS = 300;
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
        int endSample = preserveQuietSpeechTail(samples, activity.endSample());
        short[] trimmed = new short[endSample - activity.startSample()];
        System.arraycopy(samples, activity.startSample(), trimmed, 0, trimmed.length);
        // Use the gate's voiced frames so long pauses do not dilute the input level estimate.
        short[] normalized = activity.voicedSamples() > 0
            ? SpeechLevelNormalizer.normalize(trimmed, activity.voicedSumSquares(), activity.voicedSamples())
            : SpeechLevelNormalizer.normalize(trimmed);
        return Optional.of(normalized);
    }

    private static int preserveQuietSpeechTail(short[] samples, int detectedEndSample) {
        int scanEndSample = Math.min(
            samples.length, detectedEndSample + SAMPLE_RATE * QUIET_TAIL_SCAN_MILLIS / 1_000
        );
        int lastSignalEndSample = -1;
        for (int frameStart = detectedEndSample; frameStart < scanEndSample; frameStart += FRAME_SAMPLES) {
            int frameEnd = Math.min(scanEndSample, frameStart + FRAME_SAMPLES);
            long sumSquares = 0L;
            for (int index = frameStart; index < frameEnd; index++) {
                sumSquares += samples[index] * (long) samples[index];
            }
            double rms = Math.sqrt(sumSquares / (double) (frameEnd - frameStart));
            if (rms >= MINIMUM_QUIET_TAIL_RMS) {
                lastSignalEndSample = frameEnd;
            }
        }
        if (lastSignalEndSample < 0) {
            return detectedEndSample;
        }
        return Math.min(samples.length,
            lastSignalEndSample + SAMPLE_RATE * QUIET_TAIL_PADDING_MILLIS / 1_000);
    }
}

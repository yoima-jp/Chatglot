package io.github.chatglot.voice.segment;

import java.util.Arrays;
import java.util.Optional;

/** Applies the production speech gate, silence trim, and utterance-wide level normalization. */
public final class SpeechAudioProcessor {
    // 320 samples make each activity measurement a 20 ms window at the recognizer's 16 kHz rate.
    public static final int FRAME_SAMPLES = 320;
    private static final int SAMPLE_RATE = 16_000;
    // 7% stays below the gate's 18% activity floor so weak final phonemes can be recovered.
    private static final double MINIMUM_QUIET_TAIL_SPEECH_RATIO = 0.07D;
    // A 30% RMS margin identifies stationary noise and rejects it from the preserved tail.
    private static final double MINIMUM_QUIET_TAIL_NOISE_RATIO = 1.3D;
    // Require 100 ms of stable tail frames before estimating noise without a pre-speech reference.
    private static final int MINIMUM_QUIET_TAIL_NOISE_FRAMES = 5;
    // Bound recovery to a short post-speech window so later background noise is not retained.
    private static final int QUIET_TAIL_SCAN_MILLIS = 500;
    // Keep 300 ms after the last tail frame to give recognizers post-phoneme context.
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
        int endSample = preserveQuietSpeechTail(samples, activity);
        short[] trimmed = new short[endSample - activity.startSample()];
        System.arraycopy(samples, activity.startSample(), trimmed, 0, trimmed.length);
        // Use the gate's voiced frames so long pauses do not dilute the input level estimate.
        short[] normalized = activity.voicedSamples() > 0
            ? SpeechLevelNormalizer.normalize(trimmed, activity.voicedSumSquares(), activity.voicedSamples())
            : SpeechLevelNormalizer.normalize(trimmed);
        return Optional.of(normalized);
    }

    private static int preserveQuietSpeechTail(short[] samples, SpeechActivityDetector.Activity activity) {
        int detectedEndSample = activity.endSample();
        int scanEndSample = Math.min(
            samples.length, detectedEndSample + SAMPLE_RATE * QUIET_TAIL_SCAN_MILLIS / 1_000
        );
        int frameCount = (scanEndSample - detectedEndSample + FRAME_SAMPLES - 1) / FRAME_SAMPLES;
        double[] frameRms = new double[frameCount];
        double[] sortedFrameRms = new double[frameCount];
        double voicedRms = activity.voicedSamples() > 0
            ? Math.sqrt(activity.voicedSumSquares() / (double) activity.voicedSamples())
            : activity.endSample() > activity.startSample()
                ? frameRms(samples, activity.startSample(), activity.endSample())
                : 0.0D;
        int frameIndex = 0;
        for (int frameStart = detectedEndSample; frameStart < scanEndSample; frameStart += FRAME_SAMPLES) {
            int frameEnd = Math.min(scanEndSample, frameStart + FRAME_SAMPLES);
            double rms = frameRms(samples, frameStart, frameEnd);
            frameRms[frameIndex] = rms;
            sortedFrameRms[frameIndex] = rms;
            frameIndex++;
        }
        double noiseRms = estimateQuietTailNoiseRms(samples, activity.startSample(), sortedFrameRms, voicedRms);
        double minimumTailRms = Math.max(
            voicedRms * MINIMUM_QUIET_TAIL_SPEECH_RATIO,
            noiseRms * MINIMUM_QUIET_TAIL_NOISE_RATIO
        );
        int lastSignalEndSample = -1;
        for (int index = 0, frameStart = detectedEndSample; index < frameCount; index++, frameStart += FRAME_SAMPLES) {
            int frameEnd = Math.min(scanEndSample, frameStart + FRAME_SAMPLES);
            if (frameRms[index] >= minimumTailRms) {
                lastSignalEndSample = frameEnd;
            }
        }
        if (lastSignalEndSample < 0) {
            return detectedEndSample;
        }
        return Math.min(samples.length,
            lastSignalEndSample + SAMPLE_RATE * QUIET_TAIL_PADDING_MILLIS / 1_000);
    }

    private static double estimateQuietTailNoiseRms(
        short[] samples, int activityStartSample, double[] tailFrameRms, double voicedRms
    ) {
        int lookbackSamples = SAMPLE_RATE * QUIET_TAIL_SCAN_MILLIS / 1_000;
        int lookbackStartSample = Math.max(0, activityStartSample - lookbackSamples);
        int lookbackFrameCount = activityStartSample <= lookbackStartSample
            ? 0
            : (activityStartSample - lookbackStartSample) / FRAME_SAMPLES;
        if (lookbackFrameCount == 0) {
            double[] sortedTailRms = tailFrameRms.clone();
            Arrays.sort(sortedTailRms);
            double quietFrameLimit = voicedRms * MINIMUM_QUIET_TAIL_SPEECH_RATIO;
            double lowTailRms = percentile(sortedTailRms, 0.10D);
            double highTailRms = percentile(sortedTailRms, 0.90D);
            if (sortedTailRms.length >= MINIMUM_QUIET_TAIL_NOISE_FRAMES
                && lowTailRms > quietFrameLimit
                && highTailRms / lowTailRms <= MINIMUM_QUIET_TAIL_NOISE_RATIO) {
                // A stable tail above the speech-relative floor is continuous noise without a pre-speech sample.
                return lowerQuartile(sortedTailRms);
            }

            // Without a pre-speech reference, frames above the speech-relative floor may be weak phonemes.
            double[] quietFrameRms = Arrays.stream(tailFrameRms)
                .filter(rms -> rms <= quietFrameLimit)
                .toArray();
            Arrays.sort(quietFrameRms);
            return lowerQuartile(quietFrameRms);
        }

        // Prefer nearby pre-speech windows so a long quiet final phoneme does not inflate the noise estimate.
        double[] lookbackFrameRms = new double[lookbackFrameCount];
        for (int index = 0; index < lookbackFrameCount; index++) {
            int frameEnd = activityStartSample - index * FRAME_SAMPLES;
            lookbackFrameRms[index] = frameRms(samples, frameEnd - FRAME_SAMPLES, frameEnd);
        }
        Arrays.sort(lookbackFrameRms);
        return lowerQuartile(lookbackFrameRms);
    }

    private static double lowerQuartile(double[] sortedRms) {
        // The lower quartile limits the effect of occasional louder frames on the local noise estimate.
        return sortedRms.length == 0 ? 0.0D : sortedRms[(sortedRms.length - 1) / 4];
    }

    private static double percentile(double[] sortedRms, double percentile) {
        if (sortedRms.length == 0) {
            return 0.0D;
        }
        int index = (int) Math.round((sortedRms.length - 1) * percentile);
        return sortedRms[index];
    }

    private static double frameRms(short[] samples, int startSample, int endSample) {
        long sumSquares = 0L;
        for (int index = startSample; index < endSample; index++) {
            sumSquares += samples[index] * (long) samples[index];
        }
        return Math.sqrt(sumSquares / (double) (endSample - startSample));
    }
}

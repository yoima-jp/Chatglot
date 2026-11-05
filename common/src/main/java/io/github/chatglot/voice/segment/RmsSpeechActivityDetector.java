package io.github.chatglot.voice.segment;

import java.util.Arrays;
import java.util.Optional;

public final class RmsSpeechActivityDetector implements SpeechActivityDetector {
    // Ignore only near-digital-zero frames; this is far below the quietest target speech (~18 RMS).
    public static final double DIGITAL_SILENCE_RMS_FLOOR = 2.0;
    // Speech frame levels usually vary more than steady fan or electronic noise by this ratio.
    public static final double MINIMUM_P90_TO_P10_RATIO = 1.5;
    // Frames below this fraction of the utterance's p90 level are treated as silence for trimming.
    public static final double MINIMUM_VOICED_FRAME_RATIO = 0.18;
    // Keep brief replies while rejecting clicks and other transients shorter than speech.
    public static final int MINIMUM_VOICED_MILLIS = 250;
    // Use robust inner percentiles so a few silence frames or clicks do not decide the shape test.
    private static final double LOWER_LEVEL_PERCENTILE = 0.10;
    private static final double UPPER_LEVEL_PERCENTILE = 0.90;
    // Production PCM is downsampled to 16 kHz before the shared gate runs.
    private static final int SAMPLE_RATE_16K = 16_000;

    @Override
    public Optional<Activity> detect(short[] samples, int offset, int length, int frameLength) {
        if (samples == null || offset < 0 || length <= 0 || frameLength <= 0 || offset + length > samples.length) {
            return Optional.empty();
        }

        int frameCount = (length + frameLength - 1) / frameLength;
        double[] frameRms = new double[frameCount];
        long[] frameSumSquares = new long[frameCount];
        double[] signalFrameRms = new double[frameCount];
        int signalFrameCount = 0;
        for (int frame = 0; frame < frameCount; frame++) {
            int frameStart = frame * frameLength;
            int frameSize = Math.min(frameLength, length - frameStart);
            long sumSquares = sumSquares(samples, offset + frameStart, frameSize);
            double rms = Math.sqrt(sumSquares / (double) frameSize);
            frameRms[frame] = rms;
            frameSumSquares[frame] = sumSquares;
            if (rms >= DIGITAL_SILENCE_RMS_FLOOR) {
                signalFrameRms[signalFrameCount++] = rms;
            }
        }
        if (signalFrameCount < 2) {
            return Optional.empty();
        }

        double[] sortedRms = Arrays.copyOf(signalFrameRms, signalFrameCount);
        Arrays.sort(sortedRms);
        double p10 = percentile(sortedRms, LOWER_LEVEL_PERCENTILE);
        double p90 = percentile(sortedRms, UPPER_LEVEL_PERCENTILE);
        if (p90 / Math.max(p10, DIGITAL_SILENCE_RMS_FLOOR) < MINIMUM_P90_TO_P10_RATIO) {
            return Optional.empty();
        }

        double voicedFrameFloor = p90 * MINIMUM_VOICED_FRAME_RATIO;
        int firstVoicedSample = -1;
        int lastVoicedSample = -1;
        int voicedSamples = 0;
        long voicedSumSquares = 0;
        for (int frame = 0; frame < frameCount; frame++) {
            if (frameRms[frame] < voicedFrameFloor) {
                continue;
            }
            int frameStart = frame * frameLength;
            int frameEnd = Math.min(length, frameStart + frameLength);
            if (firstVoicedSample < 0) {
                firstVoicedSample = frameStart;
            }
            lastVoicedSample = frameEnd;
            voicedSamples += frameEnd - frameStart;
            voicedSumSquares += frameSumSquares[frame];
        }
        if (voicedSamples < SAMPLE_RATE_16K * MINIMUM_VOICED_MILLIS / 1_000) {
            return Optional.empty();
        }
        return Optional.of(new Activity(firstVoicedSample, lastVoicedSample, voicedSumSquares, voicedSamples));
    }

    private static long sumSquares(short[] samples, int offset, int length) {
        long sumSquares = 0;
        for (int index = offset; index < offset + length; index++) {
            long sample = samples[index];
            sumSquares += sample * sample;
        }
        return sumSquares;
    }

    private static double percentile(double[] sorted, double percentile) {
        int index = (int) Math.round((sorted.length - 1) * percentile);
        return sorted[index];
    }
}

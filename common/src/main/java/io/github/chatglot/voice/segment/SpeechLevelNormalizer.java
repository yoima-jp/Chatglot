package io.github.chatglot.voice.segment;

public final class SpeechLevelNormalizer {
    // -21 dBFS is a practical recognizer input level near the requested -23 to -20 dBFS range.
    public static final double TARGET_RMS_DBFS = -21.0;
    // A 256x ceiling (+48 dB) lifts RMS-18 FLEURS audio to target without unbounded gain.
    public static final double MAXIMUM_GAIN = 256.0;
    // Keep digital silence and tiny quantization residue from being raised into audible input.
    public static final double MINIMUM_INPUT_RMS = 2.0;
    private static final double PCM16_MAXIMUM = 32_767.0;
    private static final double TARGET_RMS = PCM16_MAXIMUM * Math.pow(10.0, TARGET_RMS_DBFS / 20.0);

    private SpeechLevelNormalizer() {}

    public static short[] normalize(short[] samples) {
        long sumSquares = 0L;
        for (short sample : samples) {
            sumSquares += sample * (long) sample;
        }
        return normalize(samples, sumSquares, samples.length);
    }

    static short[] normalize(short[] samples, long levelSumSquares, int levelSamples) {
        if (samples.length == 0) {
            return samples.clone();
        }
        int peak = 0;
        for (short sample : samples) {
            peak = Math.max(peak, Math.abs((int) sample));
        }
        double rms = levelSamples <= 0 ? 0.0 : Math.sqrt(levelSumSquares / (double) levelSamples);
        if (rms < MINIMUM_INPUT_RMS || peak == 0) {
            return samples.clone();
        }

        double gain = Math.min(MAXIMUM_GAIN, TARGET_RMS / rms);
        gain = Math.min(gain, PCM16_MAXIMUM / peak);
        short[] normalized = new short[samples.length];
        for (int index = 0; index < samples.length; index++) {
            long scaled = Math.round(samples[index] * gain);
            normalized[index] = (short) Math.clamp(scaled, Short.MIN_VALUE, Short.MAX_VALUE);
        }
        return normalized;
    }
}

package io.github.chatglot.voice.segment;

public final class PcmResampler {
    private static final int INPUT_RATE = 48_000;
    private static final int OUTPUT_RATE = 16_000;
    private static final int DECIMATION = INPUT_RATE / OUTPUT_RATE;
    private static final int HALF_TAPS = 30;
    private static final double CUTOFF_CYCLES_PER_INPUT_SAMPLE = 0.145;
    private static final double[] FILTER = createFilter();

    private PcmResampler() {
    }

    public static short[] downsample48kTo16k(short[] input) {
        if (input == null || input.length == 0) {
            return new short[0];
        }
        short[] output = new short[(input.length + DECIMATION - 1) / DECIMATION];
        for (int outputIndex = 0; outputIndex < output.length; outputIndex++) {
            int center = outputIndex * DECIMATION;
            double value = 0.0;
            for (int tap = -HALF_TAPS; tap <= HALF_TAPS; tap++) {
                int inputIndex = center + tap;
                inputIndex = Math.max(0, Math.min(input.length - 1, inputIndex));
                value += input[inputIndex] * FILTER[tap + HALF_TAPS];
            }
            output[outputIndex] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(value)));
        }
        return output;
    }

    private static double[] createFilter() {
        double[] filter = new double[HALF_TAPS * 2 + 1];
        double sum = 0.0;
        for (int tap = -HALF_TAPS; tap <= HALF_TAPS; tap++) {
            double windowPosition = (tap + HALF_TAPS) / (double) (HALF_TAPS * 2);
            double window = 0.42 - 0.5 * Math.cos(2.0 * Math.PI * windowPosition)
                + 0.08 * Math.cos(4.0 * Math.PI * windowPosition);
            double ideal = tap == 0
                ? 2.0 * CUTOFF_CYCLES_PER_INPUT_SAMPLE
                : Math.sin(2.0 * Math.PI * CUTOFF_CYCLES_PER_INPUT_SAMPLE * tap) / (Math.PI * tap);
            double coefficient = ideal * window;
            filter[tap + HALF_TAPS] = coefficient;
            sum += coefficient;
        }
        for (int index = 0; index < filter.length; index++) {
            filter[index] /= sum;
        }
        return filter;
    }
}

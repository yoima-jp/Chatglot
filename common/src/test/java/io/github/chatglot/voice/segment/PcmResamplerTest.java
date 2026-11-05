package io.github.chatglot.voice.segment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PcmResamplerTest {
    @Test
    void preservesLowFrequenciesAndSuppressesAliasedHighFrequencies() {
        short[] lowTone = tone(48_000, 1_000, 8_000);
        short[] highTone = tone(48_000, 12_000, 8_000);

        short[] lowOutput = PcmResampler.downsample48kTo16k(lowTone);
        short[] highOutput = PcmResampler.downsample48kTo16k(highTone);

        assertEquals(2_667, lowOutput.length);
        assertTrue(rms(lowOutput, 100, lowOutput.length - 100) > 6_500.0);
        assertTrue(rms(highOutput, 100, highOutput.length - 100) < 300.0);
    }

    @Test
    void returnsAnEmptyArrayForEmptyInput() {
        assertEquals(0, PcmResampler.downsample48kTo16k(new short[0]).length);
    }

    private static short[] tone(int sampleRate, int frequency, int samples) {
        short[] pcm = new short[samples];
        for (int index = 0; index < samples; index++) {
            pcm[index] = (short) Math.round(10_000 * Math.sin(2.0 * Math.PI * frequency * index / sampleRate));
        }
        return pcm;
    }

    private static double rms(short[] samples, int offset, int length) {
        long squares = 0;
        for (int index = offset; index < offset + length; index++) {
            squares += (long) samples[index] * samples[index];
        }
        return Math.sqrt(squares / (double) length);
    }
}

package io.github.chatglot.voice.segment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SpeechLevelNormalizerTest {
    @Test
    void liftsVeryQuietSpeechTowardTheTargetLevel() {
        short[] quietSpeech = sine(3_200, 26);

        short[] normalized = SpeechLevelNormalizer.normalize(quietSpeech);

        assertTrue(rms(normalized) > 2_500.0);
        assertTrue(20.0 * Math.log10(rms(normalized) / rms(quietSpeech)) > 40.0);
        assertTrue(peak(normalized) <= Short.MAX_VALUE);
    }

    @Test
    void lowersLoudSpeechWithoutClippingEitherPolarity() {
        short[] loudSpeech = new short[3_200];
        for (int index = 0; index < loudSpeech.length; index++) {
            loudSpeech[index] = index % 2 == 0 ? Short.MAX_VALUE : Short.MIN_VALUE;
        }

        short[] normalized = SpeechLevelNormalizer.normalize(loudSpeech);

        assertTrue(peak(normalized) <= Short.MAX_VALUE);
        assertTrue(rms(normalized) < rms(loudSpeech));
        assertTrue(rms(normalized) > 2_500.0);
    }

    @Test
    void leavesDigitalSilenceUnchangedAndTheSharedGateRejectsIt() {
        short[] silence = new short[3_200];

        assertEquals(0.0, rms(SpeechLevelNormalizer.normalize(silence)));
        assertTrue(SpeechAudioProcessor.process(silence).isEmpty());
    }

    private static short[] sine(int length, int peak) {
        short[] samples = new short[length];
        for (int index = 0; index < length; index++) {
            samples[index] = (short) Math.round(peak * Math.sin(2.0 * Math.PI * 440 * index / 16_000.0));
        }
        return samples;
    }

    private static double rms(short[] samples) {
        double sumSquares = 0.0;
        for (short sample : samples) {
            sumSquares += sample * (double) sample;
        }
        return Math.sqrt(sumSquares / samples.length);
    }

    private static int peak(short[] samples) {
        int peak = 0;
        for (short sample : samples) {
            peak = Math.max(peak, Math.abs((int) sample));
        }
        return peak;
    }
}

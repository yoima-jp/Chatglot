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

    @Test
    void internalPauseDoesNotIncreaseGainForVoicedFrames() {
        short[] firstHalf = modulatedSpeech(6_400);
        short[] continuousSpeech = new short[12_800];
        System.arraycopy(firstHalf, 0, continuousSpeech, 0, firstHalf.length);
        System.arraycopy(firstHalf, 0, continuousSpeech, firstHalf.length, firstHalf.length);
        short[] speechWithPause = new short[12_800 + 32_000];
        System.arraycopy(firstHalf, 0, speechWithPause, 0, firstHalf.length);
        System.arraycopy(firstHalf, 0, speechWithPause, firstHalf.length + 32_000, firstHalf.length);

        short[] normalizedContinuous = SpeechAudioProcessor.process(continuousSpeech).orElseThrow();
        short[] normalizedWithPause = SpeechAudioProcessor.process(speechWithPause).orElseThrow();

        double continuousRms = rms(normalizedContinuous);
        double pausedVoicedRms = voicedRms(normalizedWithPause, 6_400, 32_000);
        assertEquals(continuousRms, pausedVoicedRms, continuousRms * 0.02);
    }

    private static short[] modulatedSpeech(int length) {
        short[] samples = new short[length];
        for (int index = 0; index < samples.length; index++) {
            double time = index / 16_000.0;
            double envelope = 0.35 + 0.65 * Math.abs(Math.sin(2.0 * Math.PI * 3.5 * time));
            samples[index] = (short) Math.round(2_000 * envelope * Math.sin(2.0 * Math.PI * 440 * time));
        }
        return samples;
    }

    private static double voicedRms(short[] samples, int voicedLength, int pauseLength) {
        double sumSquares = 0.0;
        for (int index = 0; index < voicedLength; index++) {
            sumSquares += samples[index] * (double) samples[index];
            int secondVoicedIndex = voicedLength + pauseLength + index;
            sumSquares += samples[secondVoicedIndex] * (double) samples[secondVoicedIndex];
        }
        return Math.sqrt(sumSquares / (2.0 * voicedLength));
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

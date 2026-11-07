package io.github.chatglot.voice.segment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.Test;

class SpeechAudioProcessorTest {
    @Test
    void acceptsQuietAndLoudSpeechAndTrimsLeadingAndTrailingSilence() {
        for (int peak : new int[] {27, 24_800}) {
            short[] speech = speechWithSilence(peak);

            Optional<short[]> processed = SpeechAudioProcessor.process(speech);

            assertTrue(processed.isPresent(), "speech peak " + peak);
            assertEquals(4_800, processed.get().length);
            assertTrue(rms(processed.get()) > 2_500.0);
            assertTrue(peak(processed.get()) <= Short.MAX_VALUE);
        }
    }

    @Test
    void rejectsSilenceSteadyFanLikeNoiseAndShortClicks() {
        assertFalse(SpeechAudioProcessor.process(new short[16_000]).isPresent());

        short[] steadyNoise = new short[16_000];
        for (int index = 0; index < steadyNoise.length; index++) {
            steadyNoise[index] = (short) Math.round(800 * Math.sin(2.0 * Math.PI * 50 * index / 16_000.0));
        }
        assertFalse(SpeechAudioProcessor.process(steadyNoise).isPresent());

        short[] click = new short[16_000];
        for (int index = 0; index < 480; index++) {
            click[4_000 + index] = (short) (index % 2 == 0 ? 8_000 : -8_000);
        }
        assertFalse(SpeechAudioProcessor.process(click).isPresent());
    }

    @Test
    void keepsAThreeHundredMillisecondVoicedReply() {
        assertTrue(SpeechAudioProcessor.process(speechWithSilence(5_000)).isPresent());
    }

    @Test
    void preservesQuietTailRelativeToTheVoicedLevelWithoutBackgroundNoise() {
        int voicedSamples = 8_000;
        int quietTailSamples = 6_400;
        short[] samples = speechWithQuietTail(400, 65, voicedSamples, quietTailSamples, 12_800);

        Optional<short[]> processed = SpeechAudioProcessor.process(samples);

        assertTrue(processed.isPresent());
        assertEquals(voicedSamples + quietTailSamples + 4_800, processed.get().length);
        assertTrue(
            rms(processed.get(), voicedSamples, voicedSamples + quietTailSamples) > 0.0,
            "the quiet tail should survive normalization"
        );
    }

    @Test
    void excludesBackgroundNoiseFromThePreservedTail() {
        int voicedSamples = 8_000;
        short[] samples = speechWithNoiseTail(10_000, voicedSamples, 12_800, 600.0D);

        Optional<short[]> processed = SpeechAudioProcessor.process(samples);

        assertTrue(processed.isPresent());
        assertEquals(voicedSamples, processed.get().length);
    }

    private static short[] speechWithQuietTail(
        int speechPeak, int tailPeak, int voicedSamples, int tailSamples, int trailingSilenceSamples
    ) {
        short[] samples = new short[voicedSamples + tailSamples + trailingSilenceSamples];
        for (int index = 0; index < voicedSamples; index++) {
            samples[index] = (short) Math.round(speechPeak * Math.sin(2.0 * Math.PI * 440 * index / 16_000.0));
        }
        for (int index = 0; index < tailSamples; index++) {
            int sampleIndex = voicedSamples + index;
            samples[sampleIndex] = (short) Math.round(tailPeak * Math.sin(2.0 * Math.PI * 440 * sampleIndex / 16_000.0));
        }
        return samples;
    }

    private static short[] speechWithNoiseTail(int speechPeak, int voicedSamples, int noiseSamples, double noiseRms) {
        short[] samples = new short[voicedSamples + noiseSamples];
        Random random = new Random(4_281L);
        for (int index = 0; index < samples.length; index++) {
            samples[index] = (short) Math.round(random.nextGaussian() * noiseRms);
        }
        for (int index = 0; index < voicedSamples; index++) {
            int sampleIndex = index;
            samples[sampleIndex] = (short) Math.round(
                speechPeak * Math.sin(2.0 * Math.PI * 440 * index / 16_000.0) + samples[sampleIndex]
            );
        }
        return samples;
    }

    private static short[] speechWithSilence(int peak) {
        int padding = 4_800;
        short[] samples = new short[padding * 2 + 4_800];
        for (int index = 0; index < 4_800; index++) {
            double time = index / 16_000.0;
            double envelope = 0.35 + 0.65 * Math.abs(Math.sin(2.0 * Math.PI * 3.5 * time));
            samples[padding + index] = (short) Math.round(
                peak * envelope * Math.sin(2.0 * Math.PI * 440 * time)
            );
        }
        return samples;
    }

    private static double rms(short[] samples) {
        return rms(samples, 0, samples.length);
    }

    private static double rms(short[] samples, int startSample, int endSample) {
        double sumSquares = 0.0;
        for (int index = startSample; index < endSample; index++) {
            sumSquares += samples[index] * (double) samples[index];
        }
        return Math.sqrt(sumSquares / (endSample - startSample));
    }

    private static int peak(short[] samples) {
        int peak = 0;
        for (short sample : samples) {
            peak = Math.max(peak, Math.abs((int) sample));
        }
        return peak;
    }
}

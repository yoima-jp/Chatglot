package io.github.chatglot.voice.segment;

public final class RmsSpeechActivityDetector implements SpeechActivityDetector {
    // Initial floor for SVC audio; tune with real voice captures before changing it.
    public static final double MINIMUM_RMS = 180.0;

    @Override
    public boolean isVoiced(short[] samples, int offset, int length) {
        if (length <= 0) {
            return false;
        }
        long sumSquares = 0;
        for (int index = offset; index < offset + length; index++) {
            long sample = samples[index];
            sumSquares += sample * sample;
        }
        return Math.sqrt(sumSquares / (double) length) >= MINIMUM_RMS;
    }
}

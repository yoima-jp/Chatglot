package io.github.chatglot.voice.segment;

public interface SpeechActivityDetector {
    boolean isVoiced(short[] samples, int offset, int length);
}

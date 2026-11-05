package io.github.chatglot.voice.segment;

import java.util.Optional;

public interface SpeechActivityDetector {
    Optional<Activity> detect(short[] samples, int offset, int length, int frameLength);

    record Activity(int startSample, int endSample) {}
}

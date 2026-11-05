package io.github.chatglot.voice;

import io.github.chatglot.translation.TranslationException;

public record VoiceCaptionNotice(Kind kind, String providerId, TranslationException failure) {
    public enum Kind {
        LOCAL_ENGINE_UNAVAILABLE,
        SVC_API_UNSUPPORTED,
        RECOGNITION_FAILED,
        TRANSLATION_FAILED,
        RECORDING_LIMIT_REACHED,
        RECORDING_FAILED
    }
}

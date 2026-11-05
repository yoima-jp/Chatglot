package io.github.chatglot.voice.stt;

import io.github.chatglot.translation.TranslationException;

public final class SpeechRecognitionException extends Exception {
    private final TranslationException translationFailure;

    public SpeechRecognitionException(TranslationException translationFailure) {
        super(translationFailure.getMessage(), translationFailure);
        this.translationFailure = translationFailure;
    }

    public TranslationException translationFailure() {
        return translationFailure;
    }
}

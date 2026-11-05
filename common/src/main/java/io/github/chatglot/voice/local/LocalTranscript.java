package io.github.chatglot.voice.local;

/** A transcript and, when supplied by the model, its detected language. */
public record LocalTranscript(String text, String language) {
    public LocalTranscript {
        text = text == null ? "" : text;
        language = language == null || language.isBlank() ? null : language;
    }
}

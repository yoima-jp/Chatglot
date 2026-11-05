package io.github.chatglot.voice;

import java.util.UUID;

public record VoiceCaption(
    long utteranceId,
    String speakerKey,
    String channelId,
    UUID entityId,
    String speakerLabel,
    VoiceSpeaker.Kind kind,
    String originalText,
    String translatedText,
    String sourceLanguage,
    State state,
    long createdAtMillis,
    long updatedAtMillis
) {
    public enum State {
        TRANSLATING,
        DONE,
        ERROR
    }
}

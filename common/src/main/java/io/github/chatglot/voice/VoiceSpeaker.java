package io.github.chatglot.voice;

import java.util.UUID;

public record VoiceSpeaker(String channelId, UUID entityId, Kind kind, String label) {
    public static final String UNKNOWN_LABEL = "Unknown speaker";

    public VoiceSpeaker {
        channelId = channelId == null ? "unknown" : channelId;
        kind = kind == null ? Kind.STATIC : kind;
        label = label == null || label.isBlank() ? UNKNOWN_LABEL : label;
    }

    public enum Kind {
        ENTITY,
        LOCATIONAL,
        STATIC
    }
}

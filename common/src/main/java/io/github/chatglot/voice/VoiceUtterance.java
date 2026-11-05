package io.github.chatglot.voice;

import java.util.concurrent.atomic.AtomicLong;

public final class VoiceUtterance {
    private static final AtomicLong NEXT_ID = new AtomicLong();

    private final long id;
    private final VoiceSpeaker speaker;
    private final short[] pcm16kMono;
    private final String languageHint;
    private final long createdAtMillis;

    public VoiceUtterance(VoiceSpeaker speaker, short[] pcm16kMono, String languageHint, long createdAtMillis) {
        this(NEXT_ID.incrementAndGet(), speaker, pcm16kMono, languageHint, createdAtMillis);
    }

    private VoiceUtterance(long id, VoiceSpeaker speaker, short[] pcm16kMono, String languageHint, long createdAtMillis) {
        this.id = id;
        this.speaker = speaker;
        this.pcm16kMono = pcm16kMono.clone();
        this.languageHint = languageHint == null ? "" : languageHint;
        this.createdAtMillis = createdAtMillis;
    }

    public long id() {
        return id;
    }

    public VoiceSpeaker speaker() {
        return speaker;
    }

    public short[] pcm16kMono() {
        return pcm16kMono.clone();
    }

    public String languageHint() {
        return languageHint;
    }

    public long createdAtMillis() {
        return createdAtMillis;
    }

    public VoiceUtterance withLanguageHint(String value) {
        return new VoiceUtterance(id, speaker, pcm16kMono, value, createdAtMillis);
    }
}

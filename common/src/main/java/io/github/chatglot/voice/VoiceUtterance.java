package io.github.chatglot.voice;

import java.util.concurrent.atomic.AtomicLong;

public final class VoiceUtterance {
    private static final AtomicLong NEXT_ID = new AtomicLong();

    private final long id;
    private final VoiceSpeaker speaker;
    private final short[] pcm16kMono;
    private final String languageHint;
    private final long createdAtMillis;
    private final long lastFrameNanos;

    public VoiceUtterance(VoiceSpeaker speaker, short[] pcm16kMono, String languageHint, long createdAtMillis) {
        this(NEXT_ID.incrementAndGet(), speaker, pcm16kMono, languageHint, createdAtMillis, System.nanoTime());
    }

    public VoiceUtterance(
        VoiceSpeaker speaker,
        short[] pcm16kMono,
        String languageHint,
        long createdAtMillis,
        long lastFrameNanos
    ) {
        this(NEXT_ID.incrementAndGet(), speaker, pcm16kMono, languageHint, createdAtMillis, lastFrameNanos);
    }

    private VoiceUtterance(
        long id,
        VoiceSpeaker speaker,
        short[] pcm16kMono,
        String languageHint,
        long createdAtMillis,
        long lastFrameNanos
    ) {
        this.id = id;
        this.speaker = speaker;
        this.pcm16kMono = pcm16kMono.clone();
        this.languageHint = languageHint == null ? "" : languageHint;
        this.createdAtMillis = createdAtMillis;
        this.lastFrameNanos = lastFrameNanos;
    }

    /**
     * Globally increasing and assigned when the segmenter finalizes the utterance, so it is also
     * monotonic in speech order for any single speaker. Caption ordering uses it as the key.
     */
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

    /**
     * Monotonic time ({@link System#nanoTime()}) of the last audio frame that belongs to this
     * utterance. Recognition deadlines are measured from the end of the speech, not from when the
     * segmenter happened to finalize the buffer, so a backlog cannot keep stale audio alive.
     */
    public long lastFrameNanos() {
        return lastFrameNanos;
    }

    public VoiceUtterance withLanguageHint(String value) {
        return new VoiceUtterance(id, speaker, pcm16kMono, value, createdAtMillis, lastFrameNanos);
    }
}

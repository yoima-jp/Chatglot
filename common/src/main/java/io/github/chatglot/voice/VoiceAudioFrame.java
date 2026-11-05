package io.github.chatglot.voice;

public final class VoiceAudioFrame {
    private final VoiceSpeaker speaker;
    private final short[] pcm48kMono;
    private final long receivedAtNanos;
    private final long generation;
    private final long channelSequence;

    public VoiceAudioFrame(
        VoiceSpeaker speaker,
        short[] pcm48kMono,
        long receivedAtNanos,
        long generation,
        long channelSequence
    ) {
        this.speaker = speaker;
        this.pcm48kMono = pcm48kMono.clone();
        this.receivedAtNanos = receivedAtNanos;
        this.generation = generation;
        this.channelSequence = channelSequence;
    }

    public VoiceSpeaker speaker() {
        return speaker;
    }

    public short[] copyPcm48kMono() {
        return pcm48kMono.clone();
    }

    public long receivedAtNanos() {
        return receivedAtNanos;
    }

    public long generation() {
        return generation;
    }

    public long channelSequence() {
        return channelSequence;
    }
}

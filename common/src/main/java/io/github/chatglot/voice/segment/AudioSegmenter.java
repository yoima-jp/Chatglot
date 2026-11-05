package io.github.chatglot.voice.segment;

import io.github.chatglot.voice.VoiceAudioFrame;
import io.github.chatglot.voice.VoiceSpeaker;
import io.github.chatglot.voice.VoiceUtterance;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class AudioSegmenter {
    public static final long GAP_TIMEOUT_NANOS = 600_000_000L;
    public static final int MAX_UTTERANCE_MILLIS = 15_000;
    public static final int SAMPLE_RATE_16K = 16_000;
    public static final int VOICED_MINIMUM_MILLIS = 250;
    private static final int INPUT_RATE = 48_000;
    private static final int MAX_INPUT_SAMPLES = INPUT_RATE * MAX_UTTERANCE_MILLIS / 1_000;
    private static final int VAD_FRAME_SAMPLES = SAMPLE_RATE_16K / 50;

    private final SpeechActivityDetector activityDetector;
    private final Map<String, ChannelBuffer> channels = new HashMap<>();

    public AudioSegmenter() {
        this(new RmsSpeechActivityDetector());
    }

    public AudioSegmenter(SpeechActivityDetector activityDetector) {
        this.activityDetector = activityDetector;
    }

    public synchronized List<VoiceUtterance> accept(VoiceAudioFrame frame) {
        VoiceSpeaker speaker = frame.speaker();
        String channelId = speaker.channelId();
        ChannelBuffer buffer = channels.get(channelId);
        List<VoiceUtterance> completed = new ArrayList<>(1);
        short[] samples = frame.copyPcm48kMono();
        if (samples.length == 0) {
            if (buffer != null) {
                channels.remove(channelId);
                addIfSpeech(completed, buffer);
            }
            return completed;
        }
        if (samples.length > MAX_INPUT_SAMPLES) {
            channels.remove(channelId);
            return completed;
        }
        if (buffer != null && frame.receivedAtNanos() - buffer.lastFrameNanos >= GAP_TIMEOUT_NANOS) {
            channels.remove(channelId);
            addIfSpeech(completed, buffer);
            buffer = null;
        }
        if (buffer != null && buffer.samples.size() + samples.length > MAX_INPUT_SAMPLES) {
            channels.remove(channelId);
            addIfSpeech(completed, buffer);
            buffer = null;
        }
        if (buffer == null) {
            buffer = new ChannelBuffer(speaker);
            channels.put(channelId, buffer);
        }
        buffer.append(samples);
        buffer.lastFrameNanos = frame.receivedAtNanos();
        return completed;
    }

    public synchronized List<VoiceUtterance> flushExpired(long nowNanos) {
        List<VoiceUtterance> completed = new ArrayList<>();
        var iterator = channels.entrySet().iterator();
        while (iterator.hasNext()) {
            ChannelBuffer buffer = iterator.next().getValue();
            if (nowNanos - buffer.lastFrameNanos >= GAP_TIMEOUT_NANOS) {
                iterator.remove();
                addIfSpeech(completed, buffer);
            }
        }
        return completed;
    }

    public synchronized void discard(String channelId) {
        channels.remove(channelId);
    }

    public synchronized void reset() {
        channels.clear();
    }

    private void addIfSpeech(List<VoiceUtterance> completed, ChannelBuffer buffer) {
        short[] input = buffer.samples.toShortArray();
        short[] downsampled = PcmResampler.downsample48kTo16k(input);
        int firstVoicedFrame = -1;
        int lastVoicedFrame = -1;
        int voicedSamples = 0;
        for (int offset = 0; offset < downsampled.length; offset += VAD_FRAME_SAMPLES) {
            int frameLength = Math.min(VAD_FRAME_SAMPLES, downsampled.length - offset);
            if (activityDetector.isVoiced(downsampled, offset, frameLength)) {
                if (firstVoicedFrame < 0) {
                    firstVoicedFrame = offset;
                }
                lastVoicedFrame = offset + frameLength;
                voicedSamples += frameLength;
            }
        }
        if (firstVoicedFrame < 0 || voicedSamples < SAMPLE_RATE_16K * VOICED_MINIMUM_MILLIS / 1_000) {
            return;
        }
        int end = Math.min(downsampled.length, lastVoicedFrame);
        short[] trimmed = new short[end - firstVoicedFrame];
        System.arraycopy(downsampled, firstVoicedFrame, trimmed, 0, trimmed.length);
        completed.add(new VoiceUtterance(buffer.speaker, trimmed, "", System.currentTimeMillis()));
    }

    private static final class ChannelBuffer {
        private final VoiceSpeaker speaker;
        private final ShortSamples samples = new ShortSamples();
        private long lastFrameNanos;

        private ChannelBuffer(VoiceSpeaker speaker) {
            this.speaker = speaker;
        }

        private void append(short[] frame) {
            samples.append(frame);
        }
    }

    private static final class ShortSamples {
        private short[] values = new short[4_096];
        private int size;

        private void append(short[] next) {
            if (size + next.length > values.length) {
                int capacity = values.length;
                while (capacity < size + next.length) {
                    capacity = Math.min(MAX_INPUT_SAMPLES, capacity * 2);
                }
                short[] expanded = new short[capacity];
                System.arraycopy(values, 0, expanded, 0, size);
                values = expanded;
            }
            System.arraycopy(next, 0, values, size, next.length);
            size += next.length;
        }

        private int size() {
            return size;
        }

        private short[] toShortArray() {
            short[] copy = new short[size];
            System.arraycopy(values, 0, copy, 0, size);
            return copy;
        }
    }
}

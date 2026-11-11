package io.github.chatglot.voice.segment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.chatglot.voice.VoiceAudioFrame;
import io.github.chatglot.voice.VoiceSpeaker;
import io.github.chatglot.voice.VoiceUtterance;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AudioSegmenterTest {
    private static final long FRAME_NANOS = 20_000_000L;

    @Test
    void finalizesOnEndPacketAndTrimsSilence() {
        AudioSegmenter segmenter = new AudioSegmenter();
        long time = 1_000_000_000L;
        VoiceSpeaker speaker = speaker("channel-a");
        for (int frame = 0; frame < 3; frame++) {
            segmenter.accept(frame(speaker, new short[960], time + frame * FRAME_NANOS, frame));
        }
        int nextFrame = 3;
        for (int frame = 0; frame < 15; frame++) {
            segmenter.accept(frame(speaker, toneFrame(frame), time + nextFrame++ * FRAME_NANOS, nextFrame));
        }
        for (int frame = 0; frame < 3; frame++) {
            segmenter.accept(frame(speaker, new short[960], time + nextFrame++ * FRAME_NANOS, nextFrame));
        }

        List<VoiceUtterance> completed = segmenter.accept(frame(speaker, new short[0], time + nextFrame * FRAME_NANOS, nextFrame));

        assertEquals(1, completed.size());
        VoiceUtterance utterance = completed.getFirst();
        assertEquals(speaker.channelId(), utterance.speaker().channelId());
        assertTrue(utterance.pcm16kMono().length >= 4_500);
        assertTrue(utterance.pcm16kMono().length <= 5_000);
    }

    @Test
    void finalizesAfterPacketGapAndRejectsShortOrSilentFrames() {
        AudioSegmenter segmenter = new AudioSegmenter();
        VoiceSpeaker speaker = speaker("channel-b");
        long start = 2_000_000_000L;
        for (int frame = 0; frame < 15; frame++) {
            segmenter.accept(frame(speaker, toneFrame(frame), start + frame * FRAME_NANOS, frame));
        }

        assertTrue(segmenter.flushExpired(start + 14 * FRAME_NANOS + AudioSegmenter.GAP_TIMEOUT_NANOS - 1).isEmpty());
        assertEquals(1, segmenter.flushExpired(start + 14 * FRAME_NANOS + AudioSegmenter.GAP_TIMEOUT_NANOS).size());

        AudioSegmenter shortSegmenter = new AudioSegmenter();
        for (int frame = 0; frame < 10; frame++) {
            shortSegmenter.accept(frame(speaker, toneFrame(frame), start + frame * FRAME_NANOS, frame));
        }
        assertTrue(shortSegmenter.accept(frame(speaker, new short[0], start + 11 * FRAME_NANOS, 11)).isEmpty());

        AudioSegmenter silenceSegmenter = new AudioSegmenter();
        for (int frame = 0; frame < 20; frame++) {
            silenceSegmenter.accept(frame(speaker, new short[960], start + frame * FRAME_NANOS, frame));
        }
        assertFalse(silenceSegmenter.flushExpired(start + 20 * FRAME_NANOS + AudioSegmenter.GAP_TIMEOUT_NANOS).iterator().hasNext());
    }

    @Test
    void startsANewUtteranceAtTheMaximumLength() {
        AudioSegmenter segmenter = new AudioSegmenter();
        VoiceSpeaker speaker = speaker("channel-c");
        long start = 3_000_000_000L;
        List<VoiceUtterance> completed = List.of();
        for (int frame = 0; frame < 751; frame++) {
            completed = segmenter.accept(frame(speaker, toneFrame(frame), start + frame * FRAME_NANOS, frame));
        }
        assertEquals(1, completed.size());
        assertTrue(completed.getFirst().pcm16kMono().length >= 79_000);

        List<VoiceUtterance> finalSegment = List.of();
        for (int frame = 751; frame < 800; frame++) {
            finalSegment = segmenter.accept(frame(speaker, toneFrame(frame), start + frame * FRAME_NANOS, frame));
        }
        assertEquals(1, segmenter.accept(frame(speaker, new short[0], start + 800 * FRAME_NANOS, 800)).size());
        assertTrue(finalSegment.isEmpty());
    }

    @Test
    void recordsTheLastFrameTimeForTheRecognitionDeadline() {
        AudioSegmenter segmenter = new AudioSegmenter();
        VoiceSpeaker speaker = speaker("channel-d");
        long start = 4_000_000_000L;
        for (int frame = 0; frame < 15; frame++) {
            segmenter.accept(frame(speaker, toneFrame(frame), start + frame * FRAME_NANOS, frame));
        }

        long lastFrameNanos = start + 14 * FRAME_NANOS;
        List<VoiceUtterance> completed = segmenter.accept(
            frame(speaker, new short[0], lastFrameNanos + FRAME_NANOS, 15)
        );

        assertEquals(1, completed.size());
        assertEquals(lastFrameNanos, completed.getFirst().lastFrameNanos());
    }

    private static VoiceAudioFrame frame(VoiceSpeaker speaker, short[] pcm, long time, long sequence) {
        return new VoiceAudioFrame(speaker, pcm, time, 1, sequence);
    }

    private static VoiceSpeaker speaker(String channel) {
        return new VoiceSpeaker(channel, UUID.randomUUID(), VoiceSpeaker.Kind.ENTITY, "Alex");
    }

    private static short[] toneFrame(int frameIndex) {
        short[] pcm = new short[960];
        int absoluteStart = frameIndex * pcm.length;
        for (int index = 0; index < pcm.length; index++) {
            double time = (absoluteStart + index) / 48_000.0;
            double envelope = 0.35 + 0.65 * Math.abs(Math.sin(2.0 * Math.PI * 3.5 * time));
            pcm[index] = (short) Math.round(5_000 * envelope * Math.sin(2.0 * Math.PI * 440 * time));
        }
        return pcm;
    }
}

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
    void cutsAtTheQuietestFrameWhenTheHardCapIsReached() {
        AudioSegmenter segmenter = new AudioSegmenter();
        VoiceSpeaker speaker = speaker("channel-c");
        long start = 3_000_000_000L;
        List<VoiceUtterance> completed = List.of();
        for (int frame = 0; frame < 500; frame++) {
            completed = segmenter.accept(frame(speaker, toneFrame(frame), start + frame * FRAME_NANOS, frame));
        }
        assertTrue(completed.isEmpty());

        completed = segmenter.accept(frame(speaker, toneFrame(500), start + 500 * FRAME_NANOS, 500));

        assertEquals(1, completed.size());
        VoiceUtterance capped = completed.getFirst();
        // The cut lands on the quietest 20 ms frame of the last second, not on the cap itself.
        long cutNanos = capped.lastFrameNanos();
        assertTrue(cutNanos >= start + 449 * FRAME_NANOS);
        assertTrue(cutNanos <= start + 498 * FRAME_NANOS);
        assertTrue(capped.pcm16kMono().length >= 143_000);
        assertTrue(capped.pcm16kMono().length <= 160_000);

        List<VoiceUtterance> tail = List.of();
        for (int frame = 501; frame < 520; frame++) {
            tail = segmenter.accept(frame(speaker, toneFrame(frame), start + frame * FRAME_NANOS, frame));
        }
        assertTrue(tail.isEmpty());
        List<VoiceUtterance> flushed = segmenter.accept(frame(speaker, new short[0], start + 520 * FRAME_NANOS, 520));
        assertEquals(1, flushed.size());
        assertEquals(speaker.channelId(), flushed.getFirst().speaker().channelId());
    }

    @Test
    void splitsAtTheFirstPauseAfterFiveSeconds() {
        AudioSegmenter segmenter = new AudioSegmenter();
        VoiceSpeaker speaker = speaker("channel-e");
        long start = 5_000_000_000L;
        List<VoiceUtterance> completed = List.of();
        // 5.2 s of speech followed by a low-energy run: the run reaches 250 ms while the buffer
        // already holds more than 5 s, so the cut lands in the middle of that run.
        for (int frame = 0; frame < 273; frame++) {
            short[] pcm = frame < 260 ? toneFrame(frame) : quietFrame();
            completed = segmenter.accept(frame(speaker, pcm, start + frame * FRAME_NANOS, frame));
        }

        assertEquals(1, completed.size());
        VoiceUtterance first = completed.getFirst();
        assertEquals(speaker.channelId(), first.speaker().channelId());
        // Frame 266 starts the cut, so frame 265 is the last packet that contributed to it.
        assertEquals(start + 265 * FRAME_NANOS, first.lastFrameNanos());
        assertTrue(first.pcm16kMono().length >= 82_000);
        assertTrue(first.pcm16kMono().length <= 85_500);

        List<VoiceUtterance> tail = List.of();
        for (int frame = 273; frame < 300; frame++) {
            tail = segmenter.accept(frame(speaker, toneFrame(frame), start + frame * FRAME_NANOS, frame));
        }
        assertTrue(tail.isEmpty());
        List<VoiceUtterance> flushed = segmenter.accept(frame(speaker, new short[0], start + 300 * FRAME_NANOS, 300));
        assertEquals(1, flushed.size());
        VoiceUtterance second = flushed.getFirst();
        assertEquals(speaker.channelId(), second.speaker().channelId());
        assertTrue(second.pcm16kMono().length >= 8_000);
        assertTrue(second.pcm16kMono().length <= 10_000);
    }

    @Test
    void keepsPausesInsideUtterancesShorterThanFiveSeconds() {
        AudioSegmenter segmenter = new AudioSegmenter();
        VoiceSpeaker speaker = speaker("channel-f");
        long start = 6_000_000_000L;
        List<VoiceUtterance> completed = List.of();
        for (int frame = 0; frame < 200; frame++) {
            completed = segmenter.accept(frame(speaker, toneFrame(frame), start + frame * FRAME_NANOS, frame));
        }
        // A 640 ms low-energy run that ends before the buffer holds 5 s must not split anything.
        for (int frame = 200; frame < 232; frame++) {
            completed = segmenter.accept(frame(speaker, quietFrame(), start + frame * FRAME_NANOS, frame));
        }
        for (int frame = 232; frame < 260; frame++) {
            completed = segmenter.accept(frame(speaker, toneFrame(frame), start + frame * FRAME_NANOS, frame));
        }
        assertTrue(completed.isEmpty());

        List<VoiceUtterance> flushed = segmenter.accept(frame(speaker, new short[0], start + 260 * FRAME_NANOS, 260));
        assertEquals(1, flushed.size());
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

    /** Background level of an open microphone: audible, but far below any speech level. */
    private static short[] quietFrame() {
        short[] pcm = new short[960];
        for (int index = 0; index < pcm.length; index++) {
            pcm[index] = (short) Math.round(20 * Math.sin(2.0 * Math.PI * 220 * index / 48_000.0));
        }
        return pcm;
    }
}

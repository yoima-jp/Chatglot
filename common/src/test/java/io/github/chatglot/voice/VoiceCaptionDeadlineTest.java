package io.github.chatglot.voice;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class VoiceCaptionDeadlineTest {
    private static final long STALE_NANOS = TimeUnit.SECONDS.toNanos(8);

    @Test
    void staleDeadlineIsMeasuredFromTheLastReceivedFrame() {
        long lastFrameNanos = 1_000_000_000L;
        VoiceUtterance utterance = new VoiceUtterance(
            new VoiceSpeaker("channel-a", UUID.randomUUID(), VoiceSpeaker.Kind.ENTITY, "Alex"),
            new short[0], "", 0L, lastFrameNanos
        );

        assertFalse(VoiceCaptionService.isStaleUtterance(utterance, lastFrameNanos + STALE_NANOS));
        assertTrue(VoiceCaptionService.isStaleUtterance(utterance, lastFrameNanos + STALE_NANOS + 1));
    }

    @Test
    void translationIsSkippedOnceTheCaptionDisplayTimeIsOver() {
        long createdAtMillis = 1_000L;
        long durationMillis = 6_000L;

        assertFalse(VoiceCaptionService.isCaptionExpired(createdAtMillis, durationMillis, createdAtMillis + 5_999L));
        assertTrue(VoiceCaptionService.isCaptionExpired(createdAtMillis, durationMillis, createdAtMillis + 6_000L));
    }
}

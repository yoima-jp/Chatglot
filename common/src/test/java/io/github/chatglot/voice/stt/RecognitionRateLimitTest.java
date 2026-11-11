package io.github.chatglot.voice.stt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.github.chatglot.translation.TranslationException;
import io.github.chatglot.translation.TranslationException.Kind;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class RecognitionRateLimitTest {
    @Test
    void honoursRetryAfterSeconds() {
        assertEquals(
            Duration.ofSeconds(4),
            RecognitionRateLimit.pauseFor(failure(429, Duration.ofSeconds(4)))
        );
    }

    @Test
    void defaultsToTwoSecondsWithoutRetryAfter() {
        assertEquals(RecognitionRateLimit.DEFAULT_PAUSE, RecognitionRateLimit.pauseFor(failure(429, null)));
        assertEquals(RecognitionRateLimit.DEFAULT_PAUSE, RecognitionRateLimit.pauseFor(failure(503, null)));
    }

    @Test
    void capsALongRetryAfterAtTenSeconds() {
        assertEquals(RecognitionRateLimit.MAX_PAUSE, RecognitionRateLimit.pauseFor(failure(429, Duration.ofSeconds(60))));
    }

    @Test
    void ignoresFailuresThatAreNotRateLimits() {
        assertNull(RecognitionRateLimit.pauseFor(failure(400, Duration.ofSeconds(4))));
        assertNull(RecognitionRateLimit.pauseFor(TranslationException.classified(Kind.NETWORK, "m", "openai")));
        assertNull(RecognitionRateLimit.pauseFor(null));
    }

    @Test
    void blocksSubmissionsForThatProviderUntilThePauseEnds() {
        AtomicLong clock = new AtomicLong();
        RecognitionRateLimit limit = new RecognitionRateLimit(clock::get);

        limit.pause("openai_compatible", Duration.ofSeconds(3));

        assertEquals(3_000L, limit.remainingMillis("openai_compatible"));
        // Another provider is unaffected.
        assertEquals(0L, limit.remainingMillis("gemini"));

        clock.addAndGet(TimeUnit.SECONDS.toNanos(3));
        assertEquals(0L, limit.remainingMillis("openai_compatible"));
    }

    @Test
    void keepsTheLongerPauseWhenTwoResponsesOverlap() {
        AtomicLong clock = new AtomicLong();
        RecognitionRateLimit limit = new RecognitionRateLimit(clock::get);

        limit.pause("gemini", Duration.ofSeconds(5));
        limit.pause("gemini", Duration.ofSeconds(1));

        assertEquals(5_000L, limit.remainingMillis("gemini"));
    }

    private static TranslationException failure(int status, Duration retryAfter) {
        return TranslationException.classified(Kind.RATE_LIMITED, "rate limited", "openai", status, retryAfter, null, null);
    }
}

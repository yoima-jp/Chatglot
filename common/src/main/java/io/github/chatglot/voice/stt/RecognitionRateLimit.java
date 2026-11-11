package io.github.chatglot.voice.stt;

import io.github.chatglot.translation.TranslationException;
import java.time.Duration;
import java.util.OptionalInt;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Provider-wide pause after a transcription endpoint answered 429 or 503.
 *
 * <p>Ten speakers produce requests far faster than a rate-limited endpoint accepts them, so every
 * rejected request would otherwise be retried immediately and turn one rate limit into a storm.
 * The pause is keyed by provider id and shared by every recognition worker: no new request is sent
 * to that provider until the endpoint's own Retry-After has passed.
 */
public final class RecognitionRateLimit {
    /** Used when the endpoint sends no Retry-After; long enough to leave a burst, short enough to recover. */
    static final Duration DEFAULT_PAUSE = Duration.ofSeconds(2);
    /** A provider that asks for minutes would silently kill every caption, so the pause is bounded. */
    static final Duration MAX_PAUSE = Duration.ofSeconds(10);

    private final ConcurrentHashMap<String, Long> pausedUntilNanos = new ConcurrentHashMap<>();
    private final LongSupplier nanoClock;

    public RecognitionRateLimit() {
        this(System::nanoTime);
    }

    RecognitionRateLimit(LongSupplier nanoClock) {
        this.nanoClock = nanoClock;
    }

    /** Pauses submissions for one provider until the requested time has passed. */
    public void pause(String providerId, Duration requested) {
        if (providerId == null || providerId.isBlank()) {
            return;
        }
        Duration pause = cap(requested);
        if (pause.isZero()) {
            // The endpoint is ready again, so there is nothing to wait for. An earlier pause from a
            // different response keeps its own deadline instead of being shortened here.
            return;
        }
        long until = nanoClock.getAsLong() + pause.toNanos();
        pausedUntilNanos.merge(providerId, until, Math::max);
    }

    /** Milliseconds left in the provider's pause, or 0 when submissions may proceed. */
    public long remainingMillis(String providerId) {
        if (providerId == null || providerId.isBlank()) {
            return 0L;
        }
        Long until = pausedUntilNanos.get(providerId);
        if (until == null) {
            return 0L;
        }
        long remainingNanos = until - nanoClock.getAsLong();
        if (remainingNanos <= 0) {
            pausedUntilNanos.remove(providerId, until);
            return 0L;
        }
        return Math.max(1L, (remainingNanos + 999_999L) / 1_000_000L);
    }

    /**
     * The pause a failed transcription asks for, or null when the failure was not a rate limit.
     * Retry-After is already parsed from both its seconds and HTTP-date forms by the provider layer.
     */
    public static Duration pauseFor(TranslationException failure) {
        if (failure == null) {
            return null;
        }
        OptionalInt status = failure.httpStatus();
        if (status.isEmpty() || status.getAsInt() != 429 && status.getAsInt() != 503) {
            return null;
        }
        // Only an absent or unparsable header falls back to the default: an explicit zero, or an
        // HTTP date that has already passed, means the endpoint is ready again and needs no pause.
        return cap(failure.retryAfter().orElse(DEFAULT_PAUSE));
    }

    private static Duration cap(Duration requested) {
        if (requested == null || requested.isNegative()) {
            return Duration.ZERO;
        }
        return requested.compareTo(MAX_PAUSE) > 0 ? MAX_PAUSE : requested;
    }
}

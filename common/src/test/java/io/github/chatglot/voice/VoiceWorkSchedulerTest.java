package io.github.chatglot.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class VoiceWorkSchedulerTest {
    private static final long TIMEOUT_SECONDS = 5L;

    /**
     * The translation stage used to mark a caption ERROR as soon as its limit was reached. It now
     * queues the work instead, so a burst of speakers is delayed rather than rejected.
     */
    @Test
    void queuesWorkWhenEverySlotIsBusyInsteadOfRejectingIt() throws Exception {
        int parallelism = 2;
        CountDownLatch started = new CountDownLatch(parallelism);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(4);
        VoiceWorkScheduler<String> scheduler = new VoiceWorkScheduler<>(
            "test-queue", parallelism, parallelism, 8, null, item -> { },
            item -> {
                started.countDown();
                awaitQuietly(release);
                finished.countDown();
            }
        );
        try {
            for (String speaker : List.of("alex", "steve", "kate", "sam")) {
                FairSpeakerQueue.Offer<String> offer = scheduler.submit(speaker, speaker);
                assertTrue(offer.accepted());
                assertNull(offer.dropped());
            }

            assertTrue(started.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertEquals(parallelism, scheduler.inFlightCount());
            assertEquals(2, scheduler.waitingCount());

            release.countDown();
            assertTrue(finished.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        } finally {
            scheduler.close();
        }
    }

    @Test
    void invalidateReleasesSlotsSoCurrentGenerationWorkCanRun() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        CountDownLatch neverReleased = new CountDownLatch(1);
        VoiceWorkScheduler<String> scheduler = new VoiceWorkScheduler<>(
            "test-invalidate", 1, 1, 4, null, item -> { },
            item -> {
                if ("first".equals(item)) {
                    firstStarted.countDown();
                    awaitQuietly(neverReleased);
                } else {
                    secondStarted.countDown();
                }
            }
        );
        try {
            scheduler.submit("alex", "first");
            assertTrue(firstStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

            scheduler.invalidate();
            scheduler.submit("alex", "second");

            assertTrue(secondStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        } finally {
            scheduler.close();
        }
    }

    @Test
    void reportsExpiredItemsToTheStageInsteadOfRunningThem() throws Exception {
        CountDownLatch expiredSeen = new CountDownLatch(1);
        AtomicInteger ran = new AtomicInteger();
        VoiceWorkScheduler<String> scheduler = new VoiceWorkScheduler<>(
            "test-expired", 1, 1, 4, item -> true,
            item -> expiredSeen.countDown(),
            item -> ran.incrementAndGet()
        );
        try {
            scheduler.submit("alex", "stale");
            assertTrue(expiredSeen.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertEquals(0, ran.get());
        } finally {
            scheduler.close();
        }
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}

package io.github.chatglot.voice.local;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Pool sizing, growth, and shrink rules. The slots are fakes: no model, no native library, and no
 * decode, so these tests cover the pool's own decisions only.
 */
class LocalSpeechEnginePoolTest {
    private static final long TIMEOUT_SECONDS = 5L;
    private static final long MIB = 1024L * 1024L;

    @Test
    void autoSizingUsesOneSlotPerThreeProcessors() {
        assertEquals(1, LocalSpeechEnginePool.resolveMaxSlots(0, 2, "whisper-base"));
        assertEquals(2, LocalSpeechEnginePool.resolveMaxSlots(0, 6, "whisper-base"));
        assertEquals(4, LocalSpeechEnginePool.resolveMaxSlots(0, 16, "whisper-base"));
        assertEquals(4, LocalSpeechEnginePool.resolveMaxSlots(0, 64, "whisper-base"));
    }

    @Test
    void autoSizingStopsAtTwoForTheModelsThatNeedAboutOneGibPerEngine() {
        assertEquals(2, LocalSpeechEnginePool.resolveMaxSlots(0, 16, "whisper-small"));
        assertEquals(2, LocalSpeechEnginePool.resolveMaxSlots(0, 16, "parakeet-tdt-0.6b-v3"));
        assertEquals(4, LocalSpeechEnginePool.resolveMaxSlots(0, 16, "sense-voice-small"));
    }

    @Test
    void explicitValueWinsOverTheAutoRuleAndIsClamped() {
        assertEquals(1, LocalSpeechEnginePool.resolveMaxSlots(1, 16, "whisper-small"));
        assertEquals(3, LocalSpeechEnginePool.resolveMaxSlots(3, 2, "whisper-base"));
        assertEquals(4, LocalSpeechEnginePool.resolveMaxSlots(9, 2, "whisper-base"));
    }

    @Test
    void growthNeedsTwiceTheModelSizePlusTheHeadroom() {
        long model = 160 * MIB;
        long required = 2 * model + LocalSpeechEnginePool.MEMORY_HEADROOM_BYTES;

        assertTrue(LocalSpeechEnginePool.hasMemoryForAnotherSlot(required, model));
        assertFalse(LocalSpeechEnginePool.hasMemoryForAnotherSlot(required - 1, model));
        // An unknown reading must not block the pool on platforms without the extended bean.
        assertTrue(LocalSpeechEnginePool.hasMemoryForAnotherSlot(-1, model));
    }

    @Test
    void loadsASecondSlotOnlyWhenTheFirstOneIsBusy() throws Exception {
        FakeSlots slots = new FakeSlots();
        try (LocalSpeechEnginePool pool = slots.pool(2)) {
            assertEquals(1, pool.loadedSlots());
            assertEquals(1, slots.created.get());
        }
    }

    @Test
    void growsWhenAnUtteranceWaitsForABusySlot() throws Exception {
        FakeSlots slots = new FakeSlots();
        CountDownLatch firstDecodeStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstDecode = new CountDownLatch(1);
        slots.blockFirstDecode(firstDecodeStarted, releaseFirstDecode);
        try (LocalSpeechEnginePool pool = slots.pool(2)) {
            Thread first = new Thread(() -> pool.transcribe(new short[0], null), "pool-test-first");
            first.setDaemon(true);
            first.start();
            assertTrue(firstDecodeStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

            Thread second = new Thread(() -> pool.transcribe(new short[0], null), "pool-test-second");
            second.setDaemon(true);
            second.start();
            second.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));

            assertFalse(second.isAlive(), "the waiting utterance should run on a newly loaded slot");
            assertEquals(2, pool.loadedSlots());
            assertEquals(2, slots.created.get());

            releaseFirstDecode.countDown();
            first.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
        }
    }

    @Test
    void growsFromTheReportedBacklogEvenThoughThePoolIsNeverCalledTwice() throws Exception {
        FakeSlots slots = new FakeSlots();
        CountDownLatch firstDecodeStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstDecode = new CountDownLatch(1);
        slots.blockFirstDecode(firstDecodeStarted, releaseFirstDecode);
        try (LocalSpeechEnginePool pool = slots.pool(2)) {
            Thread first = new Thread(() -> pool.transcribe(new short[0], null), "pool-test-backlog-first");
            first.setDaemon(true);
            first.start();
            assertTrue(firstDecodeStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

            // The recognition stage keeps one decode per loaded slot, so a queued utterance never
            // reaches the pool as a second caller; the backlog itself has to trigger the growth.
            pool.growForWaitingWork(1);
            assertTrue(awaitSlots(pool, 2), "a queued utterance behind a busy slot should grow the pool");

            releaseFirstDecode.countDown();
            first.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
        }
    }

    @Test
    void doesNotGrowWhenAnIdleSlotCanTakeTheWaitingWork() throws Exception {
        FakeSlots slots = new FakeSlots();
        try (LocalSpeechEnginePool pool = slots.pool(2)) {
            pool.growForWaitingWork(1);

            Thread.sleep(300);
            assertEquals(1, pool.loadedSlots());
            assertEquals(1, slots.created.get());
        }
    }

    @Test
    void closesSlotsThatStayedIdleAndKeepsTheOldestOne() throws Exception {
        FakeSlots slots = new FakeSlots();
        CountDownLatch firstDecodeStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstDecode = new CountDownLatch(1);
        slots.blockFirstDecode(firstDecodeStarted, releaseFirstDecode);
        try (LocalSpeechEnginePool pool = slots.pool(2)) {
            Thread first = new Thread(() -> pool.transcribe(new short[0], null), "pool-test-idle-first");
            first.setDaemon(true);
            first.start();
            assertTrue(firstDecodeStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            Thread second = new Thread(() -> pool.transcribe(new short[0], null), "pool-test-idle-second");
            second.setDaemon(true);
            second.start();
            second.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
            releaseFirstDecode.countDown();
            first.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
            assertEquals(2, pool.loadedSlots());

            // Nothing has been idle for a minute yet.
            pool.closeIdleSlots(System.nanoTime());
            assertEquals(2, pool.loadedSlots());

            pool.closeIdleSlots(System.nanoTime() + LocalSpeechEnginePool.IDLE_CLOSE_AFTER.toNanos());
            assertEquals(1, pool.loadedSlots());
            assertEquals(1, slots.closed.get());
        }
    }

    @Test
    void shrinksImmediatelyWhenTheMaximumIsLowered() throws Exception {
        FakeSlots slots = new FakeSlots();
        CountDownLatch firstDecodeStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstDecode = new CountDownLatch(1);
        slots.blockFirstDecode(firstDecodeStarted, releaseFirstDecode);
        try (LocalSpeechEnginePool pool = slots.pool(3)) {
            Thread first = new Thread(() -> pool.transcribe(new short[0], null), "pool-test-shrink-first");
            first.setDaemon(true);
            first.start();
            assertTrue(firstDecodeStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            Thread second = new Thread(() -> pool.transcribe(new short[0], null), "pool-test-shrink-second");
            second.setDaemon(true);
            second.start();
            second.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
            releaseFirstDecode.countDown();
            first.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
            assertEquals(2, pool.loadedSlots());

            pool.setMaxSlots(1);
            pool.closeIdleSlots(System.nanoTime());

            assertEquals(1, pool.loadedSlots());
            assertEquals(1, pool.maxSlots());
        }
    }

    @Test
    void closeClosesEverySlotIncludingOneThatIsStillLoading() {
        FakeSlots slots = new FakeSlots();
        slots.keepSlotsStarting();
        LocalSpeechEnginePool pool = slots.pool(4);
        assertEquals(1, pool.loadedSlots());
        assertEquals(LocalSpeechEngine.State.STARTING, pool.state());

        pool.close();

        assertEquals(1, slots.closed.get());
        assertEquals(LocalSpeechEngine.State.CLOSED, pool.state());
    }

    private static boolean awaitSlots(LocalSpeechEnginePool pool, int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (pool.loadedSlots() >= expected) {
                return true;
            }
            Thread.sleep(20);
        }
        return pool.loadedSlots() >= expected;
    }

    private static final class FakeSlots {
        private final AtomicInteger created = new AtomicInteger();
        private final AtomicInteger closed = new AtomicInteger();
        private final List<FakeSlot> all = new CopyOnWriteArrayList<>();
        private final AtomicBoolean starting = new AtomicBoolean();
        private CountDownLatch firstDecodeStarted;
        private CountDownLatch releaseFirstDecode;

        private void blockFirstDecode(CountDownLatch started, CountDownLatch release) {
            this.firstDecodeStarted = started;
            this.releaseFirstDecode = release;
        }

        private void keepSlotsStarting() {
            starting.set(true);
        }

        private LocalSpeechEnginePool pool(int configuredMaxSlots) {
            return new LocalSpeechEnginePool(
                "whisper-base",
                160 * MIB,
                configuredMaxSlots,
                16,
                () -> 8 * 1024 * MIB,
                this::create,
                count -> { }
            );
        }

        private FakeSlot create() {
            int index = created.incrementAndGet();
            FakeSlot slot = new FakeSlot(
                starting.get() ? LocalSpeechEngine.State.STARTING : LocalSpeechEngine.State.AVAILABLE,
                index == 1 ? firstDecodeStarted : null,
                index == 1 ? releaseFirstDecode : null,
                closed::incrementAndGet
            );
            all.add(slot);
            return slot;
        }
    }

    private static final class FakeSlot implements LocalSpeechEnginePool.Slot {
        private final AtomicBoolean busy = new AtomicBoolean();
        private final CountDownLatch decodeStarted;
        private final CountDownLatch releaseDecode;
        private final Runnable onClose;
        private volatile LocalSpeechEngine.State state;

        private FakeSlot(
            LocalSpeechEngine.State state,
            CountDownLatch decodeStarted,
            CountDownLatch releaseDecode,
            Runnable onClose
        ) {
            this.state = state;
            this.decodeStarted = decodeStarted;
            this.releaseDecode = releaseDecode;
            this.onClose = onClose;
        }

        @Override
        public LocalTranscript transcribe(short[] samples, String languageHint) {
            busy.set(true);
            try {
                if (decodeStarted != null) {
                    decodeStarted.countDown();
                    awaitQuietly(releaseDecode);
                }
                return new LocalTranscript("ok", "en");
            } finally {
                busy.set(false);
            }
        }

        @Override
        public LocalSpeechEngine.State state() {
            return state;
        }

        @Override
        public boolean busy() {
            return busy.get();
        }

        @Override
        public String unavailableReason() {
            return null;
        }

        @Override
        public void close() {
            state = LocalSpeechEngine.State.CLOSED;
            onClose.run();
        }

        private static void awaitQuietly(CountDownLatch latch) {
            try {
                latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}

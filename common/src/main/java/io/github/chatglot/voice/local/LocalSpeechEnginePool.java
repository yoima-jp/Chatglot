package io.github.chatglot.voice.local;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Elastic pool of independent sherpa-onnx recognizer slots.
 *
 * <p>Measurements in {@code docs/voice-concurrency-bench.md} show that a second recognizer instance
 * scales far better than extra onnxruntime threads inside one instance, and that the tail latency
 * of ten simultaneous speakers only becomes usable once several instances decode in parallel. Each
 * slot therefore owns its own {@link LocalSpeechEngine}, its own recognizer, and its own thread;
 * one recognizer is never shared between threads because the language hint is applied with
 * {@code setConfig} before every decode.
 *
 * <p>The pool starts with one slot and loads another only when an utterance is waiting and every
 * loaded slot is busy. Loading happens on the pool's maintenance thread, never on the game thread
 * and never on a decoding slot. Slots that stayed idle for {@link #IDLE_CLOSE_AFTER} are closed
 * again, keeping at least one, so a quiet server returns to the single-engine baseline.
 */
public final class LocalSpeechEnginePool implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("Chatglot/LocalSpeech");

    /** Hard ceiling: every slot is a full recognizer instance with its own native memory. */
    static final int MAX_SLOTS = 4;
    /**
     * Auto sizing: one slot per three logical processors. The game, its render thread, and the JVM
     * need the remaining cores, and the benchmark shows a slot at two threads already saturates
     * about two cores.
     */
    static final int PROCESSORS_PER_SLOT = 3;
    /**
     * Models that need about 1.2 GiB resident per engine ({@code docs/voice-bench-results.md}), so
     * auto sizing stops at two instead of filling the machine.
     */
    private static final Set<String> LARGE_MODELS = Set.of("whisper-small", "parakeet-tdt-0.6b-v3");
    /** An unused slot is not worth its native memory after this long. */
    static final Duration IDLE_CLOSE_AFTER = Duration.ofSeconds(60);
    /**
     * Free physical memory that must remain after loading one more slot, on top of twice the
     * model's on-disk size: the model is mapped once per engine and the decode needs working room.
     */
    static final long MEMORY_HEADROOM_BYTES = 512L * 1024 * 1024;
    private static final long MAINTENANCE_PERIOD_MILLIS = 2_000L;
    /** Waiters re-check a loading or finishing slot this often; there is no per-slot callback. */
    private static final long ACQUIRE_POLL_MILLIS = 200L;
    /**
     * Marks a call that has no deadline. It is not a {@link System#nanoTime()} value, so the
     * deadline arithmetic must test for it instead of comparing against it.
     */
    private static final long NO_DEADLINE = Long.MIN_VALUE;

    /** One recognizer slot; the production implementation wraps a {@link LocalSpeechEngine}. */
    interface Slot extends AutoCloseable {
        LocalTranscript transcribe(short[] samples, String languageHint);

        LocalSpeechEngine.State state();

        /** True while a native decode is queued or running, even if its caller gave up. */
        boolean busy();

        String unavailableReason();

        @Override
        void close();
    }

    private final String modelId;
    private final long modelBytes;
    private final int processors;
    private final LongSupplier freeMemoryBytes;
    private final Supplier<Slot> slotFactory;
    private final IntConsumer slotCountListener;
    private final List<Entry> slots = new ArrayList<>();
    private final Object lock = new Object();
    private final ScheduledExecutorService maintenance;
    private volatile int maxSlots;
    private volatile boolean closed;
    // Last backlog the recognition stage reported. Only a fallback for the readiness watcher when no
    // live supplier is set: a worker can store a count it read just before invalidation emptied the
    // queue, and replaying that would load a full extra engine with nothing to decode.
    private volatile int lastWaitingUtterances;
    private volatile IntSupplier backlogSupplier;
    private boolean growthRequested;
    private boolean readinessWatchScheduled;
    private boolean lowMemoryLogged;
    private int notifiedSlotCount = -1;

    public LocalSpeechEnginePool(
        Path modelDirectory,
        LocalSpeechModelCatalog.Model model,
        int configuredMaxSlots,
        LongConsumer droppedTranscriptionListener,
        IntConsumer slotCountListener
    ) {
        this(
            Objects.requireNonNull(model, "model").id(),
            onDiskBytes(model),
            configuredMaxSlots,
            Runtime.getRuntime().availableProcessors(),
            LocalSpeechEnginePool::freePhysicalMemoryBytes,
            () -> new EngineSlot(LocalSpeechEngine.start(
                modelDirectory, model, droppedTranscriptionListener
            )),
            slotCountListener
        );
    }

    LocalSpeechEnginePool(
        String modelId,
        long modelBytes,
        int configuredMaxSlots,
        int processors,
        LongSupplier freeMemoryBytes,
        Supplier<Slot> slotFactory,
        IntConsumer slotCountListener
    ) {
        this.modelId = Objects.requireNonNull(modelId, "modelId");
        this.modelBytes = Math.max(0L, modelBytes);
        this.processors = Math.max(1, processors);
        this.freeMemoryBytes = Objects.requireNonNull(freeMemoryBytes, "freeMemoryBytes");
        this.slotFactory = Objects.requireNonNull(slotFactory, "slotFactory");
        this.slotCountListener = slotCountListener == null ? count -> { } : slotCountListener;
        this.maxSlots = resolveMaxSlots(configuredMaxSlots, this.processors, modelId);
        this.maintenance = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "Chatglot-local-speech-pool");
            thread.setDaemon(true);
            thread.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 2));
            return thread;
        });
        // Start with one slot. Additional slots are a reaction to waiting work, not a default.
        Slot first = slotFactory.get();
        synchronized (lock) {
            slots.add(new Entry(first, System.nanoTime()));
        }
        maintenance.scheduleWithFixedDelay(
            () -> closeIdleSlots(System.nanoTime()),
            MAINTENANCE_PERIOD_MILLIS,
            MAINTENANCE_PERIOD_MILLIS,
            TimeUnit.MILLISECONDS
        );
    }

    /** Decodes on whichever slot frees first, growing the pool when every slot is busy. */
    public LocalTranscript transcribe(short[] samples, String languageHint) {
        return transcribe(samples, languageHint, NO_DEADLINE);
    }

    /**
     * Decodes on whichever slot frees first, unless {@code deadlineNanos} passes first.
     *
     * <p>The deadline is checked here and not only in the caller because the wait for a loading
     * model, or for a slot whose decode outlived an invalidation, can last longer than the audio is
     * worth: the pool must neither start a decode the listener has already moved past nor keep the
     * caller parked on it.
     *
     * @param deadlineNanos monotonic ({@link System#nanoTime()}) deadline of the utterance
     * @return the transcript, an empty transcript when the pool could not serve the utterance at
     *     all, or {@code null} when the deadline passed before the decode started
     */
    public LocalTranscript transcribe(short[] samples, String languageHint, long deadlineNanos) {
        Objects.requireNonNull(samples, "samples");
        Acquired acquired = acquire(deadlineNanos);
        if (acquired.entry() == null) {
            return acquired.expired() ? null : new LocalTranscript("", null);
        }
        Entry entry = acquired.entry();
        try {
            // A slot can free up exactly at the deadline; the decode is not worth starting then.
            if (hasExpired(deadlineNanos)) {
                return null;
            }
            return entry.slot.transcribe(samples, languageHint);
        } finally {
            release(entry);
        }
    }

    /** Slots that are loaded or loading; the recognition stage runs this many decodes at once. */
    public int loadedSlots() {
        synchronized (lock) {
            return slots.size();
        }
    }

    public int maxSlots() {
        return maxSlots;
    }

    /** Applies a new {@code voiceLocalMaxEngines} value; growth waits for the next waiting utterance. */
    public void setMaxSlots(int configuredMaxSlots) {
        int resolved = resolveMaxSlots(configuredMaxSlots, processors, modelId);
        synchronized (lock) {
            if (resolved == maxSlots) {
                return;
            }
            maxSlots = resolved;
            lock.notifyAll();
        }
        // A lowered maximum closes idle slots now instead of waiting for the next maintenance pass;
        // the close itself runs off the caller's thread because releasing a model can block.
        try {
            maintenance.execute(() -> closeIdleSlots(System.nanoTime()));
        } catch (RejectedExecutionException stopped) {
            // Shutdown closes every slot anyway.
        }
    }

    /**
     * Grows the pool when the recognition stage reports queued utterances that the loaded slots
     * cannot start.
     *
     * <p>The stage runs one decode per loaded slot, so a small pool never sees two callers at once
     * and {@link #acquire()} alone would never notice the backlog. The backlog is therefore the
     * growth signal: more waiting utterances than idle slots means the current capacity cannot
     * drain the queue in one round.
     */
    public void growForWaitingWork(int waitingUtterances) {
        synchronized (lock) {
            lastWaitingUtterances = Math.max(0, waitingUtterances);
            if (closed || lastWaitingUtterances <= 0 || slots.size() >= maxSlots) {
                return;
            }
            if (anySlotStarting()) {
                // A slot is already loading; wait for it instead of mapping a second model, and
                // re-check the backlog as soon as it can decode.
                scheduleReadinessWatch();
                return;
            }
            if (growthRequested) {
                return;
            }
            int idle = 0;
            for (Entry entry : slots) {
                if (!entry.inUse && !entry.slot.busy() && entry.slot.state() == LocalSpeechEngine.State.AVAILABLE) {
                    idle++;
                }
            }
            if (lastWaitingUtterances <= idle) {
                return;
            }
            requestGrowth();
        }
    }

    /** Starts the readiness poll once, so a loading slot cannot hide the backlog it was meant to serve. */
    private void scheduleReadinessWatch() {
        if (readinessWatchScheduled || closed) {
            return;
        }
        readinessWatchScheduled = true;
        try {
            maintenance.schedule(this::watchSlotReadiness, ACQUIRE_POLL_MILLIS, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException stopped) {
            readinessWatchScheduled = false;
        }
    }

    /**
     * Runs until the loading slot can decode, then re-checks the backlog. Without this, a backlog
     * that built up during the initial model load would only be noticed after that slot's first
     * decode finished, which is a full decode of delay before the pool starts to grow.
     */
    private void watchSlotReadiness() {
        synchronized (lock) {
            if (closed) {
                readinessWatchScheduled = false;
                return;
            }
            if (anySlotStarting()) {
                try {
                    maintenance.schedule(this::watchSlotReadiness, ACQUIRE_POLL_MILLIS, TimeUnit.MILLISECONDS);
                } catch (RejectedExecutionException stopped) {
                    readinessWatchScheduled = false;
                }
                return;
            }
            readinessWatchScheduled = false;
        }
        IntSupplier supplier = backlogSupplier;
        growForWaitingWork(supplier != null ? supplier.getAsInt() : lastWaitingUtterances);
    }

    /** Lets the readiness watcher read the recognition stage's current queue instead of a cached count. */
    public void setBacklogSupplier(IntSupplier supplier) {
        this.backlogSupplier = supplier;
    }

    /** Aggregate state for the settings screen and {@code /chatglot voice status}. */
    public LocalSpeechEngine.State state() {
        synchronized (lock) {
            if (closed) {
                return LocalSpeechEngine.State.CLOSED;
            }
            boolean starting = false;
            for (Entry entry : slots) {
                LocalSpeechEngine.State state = entry.slot.state();
                if (state == LocalSpeechEngine.State.AVAILABLE) {
                    return LocalSpeechEngine.State.AVAILABLE;
                }
                starting |= state == LocalSpeechEngine.State.STARTING;
            }
            return starting ? LocalSpeechEngine.State.STARTING : LocalSpeechEngine.State.UNAVAILABLE;
        }
    }

    public String unavailableReason() {
        synchronized (lock) {
            for (Entry entry : slots) {
                String reason = entry.slot.unavailableReason();
                if (reason != null && !reason.isBlank()) {
                    return reason;
                }
            }
        }
        return null;
    }

    @Override
    public void close() {
        List<Entry> closing;
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            closing = new ArrayList<>(slots);
            slots.clear();
            lock.notifyAll();
        }
        maintenance.shutdownNow();
        for (Entry entry : closing) {
            closeQuietly(entry.slot);
        }
    }

    /**
     * Auto sizing rule: one slot per {@link #PROCESSORS_PER_SLOT} logical processors, at most
     * {@link #MAX_SLOTS}, and at most two for the models that need about 1.2 GiB per engine. An
     * explicit value wins over the rule and is clamped to the supported range.
     */
    static int resolveMaxSlots(int configuredMaxSlots, int processors, String modelId) {
        if (configuredMaxSlots > 0) {
            return Math.clamp(configuredMaxSlots, 1, MAX_SLOTS);
        }
        int automatic = Math.clamp(Math.max(1, processors) / PROCESSORS_PER_SLOT, 1, MAX_SLOTS);
        return LARGE_MODELS.contains(modelId) ? Math.min(automatic, 2) : automatic;
    }

    /**
     * Growth guard: keep twice the model's on-disk size plus {@link #MEMORY_HEADROOM_BYTES} free.
     * An unknown free-memory reading (-1) never blocks growth.
     */
    static boolean hasMemoryForAnotherSlot(long freeMemoryBytes, long modelBytes) {
        if (freeMemoryBytes < 0 || modelBytes <= 0) {
            return true;
        }
        return freeMemoryBytes >= 2 * modelBytes + MEMORY_HEADROOM_BYTES;
    }

    private Acquired acquire(long deadlineNanos) {
        synchronized (lock) {
            while (!closed) {
                long remainingNanos = remainingNanos(deadlineNanos);
                if (remainingNanos <= 0) {
                    return Acquired.EXPIRED;
                }
                Entry idle = idleEntry();
                if (idle != null) {
                    idle.inUse = true;
                    idle.lastUsedNanos = System.nanoTime();
                    return new Acquired(idle, false);
                }
                if (!hasUsableSlot()) {
                    // Every slot failed to load: report an empty transcript instead of parking a
                    // recognition worker forever. The status already reports the native failure.
                    return Acquired.UNAVAILABLE;
                }
                // Every loaded slot is busy and an utterance is waiting: this is the moment to grow.
                // A slot that is still loading is not busy, so wait for it instead of loading another.
                if (slots.size() < maxSlots && !anySlotStarting()) {
                    requestGrowth();
                }
                try {
                    // Never sleep past the deadline: the caller is waiting for an answer, not for
                    // the next poll.
                    long waitMillis = Math.min(
                        ACQUIRE_POLL_MILLIS, TimeUnit.NANOSECONDS.toMillis(remainingNanos)
                    );
                    lock.wait(Math.max(1L, waitMillis));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return Acquired.UNAVAILABLE;
                }
            }
            return Acquired.UNAVAILABLE;
        }
    }

    /**
     * Time left before the deadline, or {@link Long#MAX_VALUE} when there is none. The no-deadline
     * case is handled separately because {@link System#nanoTime()} may be negative: subtracting it
     * from a sentinel maximum would overflow and look like an expired deadline.
     */
    private static long remainingNanos(long deadlineNanos) {
        return deadlineNanos == NO_DEADLINE ? Long.MAX_VALUE : deadlineNanos - System.nanoTime();
    }

    private static boolean hasExpired(long deadlineNanos) {
        return deadlineNanos != NO_DEADLINE && System.nanoTime() >= deadlineNanos;
    }

    private boolean hasUsableSlot() {
        for (Entry entry : slots) {
            LocalSpeechEngine.State state = entry.slot.state();
            if (state == LocalSpeechEngine.State.AVAILABLE || state == LocalSpeechEngine.State.STARTING) {
                return true;
            }
        }
        return false;
    }

    private boolean anySlotStarting() {
        for (Entry entry : slots) {
            if (entry.slot.state() == LocalSpeechEngine.State.STARTING) {
                return true;
            }
        }
        return false;
    }

    private void release(Entry entry) {
        synchronized (lock) {
            entry.inUse = false;
            entry.lastUsedNanos = System.nanoTime();
            lock.notifyAll();
        }
    }

    private Entry idleEntry() {
        for (Entry entry : slots) {
            if (!entry.inUse && !entry.slot.busy() && entry.slot.state() == LocalSpeechEngine.State.AVAILABLE) {
                return entry;
            }
        }
        return null;
    }

    private void requestGrowth() {
        if (growthRequested || closed) {
            return;
        }
        growthRequested = true;
        try {
            maintenance.execute(this::loadSlot);
        } catch (RejectedExecutionException stopped) {
            growthRequested = false;
        }
    }

    /** Runs on the maintenance thread: creating a slot only starts its asynchronous load. */
    private void loadSlot() {
        try {
            if (!hasMemoryForAnotherSlot(freeMemoryBytes.getAsLong(), modelBytes)) {
                logLowMemoryOnce();
                return;
            }
            synchronized (lock) {
                if (closed || slots.size() >= maxSlots) {
                    return;
                }
            }
            Slot slot = slotFactory.get();
            boolean accepted;
            synchronized (lock) {
                accepted = !closed && slots.size() < maxSlots;
                if (accepted) {
                    slots.add(new Entry(slot, System.nanoTime()));
                    lock.notifyAll();
                }
            }
            if (accepted) {
                LOGGER.info("Loading an extra local speech engine slot ({} of {})", loadedSlots(), maxSlots);
                notifySlotCount();
            } else {
                closeQuietly(slot);
            }
        } catch (LinkageError | RuntimeException failure) {
            LOGGER.warn("Could not start an extra local speech engine", failure);
        } finally {
            synchronized (lock) {
                growthRequested = false;
                lock.notifyAll();
            }
        }
    }

    /**
     * Closes idle and failed slots. A failed slot is dropped so the next waiting utterance can load
     * a fresh one, and the last slot is always kept so the status keeps reporting the failure.
     * Newer slots are closed first, which keeps the slot that has been in use the longest.
     */
    void closeIdleSlots(long nowNanos) {
        List<Entry> closing = new ArrayList<>();
        synchronized (lock) {
            if (closed) {
                return;
            }
            for (int index = slots.size() - 1; index >= 0 && slots.size() > 1; index--) {
                Entry entry = slots.get(index);
                if (entry.inUse || entry.slot.busy()) {
                    continue;
                }
                LocalSpeechEngine.State state = entry.slot.state();
                boolean failed = state == LocalSpeechEngine.State.UNAVAILABLE
                    || state == LocalSpeechEngine.State.CLOSED;
                boolean overMaximum = slots.size() > maxSlots;
                // A slot that is still loading has never served an utterance, so its age says
                // nothing about demand; only an explicit shrink closes it.
                boolean idle = state != LocalSpeechEngine.State.STARTING
                    && nowNanos - entry.lastUsedNanos >= IDLE_CLOSE_AFTER.toNanos();
                if (failed || overMaximum || idle) {
                    slots.remove(index);
                    closing.add(entry);
                }
            }
            lock.notifyAll();
        }
        for (Entry entry : closing) {
            closeQuietly(entry.slot);
        }
        if (!closing.isEmpty()) {
            notifySlotCount();
        }
    }

    private void notifySlotCount() {
        int count = loadedSlots();
        synchronized (lock) {
            if (count == notifiedSlotCount) {
                return;
            }
            notifiedSlotCount = count;
        }
        slotCountListener.accept(count);
    }

    private void logLowMemoryOnce() {
        synchronized (lock) {
            if (lowMemoryLogged) {
                return;
            }
            lowMemoryLogged = true;
        }
        LOGGER.info(
            "Not loading another local speech engine: free memory is below {} MiB for {}",
            (2 * modelBytes + MEMORY_HEADROOM_BYTES) / (1024 * 1024),
            modelId
        );
    }

    private static void closeQuietly(Slot slot) {
        try {
            slot.close();
        } catch (LinkageError | RuntimeException failure) {
            LOGGER.warn("Could not close a local speech engine slot", failure);
        }
    }

    private static long onDiskBytes(LocalSpeechModelCatalog.Model model) {
        return model.files().stream().mapToLong(LocalSpeechModelCatalog.ModelFile::sizeBytes).sum();
    }

    /** Free physical memory through the JDK's extended bean, or -1 when the platform has no answer. */
    private static long freePhysicalMemoryBytes() {
        try {
            java.lang.management.OperatingSystemMXBean bean =
                java.lang.management.ManagementFactory.getOperatingSystemMXBean();
            if (bean instanceof com.sun.management.OperatingSystemMXBean extended) {
                return extended.getFreeMemorySize();
            }
        } catch (LinkageError | RuntimeException unavailable) {
            LOGGER.debug("Free physical memory is not available on this platform", unavailable);
        }
        return -1L;
    }

    /**
     * Outcome of waiting for a slot: the slot to decode on, or nothing together with the reason.
     * {@code expired} separates "the utterance's deadline passed" from "the pool cannot serve it",
     * so the caller can report the first as stale instead of as an empty transcript.
     */
    private record Acquired(Entry entry, boolean expired) {
        private static final Acquired EXPIRED = new Acquired(null, true);
        private static final Acquired UNAVAILABLE = new Acquired(null, false);
    }

    private static final class Entry {
        private final Slot slot;
        private long lastUsedNanos;
        private boolean inUse;

        private Entry(Slot slot, long lastUsedNanos) {
            this.slot = slot;
            this.lastUsedNanos = lastUsedNanos;
        }
    }

    private static final class EngineSlot implements Slot {
        private final LocalSpeechEngine engine;

        private EngineSlot(LocalSpeechEngine engine) {
            this.engine = engine;
        }

        @Override
        public LocalTranscript transcribe(short[] samples, String languageHint) {
            return engine.transcribe(samples, languageHint);
        }

        @Override
        public LocalSpeechEngine.State state() {
            return engine.state();
        }

        @Override
        public boolean busy() {
            return engine.isBusy();
        }

        @Override
        public String unavailableReason() {
            return engine.unavailableReason();
        }

        @Override
        public void close() {
            engine.close();
        }
    }
}

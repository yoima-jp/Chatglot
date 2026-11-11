package io.github.chatglot.voice;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A stage of the voice caption pipeline: a fair per-speaker queue plus the worker threads that run
 * its items.
 *
 * <p>The worker count is fixed at construction, but the number of items allowed to run at once is
 * adjustable because the recognition provider decides it: the local pool runs one decode per loaded
 * engine slot, while the API providers run one request per speaker up to a global ceiling.
 *
 * <p>{@link #invalidate()} cancels the stage. It drops the queues and interrupts every worker, so
 * a request that is already on the network is abandoned instead of holding a slot for a caption
 * that will never be shown.
 */
final class VoiceWorkScheduler<T> implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("Chatglot/VoiceCaptions");
    private static final long WORKER_POLL_MILLIS = 250L;

    private final FairSpeakerQueue<T> queue;
    private final Consumer<T> expiredHandler;
    private final Consumer<T> handler;
    private final List<Thread> workers;
    private volatile boolean closed;

    VoiceWorkScheduler(
        String threadName,
        int maxThreads,
        int parallelism,
        int capacity,
        Predicate<T> expired,
        Consumer<T> expiredHandler,
        Consumer<T> handler
    ) {
        this.queue = new FairSpeakerQueue<>(capacity, expired);
        this.queue.setParallelism(parallelism);
        this.expiredHandler = expiredHandler;
        this.handler = handler;
        this.workers = new ArrayList<>(maxThreads);
        for (int index = 0; index < maxThreads; index++) {
            Thread worker = new Thread(this::work, threadName + "-" + (index + 1));
            worker.setDaemon(true);
            worker.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 2));
            workers.add(worker);
            worker.start();
        }
    }

    FairSpeakerQueue.Offer<T> submit(String speakerKey, T item) {
        return queue.offer(speakerKey, item);
    }

    /** Returns a dispatched item to the front of its speaker's queue; see {@link FairSpeakerQueue}. */
    FairSpeakerQueue.Offer<T> requeueFront(String speakerKey, T item) {
        return queue.requeueFront(speakerKey, item);
    }

    void setParallelism(int parallelism) {
        queue.setParallelism(parallelism);
    }

    /**
     * Drops all waiting and in-flight items and interrupts the workers. Later completions of the
     * abandoned items release nothing because their slot ownership was cleared here.
     */
    void invalidate() {
        queue.clear();
        for (Thread worker : workers) {
            worker.interrupt();
        }
    }

    int waitingCount() {
        return queue.waitingCount();
    }

    int inFlightCount() {
        return queue.inFlightCount();
    }

    @Override
    public void close() {
        closed = true;
        queue.close();
        for (Thread worker : workers) {
            worker.interrupt();
        }
    }

    private void work() {
        while (!closed) {
            FairSpeakerQueue.Poll<T> poll;
            try {
                poll = queue.poll(WORKER_POLL_MILLIS);
            } catch (InterruptedException interrupted) {
                // invalidate() and close() interrupt idle workers on purpose; keep serving.
                continue;
            }
            // Expired items are handled outside the queue lock so their handlers may take other locks.
            for (T item : poll.expired()) {
                accept(expiredHandler, item);
            }
            if (poll.entry() == null) {
                continue;
            }
            try {
                accept(handler, poll.entry().item());
            } finally {
                queue.complete(poll.entry());
                // A cancelled request leaves the flag set; clear it so the next item can run.
                Thread.interrupted();
            }
        }
    }

    private static <T> void accept(Consumer<T> consumer, T item) {
        try {
            consumer.accept(item);
        } catch (RuntimeException error) {
            LOGGER.warn("Voice caption stage failed", error);
        }
    }
}

package io.github.chatglot.voice;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Bounded work queue that keeps one FIFO per speaker and serves the speakers round-robin.
 *
 * <p>Voice captions arrive from several players at once, so a single FIFO lets one talkative
 * speaker starve everybody else and makes the newest speaker wait behind a long backlog. Serving
 * one item per speaker in turn bounds that head-of-line blocking while still preserving the order
 * of each speaker's own utterances.
 *
 * <p>At most {@code parallelism} items run at once and at most one item per speaker, so a slow
 * provider call for one player never runs two calls for the same speaker concurrently.
 *
 * <p>When the queue is full the oldest waiting item of the speaker with the most waiting items is
 * dropped. Dropping from the longest queue keeps the speakers balanced instead of repeatedly
 * punishing whichever speaker happened to submit last.
 *
 * <p>Items that outlived their deadline are removed before they are dispatched and are handed back
 * to the caller, so a stale item never occupies a slot and the caller decides what to report.
 */
final class FairSpeakerQueue<T> {
    /** One dispatched item together with the speaker it belongs to. */
    record Entry<T>(String speakerKey, T item) {
    }

    /** Result of an offer: whether the queue accepted work and which waiting item it had to drop. */
    record Offer<T>(boolean accepted, T dropped) {
    }

    /** Result of a poll: the item to run (if any) plus the expired items that were discarded. */
    record Poll<T>(Entry<T> entry, List<T> expired) {
        static <T> Poll<T> empty() {
            return new Poll<>(null, List.of());
        }
    }

    private final int capacity;
    private final Predicate<T> expired;
    private final Map<String, ArrayDeque<T>> waiting = new LinkedHashMap<>();
    private final Map<String, Entry<T>> inFlight = new LinkedHashMap<>();
    // The round-robin order of the speakers that have waiting items, and the position of the next
    // speaker to serve. The order is kept apart from the waiting map so a speaker that runs out of
    // items does not move the rotation: with A=3, B=1, C=1 waiting, remembering only the speaker
    // served last restarted the scan at A and produced A, B, A, C, A instead of A, B, C, A, A.
    private final List<String> rotation = new ArrayList<>();
    private int rotationCursor;
    private int parallelism = 1;
    private boolean closed;

    FairSpeakerQueue(int capacity, Predicate<T> expired) {
        this.capacity = Math.max(1, capacity);
        this.expired = expired;
    }

    synchronized Offer<T> offer(String speakerKey, T item) {
        if (closed) {
            return new Offer<>(false, null);
        }
        T dropped = null;
        if (waitingCount() >= capacity) {
            String victim = speakerWithMostWaiting();
            if (victim != null) {
                ArrayDeque<T> queue = waiting.get(victim);
                dropped = queue.pollFirst();
                if (queue.isEmpty()) {
                    removeSpeaker(victim);
                }
            }
        }
        enqueue(speakerKey, item, false);
        notifyAll();
        return new Offer<>(true, dropped);
    }

    /**
     * Puts an item that was already dispatched back at the front of its speaker's queue, keeping
     * that speaker's order and its place ahead of newer utterances.
     *
     * <p>A full queue makes room exactly as {@link #offer} does, by dropping the oldest waiting item
     * of the longest queue: the returned item is a retry of speech that was already accepted, so it
     * must not be lost to a backlog of older work. The queue stays bounded either way, and the
     * caller reports the evicted item.
     */
    synchronized Offer<T> requeueFront(String speakerKey, T item) {
        if (closed) {
            return new Offer<>(false, null);
        }
        T dropped = null;
        if (waitingCount() >= capacity) {
            String victim = speakerWithMostWaiting();
            if (victim != null) {
                ArrayDeque<T> queue = waiting.get(victim);
                dropped = queue.pollFirst();
                if (queue.isEmpty()) {
                    removeSpeaker(victim);
                }
            }
        }
        enqueue(speakerKey, item, true);
        notifyAll();
        return new Offer<>(true, dropped);
    }

    /** Dispatches the next item without blocking, or returns what expired while waiting. */
    synchronized Poll<T> pollNow() {
        List<T> expiredItems = new ArrayList<>(0);
        dropExpiredHeads(expiredItems);
        if (closed || inFlight.size() >= parallelism || rotation.isEmpty()) {
            return new Poll<>(null, expiredItems);
        }
        int size = rotation.size();
        int start = rotationCursor % size;
        for (int offset = 0; offset < size; offset++) {
            int index = (start + offset) % size;
            String speakerKey = rotation.get(index);
            if (inFlight.containsKey(speakerKey)) {
                continue;
            }
            ArrayDeque<T> queue = waiting.get(speakerKey);
            T item = queue.pollFirst();
            Entry<T> entry = new Entry<>(speakerKey, item);
            inFlight.put(speakerKey, entry);
            if (queue.isEmpty()) {
                // The speaker leaves the rotation, so the cursor moves to the index its successor
                // takes over. Leaving it where it was would serve a speaker that this scan skipped
                // before the speaker that actually follows the one just served.
                rotationCursor = index;
                removeAt(index);
            } else {
                // The next speaker in the rotation is served next, whether or not this one still
                // has waiting items.
                rotationCursor = index + 1;
                normalizeCursor();
            }
            return new Poll<>(entry, expiredItems);
        }
        return new Poll<>(null, expiredItems);
    }

    /** Blocks until an item is dispatched, items expire, the timeout elapses, or the queue closes. */
    synchronized Poll<T> poll(long timeoutMillis) throws InterruptedException {
        long deadline = System.nanoTime() + Math.max(0L, timeoutMillis) * 1_000_000L;
        while (!closed) {
            Poll<T> poll = pollNow();
            if (poll.entry() != null || !poll.expired().isEmpty()) {
                return poll;
            }
            long remainingNanos = deadline - System.nanoTime();
            if (remainingNanos <= 0) {
                return Poll.empty();
            }
            // wait(0) would block forever, so always leave at least one millisecond.
            wait(Math.max(1L, remainingNanos / 1_000_000L));
        }
        return Poll.empty();
    }

    /**
     * Releases the speaker's slot. Only the entry that still owns the slot releases it, so a
     * completion from an invalidated generation cannot free a slot that newer work now holds.
     */
    synchronized void complete(Entry<T> entry) {
        if (entry != null && inFlight.get(entry.speakerKey()) == entry) {
            inFlight.remove(entry.speakerKey());
            notifyAll();
        }
    }

    synchronized void setParallelism(int value) {
        parallelism = Math.max(1, value);
        notifyAll();
    }

    /** Drops every waiting and in-flight item and wakes the workers so they can pick up new work. */
    synchronized void clear() {
        waiting.clear();
        rotation.clear();
        rotationCursor = 0;
        inFlight.clear();
        notifyAll();
    }

    synchronized void close() {
        closed = true;
        clear();
    }

    synchronized int waitingCount() {
        int count = 0;
        for (ArrayDeque<T> queue : waiting.values()) {
            count += queue.size();
        }
        return count;
    }

    synchronized int inFlightCount() {
        return inFlight.size();
    }

    private void dropExpiredHeads(List<T> expiredItems) {
        if (expired == null) {
            return;
        }
        boolean removed = false;
        Iterator<Map.Entry<String, ArrayDeque<T>>> iterator = waiting.entrySet().iterator();
        while (iterator.hasNext()) {
            ArrayDeque<T> queue = iterator.next().getValue();
            while (!queue.isEmpty() && expired.test(queue.peekFirst())) {
                expiredItems.add(queue.pollFirst());
            }
            if (queue.isEmpty()) {
                iterator.remove();
                removed = true;
            }
        }
        if (removed) {
            // Backwards, so removing one speaker cannot shift the index of another one still to
            // check, and the cursor keeps pointing at the speaker that follows the removed one.
            for (int index = rotation.size() - 1; index >= 0; index--) {
                if (!waiting.containsKey(rotation.get(index))) {
                    removeAt(index);
                }
            }
        }
    }

    /**
     * Appends the item to its speaker's queue. A speaker that starts talking joins the end of the
     * rotation; one that still has waiting items keeps its place.
     */
    private void enqueue(String speakerKey, T item, boolean front) {
        ArrayDeque<T> queue = waiting.get(speakerKey);
        if (queue == null) {
            queue = new ArrayDeque<>();
            waiting.put(speakerKey, queue);
            rotation.add(speakerKey);
        }
        if (front) {
            queue.addFirst(item);
        } else {
            queue.addLast(item);
        }
    }

    private void removeSpeaker(String speakerKey) {
        int index = rotation.indexOf(speakerKey);
        if (index >= 0) {
            removeAt(index);
        }
    }

    /**
     * Removes the speaker at {@code index} from the waiting map and the rotation. The speaker that
     * followed it takes its place in the rotation, so the cursor keeps pointing at the next speaker
     * instead of restarting at the first one.
     */
    private void removeAt(int index) {
        waiting.remove(rotation.remove(index));
        if (index < rotationCursor) {
            rotationCursor--;
        }
        normalizeCursor();
    }

    private void normalizeCursor() {
        if (rotationCursor < 0 || rotationCursor >= rotation.size()) {
            rotationCursor = 0;
        }
    }

    private String speakerWithMostWaiting() {
        String victim = null;
        int most = -1;
        for (Map.Entry<String, ArrayDeque<T>> entry : waiting.entrySet()) {
            int size = entry.getValue().size();
            if (size > most) {
                most = size;
                victim = entry.getKey();
            }
        }
        return victim;
    }
}

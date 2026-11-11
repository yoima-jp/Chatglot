package io.github.chatglot.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class FairSpeakerQueueTest {
    @Test
    void servesSpeakersRoundRobinInsteadOfDrainingOneFifo() {
        FairSpeakerQueue<String> queue = new FairSpeakerQueue<>(8, null);
        queue.offer("alex", "alex-1");
        queue.offer("alex", "alex-2");
        queue.offer("steve", "steve-1");
        queue.offer("steve", "steve-2");

        assertEquals(List.of("alex-1", "steve-1", "alex-2", "steve-2"), drain(queue, 4));
    }

    @Test
    void keepsAtMostOneItemPerSpeakerInFlight() {
        FairSpeakerQueue<String> queue = new FairSpeakerQueue<>(8, null);
        queue.setParallelism(3);
        queue.offer("alex", "alex-1");
        queue.offer("alex", "alex-2");
        queue.offer("steve", "steve-1");

        FairSpeakerQueue.Entry<String> first = queue.pollNow().entry();
        assertEquals("alex-1", first.item());
        FairSpeakerQueue.Entry<String> second = queue.pollNow().entry();
        assertEquals("steve-1", second.item());
        // Alex still owns a slot, so the second Alex utterance must wait even though a slot is free.
        assertNull(queue.pollNow().entry());

        queue.complete(first);
        assertEquals("alex-2", queue.pollNow().entry().item());
    }

    @Test
    void keepsTheRotationWhenTheSpeakerServedLastRunsOutOfItems() {
        FairSpeakerQueue<String> queue = new FairSpeakerQueue<>(8, null);
        queue.setParallelism(1);
        queue.offer("alex", "alex-1");
        queue.offer("alex", "alex-2");
        queue.offer("alex", "alex-3");
        queue.offer("steve", "steve-1");
        queue.offer("kate", "kate-1");

        // Remembering only the speaker served last restarts the scan at Alex as soon as Steve's
        // queue empties, which produced A, B, A, C, A instead of A, B, C, A, A.
        assertEquals(List.of("alex-1", "steve-1", "kate-1", "alex-2", "alex-3"), drain(queue, 5));
    }

    @Test
    void aSpeakerThatEmptiesAndRejoinsWaitsForItsNextTurn() {
        FairSpeakerQueue<String> queue = new FairSpeakerQueue<>(8, null);
        queue.setParallelism(1);
        queue.offer("alex", "alex-1");
        queue.offer("alex", "alex-2");
        queue.offer("steve", "steve-1");

        FairSpeakerQueue.Entry<String> alex = queue.pollNow().entry();
        assertEquals("alex-1", alex.item());
        queue.complete(alex);
        FairSpeakerQueue.Entry<String> steve = queue.pollNow().entry();
        assertEquals("steve-1", steve.item());
        queue.complete(steve);

        // Steve's queue emptied, so he rejoins at the end of the rotation behind Alex's turn.
        queue.offer("steve", "steve-2");
        assertEquals(List.of("alex-2", "steve-2"), drain(queue, 2));
    }

    @Test
    void aSpeakerSkippedAsInFlightDoesNotJumpAheadOfTheNextSpeaker() {
        FairSpeakerQueue<String> queue = new FairSpeakerQueue<>(8, null);
        queue.setParallelism(2);
        queue.offer("alex", "alex-1");
        queue.offer("alex", "alex-2");
        // Alex is served first and keeps a waiting item, so the cursor wraps back to his position.
        FairSpeakerQueue.Entry<String> alex = queue.pollNow().entry();
        assertEquals("alex-1", alex.item());
        // Steve and Kate join the end of the rotation while Alex still owns his slot.
        queue.offer("steve", "steve-1");
        queue.offer("kate", "kate-1");

        // The scan skips the in-flight Alex and serves Steve, whose queue then empties.
        FairSpeakerQueue.Entry<String> steve = queue.pollNow().entry();
        assertEquals("steve-1", steve.item());
        queue.complete(steve);
        queue.complete(alex);

        // Kate follows Steve in the rotation, so she comes before Alex's second utterance.
        assertEquals(List.of("kate-1", "alex-2"), drain(queue, 2));
    }

    @Test
    void dropsTheOldestWaitingItemOfTheBusiestSpeakerWhenFull() {
        FairSpeakerQueue<String> queue = new FairSpeakerQueue<>(3, null);
        queue.offer("alex", "alex-1");
        queue.offer("alex", "alex-2");
        queue.offer("steve", "steve-1");

        FairSpeakerQueue.Offer<String> first = queue.offer("kate", "kate-1");
        assertTrue(first.accepted());
        assertEquals("alex-1", first.dropped());
        assertEquals(3, queue.waitingCount());

        // The speakers are now balanced, so the tie is resolved in submission order.
        FairSpeakerQueue.Offer<String> second = queue.offer("kate", "kate-2");
        assertEquals("alex-2", second.dropped());
        assertEquals(3, queue.waitingCount());
    }

    @Test
    void handsBackItemsThatOutlivedTheirDeadlineInsteadOfDispatchingThem() {
        AtomicLong clock = new AtomicLong(0L);
        FairSpeakerQueue<String> queue = new FairSpeakerQueue<>(8, item -> clock.get() > 10L);
        queue.offer("alex", "alex-1");

        clock.set(11L);
        FairSpeakerQueue.Poll<String> poll = queue.pollNow();
        assertNull(poll.entry());
        assertEquals(List.of("alex-1"), poll.expired());
        assertEquals(0, queue.waitingCount());
    }

    @Test
    void invalidationReleasesSlotsAndIgnoresLateCompletions() {
        FairSpeakerQueue<String> queue = new FairSpeakerQueue<>(8, null);
        queue.setParallelism(1);
        queue.offer("alex", "alex-1");
        FairSpeakerQueue.Entry<String> abandoned = queue.pollNow().entry();
        assertEquals(1, queue.inFlightCount());

        queue.clear();
        assertEquals(0, queue.inFlightCount());
        assertEquals(0, queue.waitingCount());

        queue.offer("steve", "steve-1");
        FairSpeakerQueue.Entry<String> current = queue.pollNow().entry();
        assertEquals("steve-1", current.item());

        // The abandoned generation must not free the slot that current work now holds.
        queue.complete(abandoned);
        assertEquals(1, queue.inFlightCount());
        assertNull(queue.pollNow().entry());
    }

    @Test
    void rejectsWorkAfterCloseWithoutDroppingAnything() {
        FairSpeakerQueue<String> queue = new FairSpeakerQueue<>(2, null);
        queue.close();

        FairSpeakerQueue.Offer<String> offer = queue.offer("alex", "alex-1");
        assertFalse(offer.accepted());
        assertNull(offer.dropped());
    }

    private static List<String> drain(FairSpeakerQueue<String> queue, int count) {
        List<String> items = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            FairSpeakerQueue.Entry<String> entry = queue.pollNow().entry();
            items.add(entry.item());
            queue.complete(entry);
        }
        return items;
    }
}

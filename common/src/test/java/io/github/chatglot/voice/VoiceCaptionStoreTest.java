package io.github.chatglot.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class VoiceCaptionStoreTest {
    @Test
    void olderUtteranceFinishingLateIsNotStoredBehindANewerCaption() {
        VoiceCaptionStore store = new VoiceCaptionStore();
        VoiceSpeaker speaker = speaker("channel-a");
        VoiceUtterance older = utterance(speaker);
        VoiceUtterance newer = utterance(speaker);

        // Parallel recognition finishes out of order: the newer utterance arrives first.
        store.add(newer, "second", "en", VoiceCaption.State.DONE);
        assertNull(store.add(older, "first", "en", VoiceCaption.State.DONE));

        // Storing the older utterance would make it the first active caption once the newer one
        // expires, so the speaker's speech would be shown backwards.
        List<VoiceCaption> captions = store.captionsForEntity(speaker.entityId());
        assertEquals(1, captions.size());
        assertEquals(newer.id(), captions.get(0).utteranceId());
        assertEquals("second", captions.get(0).originalText());
        assertEquals(newer.id(), store.recent(1).get(0).utteranceId());
    }

    @Test
    void aLateTranslationKeepsTheOriginalDisplayTime() {
        VoiceCaptionStore store = new VoiceCaptionStore();
        VoiceSpeaker speaker = speaker("channel-b");
        VoiceUtterance utterance = utterance(speaker);

        VoiceCaption added = store.add(utterance, "hello", "en", VoiceCaption.State.TRANSLATING);
        store.complete(utterance.id(), "こんにちは", VoiceCaption.State.DONE);

        VoiceCaption completed = store.captionsForEntity(speaker.entityId()).get(0);
        assertEquals("こんにちは", completed.translatedText());
        assertEquals(VoiceCaption.State.DONE, completed.state());
        assertEquals(added.createdAtMillis(), completed.createdAtMillis());
        assertTrue(completed.updatedAtMillis() >= completed.createdAtMillis());
    }

    @Test
    void trimsTheOldestCaptionsOfASpeaker() {
        VoiceCaptionStore store = new VoiceCaptionStore();
        VoiceSpeaker speaker = speaker("channel-c");
        VoiceUtterance newest = null;
        for (int index = 0; index < 12; index++) {
            newest = utterance(speaker);
            store.add(newest, "line-" + index, "en", VoiceCaption.State.DONE);
        }

        List<VoiceCaption> captions = store.captionsForEntity(speaker.entityId());
        assertEquals(8, captions.size());
        assertEquals(newest.id(), captions.get(0).utteranceId());
    }

    @Test
    void keepsSpeakersSeparate() {
        VoiceCaptionStore store = new VoiceCaptionStore();
        VoiceSpeaker alex = speaker("channel-d");
        VoiceSpeaker steve = speaker("channel-e");
        store.add(utterance(alex), "alex", "en", VoiceCaption.State.DONE);
        store.add(utterance(steve), "steve", "en", VoiceCaption.State.DONE);

        assertEquals(1, store.captionsForEntity(alex.entityId()).size());
        assertEquals(1, store.captionsForEntity(steve.entityId()).size());
        assertTrue(store.captionsForEntity(null).isEmpty());
    }

    private static VoiceSpeaker speaker(String channelId) {
        return new VoiceSpeaker(channelId, UUID.randomUUID(), VoiceSpeaker.Kind.ENTITY, "Alex");
    }

    private static VoiceUtterance utterance(VoiceSpeaker speaker) {
        return new VoiceUtterance(speaker, new short[0], "en", System.currentTimeMillis());
    }
}

package io.github.chatglot.voice;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class VoiceCaptionStore {
    private static final int MAX_CAPTIONS_PER_SPEAKER = 8;
    private static final int MAX_SPEAKERS = 32;

    private final Map<String, ArrayDeque<VoiceCaption>> captionsBySpeaker = new HashMap<>();

    /**
     * Stores the transcript of a finished utterance.
     *
     * @return the stored caption, or {@code null} when the ordering rule discarded the utterance
     *     because a newer caption from the same speaker is already stored
     */
    public synchronized VoiceCaption add(VoiceUtterance utterance, String originalText, String sourceLanguage, VoiceCaption.State state) {
        VoiceSpeaker speaker = utterance.speaker();
        String key = speakerKey(speaker);
        ArrayDeque<VoiceCaption> stored = captionsBySpeaker.get(key);
        if (stored != null) {
            VoiceCaption newest = stored.peekFirst();
            if (newest != null && newest.utteranceId() > utterance.id()) {
                // Recognition finishes out of order. Storing this older utterance behind a newer one
                // would make it the first active caption once the newer one expires, so the speaker's
                // speech would be shown backwards. Drop it instead.
                return null;
            }
        }
        ArrayDeque<VoiceCaption> captions = captionsBySpeaker.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        long now = System.currentTimeMillis();
        VoiceCaption caption = new VoiceCaption(
            utterance.id(), key, speaker.channelId(), speaker.entityId(), speaker.label(), speaker.kind(),
            originalText, null, sourceLanguage, state, now, now
        );
        // The deque is newest first, and the check above guarantees this utterance is the newest.
        captions.addFirst(caption);
        while (captions.size() > MAX_CAPTIONS_PER_SPEAKER) {
            captions.removeLast();
        }
        while (captionsBySpeaker.size() > MAX_SPEAKERS) {
            String oldestKey = captionsBySpeaker.keySet().iterator().next();
            captionsBySpeaker.remove(oldestKey);
        }
        return caption;
    }

    public synchronized void complete(long utteranceId, String translatedText, VoiceCaption.State state) {
        for (ArrayDeque<VoiceCaption> captions : captionsBySpeaker.values()) {
            for (int index = 0; index < captions.size(); index++) {
                VoiceCaption caption = getAt(captions, index);
                if (caption.utteranceId() == utteranceId) {
                    // createdAtMillis is the moment the transcript appeared; a late translation must
                    // not restart the display timer.
                    replaceAt(captions, index, new VoiceCaption(
                        caption.utteranceId(), caption.speakerKey(), caption.channelId(), caption.entityId(),
                        caption.speakerLabel(), caption.kind(), caption.originalText(), translatedText,
                        caption.sourceLanguage(), state, caption.createdAtMillis(), System.currentTimeMillis()
                    ));
                    return;
                }
            }
        }
    }

    public synchronized List<VoiceCaption> recent(int limit) {
        List<VoiceCaption> result = new ArrayList<>();
        for (ArrayDeque<VoiceCaption> captions : captionsBySpeaker.values()) {
            result.addAll(captions);
        }
        result.sort(Comparator.comparingLong(VoiceCaption::utteranceId).reversed());
        return List.copyOf(result.subList(0, Math.min(Math.max(limit, 0), result.size())));
    }

    public synchronized List<VoiceCaption> captionsForEntity(UUID entityId) {
        if (entityId == null) {
            return List.of();
        }
        ArrayDeque<VoiceCaption> captions = captionsBySpeaker.get("entity:" + entityId);
        return captions == null ? List.of() : List.copyOf(captions);
    }

    public synchronized void clear() {
        captionsBySpeaker.clear();
    }

    /** Speaker identity used for ordering and fairness: the entity when known, otherwise the channel. */
    static String speakerKey(VoiceSpeaker speaker) {
        return speaker.entityId() == null
            ? "channel:" + speaker.channelId()
            : "entity:" + speaker.entityId();
    }

    private static VoiceCaption getAt(ArrayDeque<VoiceCaption> captions, int index) {
        Iterator<VoiceCaption> iterator = captions.iterator();
        for (int current = 0; iterator.hasNext(); current++) {
            VoiceCaption caption = iterator.next();
            if (current == index) {
                return caption;
            }
        }
        throw new IndexOutOfBoundsException(index);
    }

    private static void replaceAt(ArrayDeque<VoiceCaption> captions, int index, VoiceCaption replacement) {
        List<VoiceCaption> copy = new ArrayList<>(captions);
        copy.set(index, replacement);
        captions.clear();
        captions.addAll(copy);
    }
}

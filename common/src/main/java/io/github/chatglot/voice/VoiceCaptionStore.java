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

    public synchronized VoiceCaption add(VoiceUtterance utterance, String originalText, String sourceLanguage, VoiceCaption.State state) {
        VoiceSpeaker speaker = utterance.speaker();
        String key = speaker.entityId() == null
            ? "channel:" + speaker.channelId()
            : "entity:" + speaker.entityId();
        ArrayDeque<VoiceCaption> captions = captionsBySpeaker.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        VoiceCaption caption = new VoiceCaption(
            utterance.id(), key, speaker.channelId(), speaker.entityId(), speaker.label(), speaker.kind(),
            originalText, null, sourceLanguage, state, System.currentTimeMillis(), System.currentTimeMillis()
        );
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
        result.sort(Comparator.comparingLong(VoiceCaption::createdAtMillis).reversed());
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

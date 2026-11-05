package io.github.chatglot.fabric.voice;

import io.github.chatglot.voice.VoiceCaption;
import java.util.List;
import java.util.UUID;
import net.minecraft.world.phys.Vec3;

public record VoiceCaptionRenderData(
    UUID entityId,
    List<VoiceCaption> captions,
    boolean showOriginal,
    long durationMillis,
    double nameTagDistance,
    Vec3 nameTagAttachment
) {
    public static final VoiceCaptionRenderData EMPTY = new VoiceCaptionRenderData(null, List.of(), false, 0L, 0.0, null);

    public boolean isEmpty() {
        return captions.isEmpty();
    }
}

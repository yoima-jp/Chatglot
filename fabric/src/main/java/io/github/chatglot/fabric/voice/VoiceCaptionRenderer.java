package io.github.chatglot.fabric.voice;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.chatglot.ChatglotRuntime;
import io.github.chatglot.config.ChatglotConfig;
import io.github.chatglot.voice.VoiceCaption;
import net.fabricmc.fabric.api.client.rendering.v1.FabricRenderState;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.Avatar;
import net.minecraft.world.entity.EntityAttachment;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

public final class VoiceCaptionRenderer {
    private static final int MAX_LINES = 3;
    private static final int MAX_LINE_WIDTH = 160;
    private static final float NAME_TAG_GAP = 0.05F;
    private static final float FADE_MILLIS = 900.0F;
    // Name-tag submission and HUD extraction happen in separate render phases, so a short time window avoids callback-order coupling.
    private static final long HUD_FALLBACK_MILLIS = 250L;
    private static final long RENDERED_ENTRY_TTL_MILLIS = 1_000L;
    private static final RenderStateDataKey<VoiceCaptionRenderData> RENDER_DATA_KEY =
        RenderStateDataKey.create(() -> "chatglot:voice_caption");
    private static final Map<UUID, Long> LAST_RENDERED = new ConcurrentHashMap<>();
    private static volatile long lastPruneMillis;

    private VoiceCaptionRenderer() {
    }

    public static void setRenderData(AvatarRenderState state, VoiceCaptionRenderData data) {
        ((FabricRenderState) (Object) state).setData(RENDER_DATA_KEY, data);
    }

    public static VoiceCaptionRenderData getRenderData(AvatarRenderState state) {
        return ((FabricRenderState) (Object) state).getData(RENDER_DATA_KEY);
    }

    public static VoiceCaptionRenderData extract(Avatar entity, AvatarRenderState state, float partialTick) {
        Minecraft client = Minecraft.getInstance();
        // Match F1 and invisibility to the local viewer, and never echo the local microphone above the local avatar.
        if (!ChatglotRuntime.isInitialized() || client.level == null || client.player == null
            || entity == client.player || client.gui.hud.isHidden()
            || entity.isInvisible() || entity.isInvisibleTo(client.player)) {
            return VoiceCaptionRenderData.EMPTY;
        }

        ChatglotConfig config = ChatglotRuntime.get().configManager().get();
        if (!config.enabled || !config.voiceCaptionsEnabled || !isAboveHead(config)) {
            return VoiceCaptionRenderData.EMPTY;
        }

        List<VoiceCaption> captions = ChatglotRuntime.get().voiceCaptionService().captions()
            .captionsForEntity(entity.getUUID());
        long now = System.currentTimeMillis();
        long durationMillis = config.voiceCaptionDurationSeconds * 1_000L;
        boolean hasActiveCaption = false;
        for (VoiceCaption caption : captions) {
            if (isActive(caption, now, durationMillis)) {
                hasActiveCaption = true;
                break;
            }
        }
        if (!hasActiveCaption) {
            return VoiceCaptionRenderData.EMPTY;
        }

        Holder<Attribute> nameTagDistanceAttribute = Attributes.NAME_TAG_DISTANCE;
        double nameTagDistance = Math.min(entity.getAttribute(nameTagDistanceAttribute).getValue(), 64.0);
        if (state.isDiscrete) {
            // AvatarRenderer.shouldShowName applies this same 32-block cutoff to discrete entities.
            nameTagDistance = Math.min(nameTagDistance, 32.0);
        }
        Vec3 nameTagAttachment = entity.getAttachments().getNullable(
            EntityAttachment.NAME_TAG, 0, entity.getYRot(partialTick)
        );
        return new VoiceCaptionRenderData(
            entity.getUUID(), captions, config.voiceShowOriginal, durationMillis,
            nameTagDistance, nameTagAttachment
        );
    }

    public static void submit(
        AvatarRenderState state,
        VoiceCaptionRenderData data,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        CameraRenderState camera
    ) {
        if (data == null || data.isEmpty() || data.nameTagAttachment() == null
            || !ChatglotRuntime.isInitialized()) {
            return;
        }

        Minecraft client = Minecraft.getInstance();
        if (client.level == null || client.player == null || client.gui.hud.isHidden()
            || data.entityId().equals(client.player.getUUID()) || state.isInvisible || state.isInvisibleToPlayer) {
            return;
        }
        ChatglotConfig config = ChatglotRuntime.get().configManager().get();
        if (!config.enabled || !config.voiceCaptionsEnabled || !isAboveHead(config)
            || state.distanceToCameraSq >= data.nameTagDistance() * data.nameTagDistance()) {
            return;
        }

        long now = System.currentTimeMillis();
        Font font = client.font;
        List<CaptionLine> lines = layout(font, data, now);
        if (lines.isEmpty()) {
            return;
        }

        Vec3 attachment = data.nameTagAttachment();
        poseStack.pushPose();
        float textHeight = lines.size() * font.lineHeight * EntityRenderer.NAMETAG_SCALE;
        float nameTagRise = font.lineHeight * 1.15F * EntityRenderer.NAMETAG_SCALE;
        poseStack.translate(
            attachment.x(),
            attachment.y() + nameTagRise + NAME_TAG_GAP + textHeight,
            attachment.z()
        );
        poseStack.mulPose(new Matrix4f().rotation(camera.orientation));
        poseStack.scale(
            -EntityRenderer.NAMETAG_SCALE,
            -EntityRenderer.NAMETAG_SCALE,
            EntityRenderer.NAMETAG_SCALE
        );

        Font.DisplayMode displayMode = state.isDiscrete ? Font.DisplayMode.NORMAL : Font.DisplayMode.SEE_THROUGH;
        for (int index = 0; index < lines.size(); index++) {
            CaptionLine line = lines.get(index);
            float x = -font.width(line.text()) / 2.0F;
            collector.submitText(
                poseStack,
                x,
                index * font.lineHeight,
                line.text(),
                true,
                displayMode,
                state.lightCoords,
                colorWithAlpha(line.dimmed() ? 0xFFAAAAAA : 0xFFFFFFFF, line.alpha()),
                0,
                0
            );
        }
        poseStack.popPose();

        // Name-tag team rules can hide the vanilla label while the player is still rendered; captions intentionally remain visible.
        LAST_RENDERED.put(data.entityId(), now);
        pruneRenderedEntries(now);
    }

    public static boolean isAboveHead(ChatglotConfig config) {
        return "above_head".equals(config.voiceCaptionDisplay);
    }

    public static boolean isActive(VoiceCaption caption, long now, long durationMillis) {
        long age = now - caption.createdAtMillis();
        return age >= 0 && age < durationMillis;
    }

    public static int alpha(VoiceCaption caption, long now, long durationMillis) {
        long age = now - caption.createdAtMillis();
        if (age < 0 || age >= durationMillis) {
            return 0;
        }
        return (int) (255.0F * Math.min(1.0F, (durationMillis - age) / FADE_MILLIS));
    }

    public static boolean wasRenderedRecently(UUID entityId, long now) {
        Long renderedAt = LAST_RENDERED.get(entityId);
        return renderedAt != null && now >= renderedAt && now - renderedAt <= HUD_FALLBACK_MILLIS;
    }

    private static List<CaptionLine> layout(Font font, VoiceCaptionRenderData data, long now) {
        List<CaptionLine> lines = new ArrayList<>(MAX_LINES);
        for (VoiceCaption caption : data.captions()) {
            if (!isActive(caption, now, data.durationMillis())) {
                continue;
            }
            int alpha = alpha(caption, now, data.durationMillis());
            if (alpha == 0) {
                continue;
            }
            boolean translated = caption.translatedText() != null && !caption.translatedText().isBlank();
            boolean pending = caption.state() == VoiceCaption.State.TRANSLATING;
            String primary = pending || !translated ? caption.originalText() : caption.translatedText();
            addWrapped(font, lines, primary, pending, alpha);

            if (data.showOriginal() && !pending && translated
                && !caption.originalText().equals(caption.translatedText())) {
                addWrapped(font, lines, caption.originalText(), true, alpha);
            }
            if (lines.size() >= MAX_LINES) {
                break;
            }
        }
        return lines;
    }

    private static void addWrapped(Font font, List<CaptionLine> lines, String text, boolean dimmed, int alpha) {
        if (text == null || text.isBlank() || lines.size() >= MAX_LINES) {
            return;
        }
        for (FormattedCharSequence line : font.split(Component.literal(text), MAX_LINE_WIDTH)) {
            lines.add(new CaptionLine(line, dimmed, alpha));
            if (lines.size() >= MAX_LINES) {
                return;
            }
        }
    }

    private static int colorWithAlpha(int color, int alpha) {
        return (Math.max(0, Math.min(255, alpha)) << 24) | (color & 0x00FFFFFF);
    }

    private static void pruneRenderedEntries(long now) {
        if (now - lastPruneMillis < 250L) {
            return;
        }
        lastPruneMillis = now;
        LAST_RENDERED.entrySet().removeIf(entry -> now - entry.getValue() > RENDERED_ENTRY_TTL_MILLIS);
    }

    private record CaptionLine(FormattedCharSequence text, boolean dimmed, int alpha) {
    }
}

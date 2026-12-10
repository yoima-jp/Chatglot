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
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.Avatar;
import net.minecraft.world.entity.EntityAttachment;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.Vec3;

public final class VoiceCaptionRenderer {
    // Seven 200-pixel rows fit ordinary 15-second translations while keeping the world-space tag compact.
    private static final int MAX_LINES = 7;
    private static final int MAX_LINE_WIDTH = 200;
    private static final float NAME_TAG_GAP = 0.05F;
    private static final float FADE_MILLIS = 900.0F;
    // Wait briefly for the first name-tag submission before falling back to HUD, whose extraction runs earlier in the frame.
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
        if (!config.enabled || !config.voiceCaptionsEnabled || !showsAboveHead(config)) {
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
        if (!config.enabled || !config.voiceCaptionsEnabled || !showsAboveHead(config)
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
            attachment.y() + 0.5F + nameTagRise + NAME_TAG_GAP + textHeight,
            attachment.z()
        );
        poseStack.rotate(camera.orientation);
        poseStack.scale(
            EntityRenderer.NAMETAG_SCALE,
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

    public static boolean showsAboveHead(ChatglotConfig config) {
        return switch (config.voiceCaptionDisplay) {
            case "above_head", "above_head_only", "above_head_and_hud" -> true;
            default -> false;
        };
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

    public static boolean shouldRenderInHud(VoiceCaption caption, ChatglotConfig config, long now) {
        return switch (config.voiceCaptionDisplay) {
            // Every caption is listed on the HUD regardless of whether its speaker is rendered.
            case "hud_only", "above_head_and_hud" -> true;
            // The HUD never duplicates a caption whose speaker is drawn above the head.
            case "above_head_only" -> false;
            // above_head: only speakers without a world-space caption fall back to the HUD.
            default -> caption.entityId() == null
                || (now - caption.createdAtMillis() >= HUD_FALLBACK_MILLIS
                    && !wasRenderedRecently(caption.entityId(), now));
        };
    }

    private static List<CaptionLine> layout(Font font, VoiceCaptionRenderData data, long now) {
        List<CaptionLine> lines = new ArrayList<>(MAX_LINES);
        VoiceCaption caption = data.captions().stream()
            .filter(value -> isActive(value, now, data.durationMillis()))
            .findFirst()
            .orElse(null);
        if (caption == null) {
            return lines;
        }

        int alpha = alpha(caption, now, data.durationMillis());
        boolean translated = caption.translatedText() != null && !caption.translatedText().isBlank();
        boolean pending = caption.state() == VoiceCaption.State.TRANSLATING;
        String primary = pending || !translated ? caption.originalText() : caption.translatedText();
        int primaryRows = addWrapped(font, lines, primary, pending, alpha, MAX_LINES);
        if (primaryRows < MAX_LINES && data.showOriginal() && !pending && translated
            && !caption.originalText().equals(caption.translatedText())) {
            addWrapped(font, lines, caption.originalText(), true, alpha, MAX_LINES - primaryRows);
        }
        return lines;
    }

    private static int addWrapped(
        Font font,
        List<CaptionLine> lines,
        String text,
        boolean dimmed,
        int alpha,
        int rowLimit
    ) {
        if (text == null || text.isBlank() || rowLimit <= 0) {
            return 0;
        }
        List<WrappedLine> wrapped = wrapText(font, text);
        int rowCount = Math.min(wrapped.size(), rowLimit);
        for (int index = 0; index < rowCount; index++) {
            WrappedLine wrappedLine = wrapped.get(index);
            String line = wrappedLine.text();
            if (index == rowLimit - 1 && wrapped.size() > rowLimit) {
                line = appendEllipsis(font, line, wrappedLine.isLongWordFragment());
            }
            FormattedCharSequence formatted = Component.literal(line).getVisualOrderText();
            lines.add(new CaptionLine(formatted, dimmed, alpha));
        }
        return rowCount;
    }

    private static List<WrappedLine> wrapText(Font font, String text) {
        List<WrappedLine> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        boolean isLongWordFragment = false;
        boolean pendingSpace = false;
        // StringSplitter only treats spaces as word boundaries, so adjacent Latin/CJK text needs script-aware units.
        for (int offset = 0; offset < text.length();) {
            int codePoint = text.codePointAt(offset);
            offset += Character.charCount(codePoint);
            if (Character.isWhitespace(codePoint)) {
                pendingSpace = true;
                continue;
            }

            String character = new String(Character.toChars(codePoint));
            if (isPunctuation(codePoint)) {
                appendPunctuation(lines, line, character, pendingSpace);
                pendingSpace = false;
                continue;
            }

            if (isCjkCodePoint(codePoint) || !isWordCodePoint(codePoint)) {
                isLongWordFragment = appendUnit(
                    font, lines, line, isLongWordFragment, character, pendingSpace
                );
                pendingSpace = false;
                continue;
            }

            int wordEnd = wordEnd(text, offset);
            String word = text.substring(offset - Character.charCount(codePoint), wordEnd);
            isLongWordFragment = appendUnit(font, lines, line, isLongWordFragment, word, pendingSpace);
            offset = wordEnd;
            pendingSpace = false;
        }
        addLine(lines, line, isLongWordFragment);
        return lines;
    }

    private static int wordEnd(String text, int offset) {
        int end = offset;
        while (end < text.length()) {
            int codePoint = text.codePointAt(end);
            if (isWordCodePoint(codePoint) && !isCjkCodePoint(codePoint)) {
                end += Character.charCount(codePoint);
                continue;
            }
            if (isWordJoiner(codePoint)) {
                int next = end + Character.charCount(codePoint);
                if (next < text.length()) {
                    int nextCodePoint = text.codePointAt(next);
                    if (isWordCodePoint(nextCodePoint) && !isCjkCodePoint(nextCodePoint)) {
                        end = next;
                        continue;
                    }
                }
            }
            break;
        }
        return end;
    }

    private static boolean appendUnit(
        Font font,
        List<WrappedLine> lines,
        StringBuilder line,
        boolean isLongWordFragment,
        String unit,
        boolean pendingSpace
    ) {
        String separator = !line.isEmpty() && pendingSpace ? " " : "";
        if (font.width(line.toString() + separator + unit) <= MAX_LINE_WIDTH) {
            line.append(separator).append(unit);
            return false;
        }

        if (!line.isEmpty()) {
            addLine(lines, line, isLongWordFragment);
        }
        if (font.width(unit) <= MAX_LINE_WIDTH) {
            line.append(unit);
            return false;
        }

        // Minecraft's splitter only sees spaces as word boundaries, so keep mixed-script words intact here.
        List<String> pieces = new ArrayList<>();
        for (FormattedText piece : font.splitIgnoringLanguage(Component.literal(unit), MAX_LINE_WIDTH)) {
            // 26.4 removed FormattedText.getString(); each piece is a slice of unit, so this bound never truncates.
            String value = piece.getString(unit.length());
            if (!value.isBlank()) {
                pieces.add(value);
            }
        }
        for (int index = 0; index < pieces.size(); index++) {
            String piece = pieces.get(index);
            if (index == pieces.size() - 1) {
                line.append(piece);
                return true;
            } else {
                lines.add(new WrappedLine(piece, true));
            }
        }
        return false;
    }

    private static void appendPunctuation(
        List<WrappedLine> lines,
        StringBuilder line,
        String punctuation,
        boolean pendingSpace
    ) {
        if (!line.isEmpty()) {
            if (pendingSpace) {
                line.append(' ');
            }
            line.append(punctuation);
        } else if (!lines.isEmpty()) {
            int last = lines.size() - 1;
            WrappedLine previous = lines.get(last);
            lines.set(last, new WrappedLine(previous.text() + punctuation, previous.isLongWordFragment()));
        }
    }

    private static boolean isWordCodePoint(int codePoint) {
        return Character.isLetterOrDigit(codePoint) || switch (Character.getType(codePoint)) {
            case Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true;
            default -> false;
        };
    }

    private static boolean isWordJoiner(int codePoint) {
        return codePoint == '\'' || codePoint == '\u2019' || codePoint == '-'
            || codePoint == '\u2010' || codePoint == '\u2011';
    }

    private static boolean isCjkCodePoint(int codePoint) {
        return switch (Character.UnicodeScript.of(codePoint)) {
            case HAN, HIRAGANA, KATAKANA, HANGUL, BOPOMOFO -> true;
            default -> false;
        };
    }

    private static boolean isPunctuation(int codePoint) {
        return switch (Character.getType(codePoint)) {
            case Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION,
                Character.START_PUNCTUATION, Character.END_PUNCTUATION,
                Character.OTHER_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION,
                Character.FINAL_QUOTE_PUNCTUATION -> true;
            default -> false;
        };
    }

    private static void addLine(List<WrappedLine> lines, StringBuilder line, boolean isLongWordFragment) {
        String value = line.toString().stripTrailing();
        if (!value.isBlank()) {
            if (value.codePoints().allMatch(VoiceCaptionRenderer::isPunctuation)) {
                if (!lines.isEmpty()) {
                    WrappedLine previous = lines.getLast();
                    lines.set(lines.size() - 1,
                        new WrappedLine(previous.text() + value, previous.isLongWordFragment()));
                }
            } else {
                lines.add(new WrappedLine(value, isLongWordFragment));
            }
        }
        line.setLength(0);
    }

    private static String appendEllipsis(Font font, String line, boolean isLongWordFragment) {
        String truncated = line.stripTrailing();
        String original = truncated;
        if (truncated.isEmpty() || truncated.codePoints().allMatch(VoiceCaptionRenderer::isPunctuation)) {
            return truncated;
        }
        while (!truncated.isEmpty() && font.width(truncated + "…") > MAX_LINE_WIDTH) {
            int lastCodePoint = truncated.codePointBefore(truncated.length());
            int lastStart = truncated.length() - Character.charCount(lastCodePoint);
            if (isLongWordFragment || isCjkCodePoint(lastCodePoint) || isPunctuation(lastCodePoint)
                || !isWordCodePoint(lastCodePoint)) {
                truncated = truncated.substring(0, lastStart);
            } else {
                int wordStart = lastStart;
                while (wordStart > 0) {
                    int previous = truncated.codePointBefore(wordStart);
                    if ((isWordCodePoint(previous) && !isCjkCodePoint(previous)) || isWordJoiner(previous)) {
                        wordStart -= Character.charCount(previous);
                    } else {
                        break;
                    }
                }
                if (wordStart == 0) {
                    // A single word fills the row, so cut inside it; omitted text must still end with the marker.
                    truncated = truncated.substring(0, lastStart);
                    isLongWordFragment = true;
                    continue;
                }
                truncated = truncated.substring(0, wordStart).stripTrailing();
                isLongWordFragment = false;
            }
        }
        if (truncated.isEmpty()) {
            return font.width(original) <= MAX_LINE_WIDTH ? original : "";
        }
        return truncated + "…";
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

    private record WrappedLine(String text, boolean isLongWordFragment) {
    }
}

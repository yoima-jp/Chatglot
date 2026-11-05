package io.github.chatglot.fabric;

import io.github.chatglot.ChatglotRuntime;
import io.github.chatglot.client.ChatOutput;
import io.github.chatglot.client.TranslationErrorDisplayLimiter;
import io.github.chatglot.client.TranslationErrorMessages;
import io.github.chatglot.config.ChatglotConfig;
import io.github.chatglot.fabric.voice.VoiceCaptionRenderer;
import io.github.chatglot.voice.VoiceCaption;
import io.github.chatglot.voice.VoiceCaptionNotice;
import io.github.chatglot.voice.VoiceCaptionService;
import io.github.chatglot.voice.VoiceSpeaker;
import java.util.List;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.player.Player;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class VoiceCaptionController {
    private static final Logger LOGGER = LoggerFactory.getLogger("Chatglot/VoiceCaptions");
    private static final int MAX_VISIBLE_ROWS = 6;
    private static final int MAX_CAPTIONS = 24;

    private final TranslationErrorDisplayLimiter errorLimiter = new TranslationErrorDisplayLimiter();

    private VoiceCaptionController() {
    }

    public static void register() {
        VoiceCaptionController controller = new VoiceCaptionController();
        ClientTickEvents.END_CLIENT_TICK.register(controller::tick);
        HudElementRegistry.attachElementAfter(
            VanillaHudElements.CHAT,
            Identifier.fromNamespaceAndPath("chatglot", "voice_captions"),
            (graphics, deltaTracker) -> controller.render(graphics)
        );
    }

    private void tick(Minecraft client) {
        if (!ChatglotRuntime.isInitialized()) {
            return;
        }
        ChatglotRuntime runtime = ChatglotRuntime.get();
        ChatglotConfig config = runtime.configManager().get();
        VoiceCaptionService captions = runtime.voiceCaptionService();
        captions.configure(config, io.github.chatglot.translation.LanguageUtil.resolveConfiguredTargetLanguage(config.targetLanguage));
        captions.setWorld(client.level, client.level != null && client.player != null);
        showNotices(captions.drainNotices());
    }

    private void showNotices(List<VoiceCaptionNotice> notices) {
        for (VoiceCaptionNotice notice : notices) {
            switch (notice.kind()) {
                case LOCAL_ENGINE_UNAVAILABLE -> ChatOutput.postInfo(Component.translatable("chatglot.voice.unavailable.local").getString());
                case SVC_API_UNSUPPORTED -> ChatOutput.postError(Component.translatable("chatglot.voice.unavailable.svc").getString());
                case RECOGNITION_FAILED, TRANSLATION_FAILED -> showFailure(notice);
                case RECORDING_LIMIT_REACHED -> ChatOutput.post(Component.translatable("chatglot.voice.record.limit").withStyle(ChatFormatting.YELLOW));
                case RECORDING_FAILED -> ChatOutput.post(Component.translatable("chatglot.voice.record.failed").withStyle(ChatFormatting.RED));
            }
        }
    }

    private void showFailure(VoiceCaptionNotice notice) {
        var failure = notice.failure();
        if (failure == null) {
            return;
        }
        if (errorLimiter.shouldDisplay(
            notice.providerId(), failure.kind(), true, failure.suppressedByBreaker(), failure.breakerTriggered()
        )) {
            ChatOutput.post(TranslationErrorMessages.chat(failure, notice.providerId()));
        }
    }

    private void render(GuiGraphicsExtractor graphics) {
        if (!ChatglotRuntime.isInitialized()) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        if (client.level == null || client.player == null || client.gui.screen() != null) {
            return;
        }
        if (client.gui.hud.isHidden()) {
            return;
        }
        ChatglotConfig config = ChatglotRuntime.get().configManager().get();
        if (!config.enabled || !config.voiceCaptionsEnabled) {
            return;
        }
        VoiceCaptionService service = ChatglotRuntime.get().voiceCaptionService();
        int y = 8;
        int rows = 0;
        int maxWidth = Math.max(1, graphics.guiWidth() - 16);
        long now = System.currentTimeMillis();
        long durationMillis = config.voiceCaptionDurationSeconds * 1_000L;

        if (service.isRecording()) {
            graphics.text(client.font, Component.translatable("chatglot.voice.record.indicator"), 8, y,
                colorWithAlpha(0xFFFF5555, 255), true);
            y += client.font.lineHeight + 2;
            rows++;
        }

        for (VoiceCaption caption : service.captions().recent(MAX_CAPTIONS)) {
            if (!VoiceCaptionRenderer.isActive(caption, now, durationMillis)) {
                continue;
            }
            if (VoiceCaptionRenderer.isAboveHead(config) && caption.entityId() != null
                && VoiceCaptionRenderer.wasRenderedRecently(caption.entityId(), now)) {
                continue;
            }
            int alpha = VoiceCaptionRenderer.alpha(caption, now, durationMillis);
            String label = caption.speakerLabel();
            if (VoiceSpeaker.UNKNOWN_LABEL.equals(label)) {
                label = Component.translatable("chatglot.voice.speaker.unknown").getString();
            }
            if (caption.entityId() != null) {
                Player player = client.level.getPlayerByUUID(caption.entityId());
                if (player != null) {
                    label = player.getName().getString();
                }
            }
            String body = caption.state() == VoiceCaption.State.TRANSLATING
                || caption.translatedText() == null
                || caption.translatedText().isBlank()
                ? caption.originalText()
                : caption.translatedText();
            int textColor = caption.state() == VoiceCaption.State.TRANSLATING ? 0xFFAAAAAA : 0xFFFFFFFF;
            List<FormattedCharSequence> mainLines = client.font.split(
                Component.literal(label + ": " + body), maxWidth
            );
            if (rows + mainLines.size() > MAX_VISIBLE_ROWS) {
                break;
            }
            for (FormattedCharSequence line : mainLines) {
                graphics.text(client.font, line, 8, y, colorWithAlpha(textColor, alpha), true);
                y += client.font.lineHeight;
                rows++;
            }
            if (config.voiceShowOriginal && caption.translatedText() != null
                && !caption.translatedText().isBlank() && !caption.originalText().equals(caption.translatedText())) {
                List<FormattedCharSequence> originalLines = client.font.split(
                    Component.literal("  " + caption.originalText()), maxWidth
                );
                if (rows + originalLines.size() > MAX_VISIBLE_ROWS) {
                    break;
                }
                for (FormattedCharSequence line : originalLines) {
                    graphics.text(client.font, line, 8, y, colorWithAlpha(0xFFAAAAAA, alpha), true);
                    y += client.font.lineHeight;
                    rows++;
                }
            }
            y += 2;
            if (rows >= MAX_VISIBLE_ROWS) {
                break;
            }
        }
    }

    private static int colorWithAlpha(int color, int alpha) {
        return (Math.max(0, Math.min(255, alpha)) << 24) | (color & 0x00FFFFFF);
    }
}

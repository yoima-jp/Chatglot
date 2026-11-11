package io.github.chatglot.fabric.command;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import io.github.chatglot.ChatglotRuntime;
import io.github.chatglot.ChatglotConstants;
import io.github.chatglot.client.ChatOutput;
import io.github.chatglot.client.ChatTranslationActions;
import io.github.chatglot.client.TranslationErrorMessages;
import io.github.chatglot.config.ChatglotConfig;
import io.github.chatglot.moddeck.ChatglotModDeckConfig;
import io.github.chatglot.translation.LanguageUtil;
import io.github.chatglot.translation.TranslationException;
import io.github.chatglot.voice.local.LocalSpeechModelCatalog;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.loader.api.FabricLoader;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ChatglotClientCommands {
    private static final Logger LOGGER = LoggerFactory.getLogger("Chatglot/Commands");
    private static final String DIAGNOSTIC_TEXT = "Hello";

    private ChatglotClientCommands() {
    }

    public static void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
            dispatcher.register(
                ClientCommands.literal("chatglot")
                    .then(
                        ClientCommands.literal("translate")
                            .then(
                                ClientCommands.argument("id", IntegerArgumentType.integer(1))
                                    .executes(context -> translateById(context.getSource(), IntegerArgumentType.getInteger(context, "id")))
                            )
                    )
                    .then(ClientCommands.literal("config").executes(context -> openConfig(context.getSource())))
                    .then(ClientCommands.literal("diagnose").executes(context -> diagnose(context.getSource())))
                    .then(ClientCommands.literal("voice")
                        .then(ClientCommands.literal("status")
                            .executes(context -> voiceStatus(context.getSource())))
                        .then(ClientCommands.literal("record")
                            .then(ClientCommands.literal("on")
                                .executes(context -> setVoiceRecording(context.getSource(), true)))
                            .then(ClientCommands.literal("off")
                                .executes(context -> setVoiceRecording(context.getSource(), false))))
                        .then(ClientCommands.literal("model")
                            .then(ClientCommands.literal("list")
                                .executes(context -> listVoiceModels(context.getSource())))
                            .then(ClientCommands.literal("install")
                                .then(ClientCommands.argument("id", StringArgumentType.word())
                                    .executes(context -> installVoiceModel(context.getSource(),
                                        StringArgumentType.getString(context, "id")))))
                            .then(ClientCommands.literal("delete")
                                .then(ClientCommands.argument("id", StringArgumentType.word())
                                    .executes(context -> deleteVoiceModel(context.getSource(),
                                        StringArgumentType.getString(context, "id")))))))
                    .then(ClientCommands.literal("cache")
                        .then(ClientCommands.literal("clear").executes(context -> clearCache(context.getSource()))))
                    .then(ClientCommands.literal("save").executes(context -> saveConfig(context.getSource())))
            )
        );
    }

    private static int translateById(FabricClientCommandSource source, int id) {
        ChatglotRuntime runtime = ChatglotRuntime.get();
        return runtime.requestStore().find(id)
            .map(found -> {
                playTranslateClickSound();
                ChatTranslationActions.translateAndPublish(
                    found.originalText(),
                    found.originalMessage(),
                    "",
                    false,
                    found.signature()
                );
                return 1;
            })
            .orElseGet(() -> {
                source.sendFeedback(Component.translatable("chatglot.command.translate.not_found").withStyle(ChatFormatting.RED));
                return 0;
            });
    }

    private static void playTranslateClickSound() {
        Minecraft client = Minecraft.getInstance();
        if (client.player == null) {
            return;
        }
        // LocalPlayer#playSound accepts a SoundEvent directly; avoid the inherited Entity overload
        // that the compiler cannot resolve due to a missing transitive Fluid API interface.
        client.player.playSound(SoundEvents.EXPERIENCE_ORB_PICKUP, 0.5F, 1.0F);
    }

    private static int openConfig(FabricClientCommandSource source) {
        Minecraft client = Minecraft.getInstance();
        client.execute(() -> {
            ChatglotModDeckConfig.refreshRegistration();
            client.gui.setScreen(
                com.yoima.moddeck.api.ModDeckApi.createConfigScreen(ChatglotConstants.MOD_ID, client.gui.screen()));
        });
        source.sendFeedback(Component.translatable("chatglot.command.config.opened").withStyle(ChatFormatting.GRAY));
        return 1;
    }

    private static int diagnose(FabricClientCommandSource source) {
        ChatglotRuntime runtime = ChatglotRuntime.get();
        ChatglotConfig config = runtime.configManager().get();
        config.sanitize();
        Minecraft client = Minecraft.getInstance();
        if (!config.enabled) {
            ChatOutput.post(TranslationErrorMessages.chat(
                TranslationException.classified(
                    TranslationException.Kind.DISABLED,
                    "Chatglot is disabled in config.",
                    null
                ),
                config.provider
            ));
            return 1;
        }
        ChatOutput.post(Component.translatable(
            "chatglot.command.diagnose.sending",
            DIAGNOSTIC_TEXT,
            TranslationErrorMessages.providerName(config.provider)
        ).withStyle(ChatFormatting.GRAY));

        if ("translategemma_local".equalsIgnoreCase(config.provider)) {
            runtime.localBackendManager().checkStatusAsync(config.copy()).whenComplete((status, error) ->
                client.execute(() -> {
                    if (error != null) {
                        LOGGER.warn("Could not check local backend before translation diagnostics", unwrap(error));
                        ChatOutput.post(Component.translatable("chatglot.command.diagnose.backend_unknown")
                            .withStyle(ChatFormatting.GRAY));
                    } else {
                        String key = status.healthy()
                            ? "chatglot.command.diagnose.backend_healthy"
                            : "chatglot.command.diagnose.backend_unavailable";
                        ChatOutput.post(Component.translatable(key).withStyle(
                            status.healthy() ? ChatFormatting.GREEN : ChatFormatting.YELLOW
                        ));
                    }
                    client.execute(() -> startDiagnosis(runtime, client, config));
                })
            );
        } else {
            client.execute(() -> startDiagnosis(runtime, client, config));
        }
        return 1;
    }

    private static int voiceStatus(FabricClientCommandSource source) {
        ChatglotRuntime runtime = ChatglotRuntime.get();
        ChatglotConfig config = runtime.configManager().get();
        config.sanitize();
        boolean voiceChatDetected = FabricLoader.getInstance().isModLoaded("voicechat");
        var status = runtime.voiceCaptionService().diagnostics(config, voiceChatDetected);
        Component yes = Component.translatable("chatglot.command.voice.status.yes");
        Component no = Component.translatable("chatglot.command.voice.status.no");

        ChatOutput.post(Component.translatable(
            "chatglot.command.voice.status.feature", status.enabled() ? yes : no
        ));
        ChatOutput.post(Component.translatable(
            "chatglot.command.voice.status.svc",
            status.voiceChatDetected() ? yes : no,
            status.voiceChatApiCompatible() ? yes : no,
            status.voiceChatConnected() ? yes : no
        ));
        Component provider = Component.translatable("chatglot.config.voice.provider." + status.recognitionProvider());
        if ("local".equals(status.recognitionProvider())) {
            String modelName = LocalSpeechModelCatalog.find(status.localModelId())
                .map(LocalSpeechModelCatalog.Model::displayName)
                .orElseGet(() -> status.localModelId().isBlank()
                    ? Component.translatable("chatglot.config.voice.local_model.none").getString()
                    : status.localModelId());
            ChatOutput.post(Component.translatable(
                "chatglot.command.voice.status.recognition.local",
                provider,
                modelName,
                status.localModelInstalled() ? yes : no,
                localEngineStatus(status.localSpeechStatus())
            ));
            ChatOutput.post(Component.translatable(
                "chatglot.command.voice.status.recognition.slots",
                status.localLoadedSlots(),
                status.localMaxSlots()
            ));
        } else {
            ChatOutput.post(Component.translatable(
                "chatglot.command.voice.status.recognition.api",
                provider,
                redactBaseUrl(status.apiBaseUrl()),
                status.apiModel()
            ));
        }
        ChatOutput.post(Component.translatable(
            "chatglot.command.voice.status.translation",
            TranslationErrorMessages.providerName(status.translationProvider())
        ));
        ChatOutput.post(Component.translatable(
            "chatglot.command.voice.status.gate",
            status.gateAccepted(),
            status.gateRejected(),
            status.mutedFrames(),
            status.outOfRangeFrames()
        ));
        ChatOutput.post(Component.translatable(
            "chatglot.command.voice.status.processing",
            status.recognized(),
            status.translated(),
            status.frameDropped()
        ));
        ChatOutput.post(Component.translatable(
            "chatglot.command.voice.status.drops",
            status.utteranceDropped(),
            status.recognitionQueueFull(),
            status.staleBeforeRecognition(),
            status.staleBeforeTranslation(),
            status.translationQueueFull(),
            status.engineRejected(),
            status.supersededByNewer()
        ));
        ChatOutput.post(Component.translatable(
            "chatglot.command.voice.status.rate_limited",
            status.rateLimited()
        ));
        return 1;
    }

    private static Component localEngineStatus(io.github.chatglot.voice.VoiceCaptionService.LocalSpeechStatus status) {
        return switch (status.state()) {
            case NOT_SELECTED -> Component.translatable("chatglot.command.voice.model.status.not_selected");
            case NOT_INSTALLED -> Component.translatable("chatglot.command.voice.model.status.not_installed");
            case DOWNLOADING -> Component.translatable(
                "chatglot.command.voice.model.status.downloading", status.progressPercent()
            );
            case INSTALLED -> Component.translatable("chatglot.command.voice.model.status.installed");
            case LOADING -> Component.translatable("chatglot.command.voice.model.status.loading");
            case READY -> Component.translatable("chatglot.command.voice.model.status.ready");
            case UNAVAILABLE -> Component.translatable("chatglot.command.voice.model.status.unavailable", status.reason());
        };
    }

    private static String redactBaseUrl(String baseUrl) {
        try {
            URI uri = URI.create(baseUrl);
            if (uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null) {
                return baseUrl;
            }
            return new URI(uri.getScheme(), null, uri.getHost(), uri.getPort(), uri.getPath(), null, null).toString();
        } catch (IllegalArgumentException | URISyntaxException invalidUrl) {
            return "[invalid URL]";
        }
    }

    private static void startDiagnosis(ChatglotRuntime runtime, Minecraft client, ChatglotConfig config) {
        // Do not send to a provider that changed while the local health check was running.
        if (runtime.configManager().get() != config) {
            ChatOutput.post(Component.translatable("chatglot.command.diagnose.settings_changed")
                .withStyle(ChatFormatting.YELLOW));
            return;
        }

        String targetLanguage = LanguageUtil.resolveConfiguredTargetLanguage(config.targetLanguage);
        long startedAt = System.nanoTime();
        try {
            runtime.translationService().translateWithoutCache(DIAGNOSTIC_TEXT, targetLanguage, "", false)
                .whenComplete((result, error) -> {
                    long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000L;
                    client.execute(() -> {
                        if (error != null || result == null) {
                            Throwable failure = error == null
                                ? new IllegalStateException("Diagnostic translation returned no result")
                                : unwrap(error);
                            reportDiagnosticFailure(config, failure);
                            return;
                        }
                        ChatOutput.post(Component.translatable(
                            "chatglot.command.diagnose.success",
                            TranslationErrorMessages.providerName(config.provider),
                            elapsedMillis,
                            result.translatedText()
                        ).withStyle(ChatFormatting.GREEN));
                    });
                });
        } catch (RuntimeException error) {
            reportDiagnosticFailure(config, error);
        }
    }

    private static void reportDiagnosticFailure(ChatglotConfig config, Throwable error) {
        Throwable failure = unwrap(error);
        LOGGER.warn("Translation diagnostic failed", failure);
        ChatOutput.post(TranslationErrorMessages.chat(failure, config.provider));
        ChatOutput.post(Component.empty().append(TranslationErrorMessages.diagnosticDetails(failure))
            .withStyle(ChatFormatting.GRAY));
    }

    private static Throwable unwrap(Throwable error) {
        while (error instanceof CompletionException && error.getCause() != null) {
            error = error.getCause();
        }
        return error;
    }

    private static int saveConfig(FabricClientCommandSource source) {
        ChatglotRuntime runtime = ChatglotRuntime.get();
        runtime.configManager().save();
        runtime.translationCache().setMaxEntries(runtime.configManager().get().translationCacheMaxEntries);
        source.sendFeedback(Component.translatable("chatglot.command.config.saved").withStyle(ChatFormatting.GRAY));
        ChatOutput.postInfo("Config saved.");
        return 1;
    }

    private static int clearCache(FabricClientCommandSource source) {
        ChatglotRuntime.get().translationCache().clear();
        source.sendFeedback(Component.translatable("chatglot.command.cache.cleared").withStyle(ChatFormatting.GRAY));
        return 1;
    }

    private static int setVoiceRecording(FabricClientCommandSource source, boolean enabled) {
        ChatglotRuntime runtime = ChatglotRuntime.get();
        var service = runtime.voiceCaptionService();
        if (!enabled) {
            service.stopRecording();
            source.sendFeedback(Component.translatable("chatglot.voice.record.disabled").withStyle(ChatFormatting.GRAY));
            return 1;
        }
        Minecraft client = Minecraft.getInstance();
        if (client.level == null || client.player == null) {
            source.sendFeedback(Component.translatable("chatglot.voice.record.world_required").withStyle(ChatFormatting.YELLOW));
            return 0;
        }
        try {
            java.nio.file.Path folder = service.startRecording();
            source.sendFeedback(Component.translatable(
                "chatglot.voice.record.enabled", folder.toAbsolutePath().toString()
            ).withStyle(ChatFormatting.RED));
            return 1;
        } catch (java.io.IOException error) {
            LOGGER.warn("Could not enable voice recording", error);
            source.sendFeedback(Component.translatable(
                "chatglot.voice.record.error", error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage()
            ).withStyle(ChatFormatting.RED));
            return 0;
        }
    }

    private static int listVoiceModels(FabricClientCommandSource source) {
        var service = ChatglotRuntime.get().voiceCaptionService();
        for (LocalSpeechModelCatalog.Model model : LocalSpeechModelCatalog.models()) {
            var status = service.localSpeechModelStatus(model.id());
            Component statusText = status.state() == io.github.chatglot.voice.VoiceCaptionService.LocalModelState.UNAVAILABLE
                ? Component.translatable("chatglot.command.voice.model.status.unavailable", status.reason())
                : status.state() == io.github.chatglot.voice.VoiceCaptionService.LocalModelState.DOWNLOADING
                    ? Component.translatable("chatglot.command.voice.model.status.downloading", status.progressPercent())
                    : Component.translatable("chatglot.command.voice.model.status." + status.state().name().toLowerCase(Locale.ROOT));
            source.sendFeedback(Component.translatable(
                "chatglot.command.voice.model.list_entry",
                model.displayName(),
                model.id(),
                formatVoiceModelSize(model.approximateDownloadBytes()),
                Component.translatable("chatglot.config.voice.local_model.languages." + model.id()).getString(),
                model.license(),
                statusText
            ));
        }
        return 1;
    }

    private static int installVoiceModel(FabricClientCommandSource source, String modelId) {
        LocalSpeechModelCatalog.Model model = LocalSpeechModelCatalog.find(modelId).orElse(null);
        if (model == null) {
            source.sendFeedback(Component.translatable("chatglot.command.voice.model.unknown", modelId)
                .withStyle(ChatFormatting.RED));
            return 0;
        }
        ChatglotRuntime runtime = ChatglotRuntime.get();
        Minecraft client = Minecraft.getInstance();
        source.sendFeedback(Component.translatable(
            "chatglot.command.voice.model.install_started",
            model.displayName(),
            formatVoiceModelSize(model.approximateDownloadBytes())
        ).withStyle(ChatFormatting.GRAY));
        Thread worker = new Thread(() -> {
            AtomicInteger lastReportedPercent = new AtomicInteger(-10);
            try {
                runtime.voiceCaptionService().installLocalSpeechModel(modelId, progress -> {
                    int percent = runtime.voiceCaptionService().localSpeechModelStatus(modelId).progressPercent();
                    int step = percent / 10 * 10;
                    if (step >= lastReportedPercent.get() + 10 && lastReportedPercent.getAndSet(step) < step) {
                        client.execute(() -> ChatOutput.post(Component.translatable(
                            "chatglot.command.voice.model.install_progress", model.displayName(), step
                        ).withStyle(ChatFormatting.GRAY)));
                    }
                }, () -> Thread.currentThread().isInterrupted());
                client.execute(() -> ChatOutput.post(Component.translatable(
                    "chatglot.command.voice.model.install_complete", model.displayName()
                ).withStyle(ChatFormatting.GREEN)));
            } catch (CancellationException cancelled) {
                client.execute(() -> ChatOutput.post(Component.translatable(
                    "chatglot.command.voice.model.install_cancelled", model.displayName()
                ).withStyle(ChatFormatting.YELLOW)));
            } catch (Exception error) {
                LOGGER.warn("Failed to install local voice model {}: {}", modelId, error.getMessage());
                client.execute(() -> ChatOutput.post(Component.translatable(
                    "chatglot.command.voice.model.install_failed", model.displayName(), error.getMessage()
                ).withStyle(ChatFormatting.RED)));
            }
        }, "chatglot-voice-model-install-command");
        worker.setDaemon(true);
        worker.start();
        return 1;
    }

    private static int deleteVoiceModel(FabricClientCommandSource source, String modelId) {
        LocalSpeechModelCatalog.Model model = LocalSpeechModelCatalog.find(modelId).orElse(null);
        if (model == null) {
            source.sendFeedback(Component.translatable("chatglot.command.voice.model.unknown", modelId)
                .withStyle(ChatFormatting.RED));
            return 0;
        }
        ChatglotRuntime runtime = ChatglotRuntime.get();
        Minecraft client = Minecraft.getInstance();
        source.sendFeedback(Component.translatable("chatglot.command.voice.model.delete_started", model.displayName())
            .withStyle(ChatFormatting.GRAY));
        Thread worker = new Thread(() -> {
            try {
                runtime.voiceCaptionService().deleteLocalSpeechModel(modelId);
                client.execute(() -> ChatOutput.post(Component.translatable(
                    "chatglot.command.voice.model.delete_complete", model.displayName()
                ).withStyle(ChatFormatting.GREEN)));
            } catch (Exception error) {
                LOGGER.warn("Failed to delete local voice model {}: {}", modelId, error.getMessage());
                client.execute(() -> ChatOutput.post(Component.translatable(
                    "chatglot.command.voice.model.delete_failed", model.displayName(), error.getMessage()
                ).withStyle(ChatFormatting.RED)));
            }
        }, "chatglot-voice-model-delete-command");
        worker.setDaemon(true);
        worker.start();
        return 1;
    }

    private static String formatVoiceModelSize(long bytes) {
        long mib = Math.max(1, Math.round(bytes / (1024.0 * 1024.0)));
        return mib + " MiB";
    }
}

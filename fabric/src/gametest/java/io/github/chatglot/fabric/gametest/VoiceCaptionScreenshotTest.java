package io.github.chatglot.fabric.gametest;

import com.mojang.authlib.GameProfile;
import com.yoima.moddeck.api.ModDeckApi;
import com.yoima.moddeck.api.ConfigDefinition;
import io.github.chatglot.ChatglotRuntime;
import io.github.chatglot.config.ChatglotConfig;
import io.github.chatglot.moddeck.ChatglotModDeckConfig;
import io.github.chatglot.fabric.voice.VoiceCaptionRenderer;
import io.github.chatglot.translation.LanguageUtil;
import io.github.chatglot.voice.VoiceCaption;
import io.github.chatglot.voice.VoiceSpeaker;
import io.github.chatglot.voice.VoiceUtterance;
import io.github.chatglot.voice.local.LocalSpeechModelCatalog;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@SuppressWarnings("UnstableApiUsage")
public final class VoiceCaptionScreenshotTest {
    private static final Logger LOGGER = LoggerFactory.getLogger("Chatglot/VoiceGameTest");
    private static final String MODEL_ID = "whisper-base";
    private static final UUID SCREENSHOT_PLAYER_ID = UUID.fromString("3585d37f-7db5-4e87-bae8-d261979a97fa");

    private VoiceCaptionScreenshotTest() {
    }

    public static void runInCurrentWorld(ClientGameTestContext context) {
        VoiceGameTestProbe.resetPlaybackObservations();
        context.runOnClient(client -> client.gui.setScreen(null));
        context.waitTicks(2);
        context.getInput().resizeWindow(1600, 900);
        context.waitTicks(2);

        Path audioFile = configuredFile("chatglot.voice.gametest.audio");
        boolean svcLoaded = FabricLoader.getInstance().isModLoaded("voicechat");
        boolean modelInstalled = installModelFromSystemProperty();
        configureCaptions(context);

        context.getInput().lookAt(0, 0);
        context.waitTicks(5);
        waitForLocalModel(context, modelInstalled);
        context.runOnClient(client -> client.gui.hud.getChat().clearMessages(false));

        if (svcLoaded) {
            try {
                bindSvcTestClient(context);
                verifySimpleVoiceChat(context, audioFile, modelInstalled);
            } catch (RuntimeException | Error failure) {
                LOGGER.error("VOICE_E2E_SVC_FAILURE: SVC verification stopped before completion.", failure);
                throw failure;
            }
        } else {
            LOGGER.info("VOICE_E2E_SVC_SKIP: Simple Voice Chat is absent; dev runtime linkage and entrypoint absence are covered by this run.");
        }

        createRenderingScreenshots(context);
        createSettingsScreenshot(context);
    }

    private static boolean installModelFromSystemProperty() {
        String configured = System.getProperty("chatglot.voice.gametest.model-dir", "").trim();
        Path destination = FabricLoader.getInstance().getGameDir()
            .resolve("chatglot/voice-models")
            .resolve(MODEL_ID)
            .toAbsolutePath()
            .normalize();
        if (!configured.isEmpty()) {
            Path source = Path.of(configured).toAbsolutePath().normalize();
            if (!containsModelFiles(source)) {
                Path nested = source.resolve(MODEL_ID);
                if (containsModelFiles(nested)) {
                    source = nested;
                }
            }
            if (containsModelFiles(source) && !source.equals(destination)) {
                try {
                    Files.createDirectories(destination);
                    try (var entries = Files.list(source)) {
                        for (Path entry : entries.filter(Files::isRegularFile).toList()) {
                            Files.copy(entry, destination.resolve(entry.getFileName()), StandardCopyOption.REPLACE_EXISTING);
                        }
                    }
                } catch (IOException failure) {
                    LOGGER.warn("VOICE_E2E_MODEL_SKIP: Could not stage the supplied model directory: {}", failure.getMessage());
                    return false;
                }
            }
        }

        if (containsModelFiles(destination)) {
            LOGGER.info("VOICE_E2E_MODEL_READY: {}", destination);
            return true;
        }
        LOGGER.info("VOICE_E2E_MODEL_SKIP: whisper-base is not installed. Set -Dchatglot.voice.gametest.model-dir to its model directory to enable speech recognition.");
        return false;
    }

    private static boolean containsModelFiles(Path directory) {
        if (directory == null || !Files.isDirectory(directory)) {
            return false;
        }
        LocalSpeechModelCatalog.Model model = LocalSpeechModelCatalog.find(MODEL_ID).orElseThrow();
        return model.files().stream().allMatch(file -> Files.isRegularFile(directory.resolve(file.fileName())));
    }

    private static void bindSvcTestClient(ClientGameTestContext context) {
        context.runOnClient(client -> {
            try {
                Class<?> plugin = Class.forName("io.github.chatglot.fabric.gametest.VoiceGameTestVoicechatPlugin");
                plugin.getMethod("bindClient", net.minecraft.client.Minecraft.class).invoke(null, client);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Could not bind the SVC test fixture to the game client.", failure);
            }
        });
    }

    private static void configureCaptions(ClientGameTestContext context) {
        context.runOnClient(client -> {
            ChatglotRuntime runtime = ChatglotRuntime.get();
            ChatglotConfig config = runtime.configManager().get();
            config.enabled = true;
            config.voiceCaptionsEnabled = true;
            config.voiceRecognitionProvider = "local";
            config.voiceLocalModelId = MODEL_ID;
            config.voiceSpeechLanguage = "en";
            config.voiceTranslate = false;
            config.voiceShowOriginal = true;
            config.voiceCaptionDisplay = "above_head";
            config.voiceCaptionDurationSeconds = 20;
            runtime.configManager().save();
            runtime.voiceCaptionService().configure(
                config,
                LanguageUtil.resolveConfiguredTargetLanguage(config.targetLanguage)
            );
            runtime.voiceCaptionService().setWorldPresent(true);
        });
    }

    private static void waitForLocalModel(ClientGameTestContext context, boolean modelInstalled) {
        if (!modelInstalled) {
            return;
        }
        var service = ChatglotRuntime.get().voiceCaptionService();
        try {
            context.waitFor(client -> service.isReady(), 1800);
        } catch (AssertionError failure) {
            throw new AssertionError("The supplied whisper-base model did not become ready: "
                + service.localSpeechModelStatus(MODEL_ID), failure);
        }
        LOGGER.info("VOICE_E2E_MODEL_ACTIVE: local whisper-base recognizer is ready.");
    }

    private static void verifySimpleVoiceChat(
        ClientGameTestContext context,
        Path audioFile,
        boolean modelInstalled
    ) {
        try {
            context.waitFor(client -> VoiceGameTestProbe.pluginInitialized(), 200);
        } catch (AssertionError failure) {
            throw new AssertionError("Simple Voice Chat is loaded but the gametest voicechat entrypoint did not initialize.", failure);
        }
        if (!VoiceGameTestProbe.pluginInitialized()) {
            throw new AssertionError("The gametest voicechat entrypoint did not initialize.");
        }
        LOGGER.info("VOICE_E2E_SVC_PLUGIN: entrypoint initialized; serverApi={}, serverStarted={}",
            VoiceGameTestProbe.serverApiInitialized(), VoiceGameTestProbe.serverStartedFlag());

        if (!modelInstalled) {
            LOGGER.info("VOICE_E2E_RECOGNITION_SKIP: SVC network playback will be attempted, but no local model is installed.");
        }
        if (audioFile == null || !Files.isRegularFile(audioFile)) {
            LOGGER.info("VOICE_E2E_SVC_SKIP: generated speech WAV is unavailable at {}.", audioFile);
            return;
        }

        int initialFrames = VoiceGameTestProbe.entityAudioFrameCount();
        boolean connected = waitForSvcConnection(context);
        if (VoiceGameTestProbe.clientConnected() && !VoiceGameTestProbe.clientReceiveEnabled()) {
            throw new AssertionError("The SVC client connected but remained disabled for incoming sound packets.");
        }
        boolean streamRequested = connected && VoiceGameTestProbe.requestPlayback(audioFile);
        LOGGER.info("VOICE_E2E_SVC_PLAYBACK_REQUEST: connected={}, accepted={}, playback={}",
            connected, streamRequested, VoiceGameTestProbe.playbackStatus());
        if (streamRequested) {
            try {
                context.waitFor(client -> VoiceGameTestProbe.entityAudioFrameCount() > initialFrames
                    || VoiceGameTestProbe.playbackStatus().startsWith("playback_failed")
                    || "entity_channel_unavailable".equals(VoiceGameTestProbe.playbackStatus()), 500);
            } catch (AssertionError ignored) {
                // A local SVC client can be loaded while its singleplayer UDP connection is unavailable.
            }
        }

        int receivedFrames = VoiceGameTestProbe.entityAudioFrameCount() - initialFrames;
        LOGGER.info("VOICE_E2E_SVC_PLAYBACK_RESULT: frames={}, playback={}",
            receivedFrames, VoiceGameTestProbe.playbackStatus());
        if (receivedFrames > 0) {
            LOGGER.info("VOICE_E2E_SVC_RECEIVE: ClientReceiveSoundEvent.EntitySound received {} decoded frames; playback={}",
                receivedFrames, VoiceGameTestProbe.playbackStatus());
            if (modelInstalled) {
                UUID speakerId = VoiceGameTestProbe.receivedEntityId();
                if (speakerId == null) {
                    throw new AssertionError("SVC delivered entity audio without an entity UUID.");
                }
                awaitPlausibleCaption(context, speakerId, "real SVC entity-channel audio");
                verifyMutedEntityVolume(context, audioFile, speakerId);
            }
            return;
        }

        String reason = "clientConnected=" + VoiceGameTestProbe.clientConnected()
            + ", serverPlayerConnected=" + VoiceGameTestProbe.serverPlayerConnectedFlag()
            + ", playback=" + VoiceGameTestProbe.playbackStatus();
        if (!connected || !streamRequested) {
            LOGGER.warn("VOICE_E2E_SVC_UDP_UNAVAILABLE: after waiting for the integrated server/client voice connection, {}. Falling back to VoiceCaptionService.submitFrame.", reason);
        } else {
            LOGGER.warn("VOICE_E2E_SVC_UDP_UNAVAILABLE: the server AudioPlayer started but ClientReceiveSoundEvent.EntitySound received no frames ({}). Falling back to VoiceCaptionService.submitFrame.", reason);
        }
        feedAudioDirectly(context, audioFile);
        if (connected && VoiceGameTestProbe.clientReceiveEnabled()) {
            throw new AssertionError("The SVC client had receive enabled, but playback completed without a decoded "
                + "ClientReceiveSoundEvent.EntitySound frame; " + reason);
        }
        if (modelInstalled) {
            UUID localPlayerId = context.computeOnClient(client -> client.player.getUUID());
            awaitPlausibleCaption(context, localPlayerId, "direct VoiceCaptionService fallback");
        } else {
            LOGGER.info("VOICE_E2E_DIRECT_RECOGNITION_SKIP: fallback frames were submitted without a local model, so no transcript can be produced.");
        }
    }

    private static boolean waitForSvcConnection(ClientGameTestContext context) {
        try {
            context.waitFor(client -> VoiceGameTestProbe.serverApiInitialized()
                && VoiceGameTestProbe.serverStartedFlag()
                && VoiceGameTestProbe.serverPlayerConnectedFlag()
                && VoiceGameTestProbe.clientConnected()
                && VoiceGameTestProbe.clientReceiveEnabled(), 400);
            LOGGER.info("VOICE_E2E_SVC_CONNECTED: integrated server and client voice connection are active; receiveEnabled={}",
                VoiceGameTestProbe.clientReceiveEnabled());
            return true;
        } catch (AssertionError failure) {
            LOGGER.warn("VOICE_E2E_SVC_CONNECT_TIMEOUT: serverApi={}, serverStarted={}, serverPlayerConnected={}, clientConnected={}, clientReceiveEnabled={}",
                VoiceGameTestProbe.serverApiInitialized(), VoiceGameTestProbe.serverStartedFlag(),
                VoiceGameTestProbe.serverPlayerConnectedFlag(), VoiceGameTestProbe.clientConnected(),
                VoiceGameTestProbe.clientReceiveEnabled());
            return false;
        }
    }

    private static void feedAudioDirectly(ClientGameTestContext context, Path audioFile) {
        short[] samples = readWavAs48KhzMono(audioFile);
        ChatglotRuntime runtime = ChatglotRuntime.get();
        ChatglotConfig config = runtime.configManager().get();
        UUID localPlayerId = context.computeOnClient(client -> client.player.getUUID());
        runtime.voiceCaptionService().setWorldPresent(true);
        runtime.voiceCaptionService().setVoiceChatConnected(true);
        VoiceSpeaker speaker = new VoiceSpeaker("voice-gametest-fallback", localPlayerId,
            VoiceSpeaker.Kind.ENTITY, "ChatglotDev");
        int acceptedFrames = 0;
        int frameCount = 0;
        for (int offset = 0; offset < samples.length; offset += 960) {
            int end = Math.min(samples.length, offset + 960);
            short[] frame = Arrays.copyOfRange(samples, offset, end);
            if (runtime.voiceCaptionService().submitFrame(config, speaker, frame)) {
                acceptedFrames++;
            }
            frameCount++;
        }
        LOGGER.info("VOICE_E2E_DIRECT_FALLBACK: attempted {} normal-level 48 kHz PCM frames; VoiceCaptionService accepted {}.",
            frameCount, acceptedFrames);
    }

    private static void awaitPlausibleCaption(ClientGameTestContext context, UUID speakerId, String path) {
        var service = ChatglotRuntime.get().voiceCaptionService();
        try {
            context.waitFor(client -> service.captions().captionsForEntity(speakerId).stream()
                .anyMatch(VoiceCaptionScreenshotTest::hasPlausibleTranscript), 1200);
        } catch (AssertionError failure) {
            List<VoiceCaption> captions = service.captions().captionsForEntity(speakerId);
            throw new AssertionError("No plausible caption arrived from " + path + "; captions=" + captions
                + ", model=" + service.localSpeechModelStatus(MODEL_ID), failure);
        }
        VoiceCaption caption = service.captions().captionsForEntity(speakerId).stream()
            .filter(VoiceCaptionScreenshotTest::hasPlausibleTranscript)
            .findFirst()
            .orElseThrow();
        LOGGER.info("VOICE_E2E_CAPTION_OK: path={}, transcript='{}', speaker={}", path, caption.originalText(), speakerId);
    }

    private static boolean hasPlausibleTranscript(VoiceCaption caption) {
        String transcript = caption.originalText().toLowerCase(java.util.Locale.ROOT);
        return transcript.contains("hello") || transcript.contains("voice") || transcript.contains("caption")
            || transcript.contains("test");
    }

    private static void verifyMutedEntityVolume(ClientGameTestContext context, Path audioFile, UUID speakerId) {
        int baselineCaptionCount = ChatglotRuntime.get().voiceCaptionService().captions().captionsForEntity(speakerId).size();
        double observedVolume = setSvcEntityVolume(speakerId, 0.0D);
        if (observedVolume != 0.0D) {
            throw new AssertionError("SVC test config did not set the entity volume to zero: " + observedVolume);
        }
        VoiceGameTestProbe.resetPlaybackObservations();
        if (!VoiceGameTestProbe.requestPlayback(audioFile)) {
            throw new AssertionError("The SVC test plugin could not start its second audio playback.");
        }
        try {
            context.waitFor(client -> "playback_finished".equals(VoiceGameTestProbe.playbackStatus()), 500);
        } catch (AssertionError ignored) {
            LOGGER.warn("VOICE_E2E_VOLUME_PLAYBACK_TIMEOUT: second SVC AudioPlayer did not report completion.");
        }
        context.waitTicks(30);
        UUID mutedPlaybackEntityId = VoiceGameTestProbe.receivedEntityId();
        int finalCaptionCount = ChatglotRuntime.get().voiceCaptionService().captions().captionsForEntity(speakerId).size();
        setSvcEntityVolume(speakerId, 1.0D);
        if (!speakerId.equals(mutedPlaybackEntityId)) {
            throw new AssertionError("The muted SVC playback used a different entity UUID; expected=" + speakerId
                + ", received=" + mutedPlaybackEntityId);
        }
        if (finalCaptionCount != baselineCaptionCount) {
            throw new AssertionError("A caption was created while the SVC per-entity volume was zero; before="
                + baselineCaptionCount + ", after=" + finalCaptionCount);
        }
        LOGGER.info("VOICE_E2E_VOLUME_GATE_OK: SVC entity volume accessor returned 0.0; caption count stayed {}.", baselineCaptionCount);
    }

    private static double setSvcEntityVolume(UUID entityId, double volume) {
        try {
            Class<?> plugin = Class.forName("io.github.chatglot.fabric.gametest.VoiceGameTestVoicechatPlugin");
            return (double) plugin.getMethod("setEntityVolumeFromTestConfig", UUID.class, double.class)
                .invoke(null, entityId, volume);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not set the pinned SVC per-entity volume config.", failure);
        }
    }

    private static void createRenderingScreenshots(ClientGameTestContext context) {
        var service = ChatglotRuntime.get().voiceCaptionService();
        service.captions().clear();
        RemotePlayer remote = context.computeOnClient(client -> {
            Vec3 look = client.player.getLookAngle();
            Vec3 horizontal = new Vec3(look.x, 0, look.z);
            if (horizontal.lengthSqr() < 0.001D) {
                horizontal = new Vec3(0, 0, 1);
            }
            horizontal = horizontal.normalize();
            Vec3 position = client.player.position().add(horizontal.scale(4.0D));
            RemotePlayer player = new RemotePlayer(client.level, new GameProfile(SCREENSHOT_PLAYER_ID, "Mika"));
            player.setId(1_500_001);
            player.setPos(position.x, client.player.getY(), position.z);
            player.setYRot(client.player.getYRot() + 180.0F);
            client.level.addEntity(player);
            return player;
        });

        putCaption(remote.getUUID(), "Hello. I'm nearby.", "こんにちは。近くにいます。");
        setDisplay(context, "above_head");
        context.waitTicks(8);
        context.takeScreenshot("voice-01-above-head-japanese");
        boolean aboveHeadRendered = context.computeOnClient(client -> VoiceCaptionRenderer.wasRenderedRecently(
            remote.getUUID(), System.currentTimeMillis()
        ));
        if (!aboveHeadRendered) {
            throw new AssertionError("The visible remote player's caption was not submitted above the name tag.");
        }

        setDisplay(context, "hud_only");
        context.waitTicks(25);
        boolean hudOnlyHasNoWorldRender = !context.computeOnClient(client -> VoiceCaptionRenderer.wasRenderedRecently(
            remote.getUUID(), System.currentTimeMillis()
        ));
        context.takeScreenshot("voice-02-hud-only");
        if (!hudOnlyHasNoWorldRender) {
            throw new AssertionError("HUD-only mode submitted a caption above the player's head.");
        }

        service.captions().clear();
        putCaption(remote.getUUID(), "Long text wrapping check.",
            "この字幕は長い日本語の文章が画面幅に合わせて複数行へ折り返されることを確認するテストです。");
        setDisplay(context, "above_head");
        context.waitTicks(8);
        context.takeScreenshot("voice-03-long-text-wrap");

        context.runOnClient(client -> {
            Vec3 look = client.player.getLookAngle();
            Vec3 horizontal = new Vec3(look.x, 0, look.z).normalize();
            Vec3 outside = client.player.position().subtract(horizontal.scale(12.0D));
            remote.setPos(outside.x, client.player.getY(), outside.z);
        });
        context.waitTicks(25);
        if (service.captions().captionsForEntity(remote.getUUID()).isEmpty()) {
            throw new AssertionError("The out-of-view test caption disappeared from the store.");
        }
        context.takeScreenshot("voice-04-out-of-view-hud");
    }

    private static void putCaption(UUID entityId, String original, String translated) {
        VoiceSpeaker speaker = new VoiceSpeaker("voice-gametest-" + entityId, entityId,
            VoiceSpeaker.Kind.ENTITY, "Mika");
        VoiceUtterance utterance = new VoiceUtterance(speaker, new short[0], "en", System.currentTimeMillis());
        VoiceCaption caption = ChatglotRuntime.get().voiceCaptionService().captions()
            .add(utterance, original, "en", VoiceCaption.State.DONE);
        ChatglotRuntime.get().voiceCaptionService().captions()
            .complete(caption.utteranceId(), translated, VoiceCaption.State.DONE);
    }

    private static void setDisplay(ClientGameTestContext context, String display) {
        context.runOnClient(client -> ChatglotRuntime.get().configManager().get().voiceCaptionDisplay = display);
    }

    private static void createSettingsScreenshot(ClientGameTestContext context) {
        Screen configScreen = context.computeOnClient(client -> {
            ChatglotModDeckConfig.refreshRegistration();
            ChatglotRuntime.get().configManager().get().voiceLocalModelId = MODEL_ID;
            client.options.guiScale().set(1);
            client.options.save();
            return ModDeckApi.createConfigScreen("chatglot", client.gui.screen());
        });
        context.runOnClient(client -> client.setScreenAndShow(configScreen));
        context.waitTicks(8);

        double[] voiceTabCenter = context.computeOnClient(client -> voiceCategoryTabCenter(configScreen, client));
        context.getInput().setCursorPos(voiceTabCenter[0], voiceTabCenter[1]);
        context.getInput().pressMouse(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT);
        context.waitTicks(10);

        String downloadLabel = Component.translatable("chatglot.config.voice.local_model.download").getString();
        String deleteLabel = Component.translatable("chatglot.config.voice.local_model.delete").getString();
        context.takeScreenshot("voice-05-settings-privacy");
        context.runOnClient(client -> configScreen.mouseScrolled(
            client.getWindow().getGuiScaledWidth() * 0.75D,
            client.getWindow().getGuiScaledHeight() * 0.65D,
            0,
            -10
        ));
        context.waitTicks(3);
        List<String> visibleWidgets = context.computeOnClient(client -> Screens.getWidgets(configScreen).stream()
            .map(widget -> widget.getClass().getSimpleName() + "=" + widget.getMessage().getString())
            .toList());
        context.takeScreenshot("voice-06-settings-model-controls");
        if (visibleWidgets.stream().noneMatch(label -> label.contains(downloadLabel))
            || visibleWidgets.stream().noneMatch(label -> label.contains(deleteLabel))) {
            throw new AssertionError("Voice model download/delete controls were not present after opening the voice category: "
                + visibleWidgets);
        }
        LOGGER.info("VOICE_E2E_SETTINGS: voice category opened; model download and delete controls are present: {}", visibleWidgets);
    }

    private static double[] voiceCategoryTabCenter(Screen configScreen, net.minecraft.client.Minecraft client) {
        try {
            Field selectedField = configScreen.getClass().getDeclaredField("selected");
            Field firstVisibleField = configScreen.getClass().getDeclaredField("firstVisibleCategory");
            Field categoryTabsTopField = configScreen.getClass().getDeclaredField("categoryTabsTop");
            selectedField.setAccessible(true);
            firstVisibleField.setAccessible(true);
            categoryTabsTopField.setAccessible(true);
            ConfigDefinition selected = (ConfigDefinition) selectedField.get(configScreen);
            int categoryIndex = java.util.stream.IntStream.range(0, selected.categories().size())
                .filter(index -> "voice_captions".equals(selected.categories().get(index).id()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("ModDeck did not register the voice settings category."));

            Method widthsMethod = configScreen.getClass().getDeclaredMethod("renderedTabWidths");
            Method tabsXMethod = configScreen.getClass().getDeclaredMethod("categoryTabsX");
            widthsMethod.setAccessible(true);
            tabsXMethod.setAccessible(true);
            @SuppressWarnings("unchecked")
            List<Integer> visibleWidths = (List<Integer>) widthsMethod.invoke(configScreen);
            int firstVisible = firstVisibleField.getInt(configScreen);
            int visibleIndex = categoryIndex - firstVisible;
            if (visibleIndex < 0 || visibleIndex >= visibleWidths.size()) {
                throw new IllegalStateException("The voice category tab is outside the current ModDeck tab viewport.");
            }
            int x = (int) tabsXMethod.invoke(configScreen);
            for (int index = 0; index < visibleIndex; index++) {
                x += visibleWidths.get(index);
            }
            int width = visibleWidths.get(visibleIndex);
            int y = categoryTabsTopField.getInt(configScreen) + 16;
            double scaleX = client.getWindow().getScreenWidth()
                / (double) client.getWindow().getGuiScaledWidth();
            double scaleY = client.getWindow().getScreenHeight()
                / (double) client.getWindow().getGuiScaledHeight();
            return new double[] {(x + width / 2.0D) * scaleX, y * scaleY};
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not locate ModDeck's custom category tab hitbox.", failure);
        }
    }

    private static Path configuredFile(String property) {
        String value = System.getProperty(property, "").trim();
        return value.isEmpty() ? null : Path.of(value).toAbsolutePath().normalize();
    }

    private static short[] readWavAs48KhzMono(Path path) {
        try {
            AudioFormat target = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED, 48_000, 16, 1, 2, 48_000, false);
            try (AudioInputStream input = AudioSystem.getAudioInputStream(path.toFile());
                 AudioInputStream converted = AudioSystem.getAudioInputStream(target, input)) {
                byte[] bytes = converted.readAllBytes();
                short[] samples = new short[bytes.length / 2 + 16_000];
                for (int index = 0; index < bytes.length / 2; index++) {
                    samples[index] = (short) ((bytes[index * 2] & 0xFF) | (bytes[index * 2 + 1] << 8));
                }
                return samples;
            }
        } catch (Exception failure) {
            throw new IllegalStateException("Could not read the generated speech WAV at " + path, failure);
        }
    }
}

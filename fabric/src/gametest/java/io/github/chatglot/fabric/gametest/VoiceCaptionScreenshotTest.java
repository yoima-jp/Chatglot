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
import java.util.List;
import java.util.UUID;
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
    private static final String EXPECTED_TRANSCRIPT = "Hello, this is a voice caption test.";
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
            runtime.voiceCaptionService().setWorld(client.level, client.level != null && client.player != null);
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
            throw new AssertionError("The SVC voice-caption end-to-end test requires the supplied whisper-base model.");
        }
        if (audioFile == null || !Files.isRegularFile(audioFile)) {
            throw new AssertionError("The generated SAPI speech WAV is unavailable at " + audioFile);
        }

        boolean connected = waitForSvcConnection(context);
        if (!connected) {
            throw new AssertionError("The integrated SVC client/server connection was not ready for entity audio.");
        }
        VoiceGameTestProbe.resetPlaybackObservations();
        boolean streamRequested = VoiceGameTestProbe.requestPlayback(audioFile);
        LOGGER.info("VOICE_E2E_SVC_PLAYBACK_REQUEST: connected={}, accepted={}, playback={}",
            connected, streamRequested, VoiceGameTestProbe.playbackStatus());
        if (!streamRequested) {
            throw new AssertionError("The test SVC plugin did not accept the entity-channel playback request.");
        }
        awaitPlaybackFinished(context, "normal playback");
        context.waitTicks(20);
        logAndAssertFrameCounts("unmuted", true);

        UUID speakerId = VoiceGameTestProbe.receivedEntityId();
        if (speakerId == null) {
            throw new AssertionError("SVC delivered entity audio without an entity UUID.");
        }
        awaitPlausibleCaption(context, speakerId, "real SVC entity-channel audio");
        context.waitTicks(5);
        context.takeScreenshot("voice-e2e-caption-hud");
        LOGGER.info("VOICE_E2E_CAPTION_SCREENSHOT: screenshot=voice-e2e-caption-hud, speaker={}, display=HUD fallback for non-player entity",
            speakerId);
        verifyMutedEntityVolume(context, audioFile, speakerId);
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

    private static void awaitPlaybackFinished(ClientGameTestContext context, String phase) {
        try {
            context.waitFor(client -> "playback_finished".equals(VoiceGameTestProbe.playbackStatus())
                || isPlaybackFailure(VoiceGameTestProbe.playbackStatus()), 600);
        } catch (AssertionError failure) {
            throw new AssertionError("SVC " + phase + " did not finish; playback=" + VoiceGameTestProbe.playbackStatus()
                + ", sent=" + VoiceGameTestProbe.entityAudioSentFrameCount()
                + ", received=" + VoiceGameTestProbe.entityAudioFrameCount(), failure);
        }
        if (!"playback_finished".equals(VoiceGameTestProbe.playbackStatus())) {
            throw new AssertionError("SVC " + phase + " failed: " + VoiceGameTestProbe.playbackStatus());
        }
    }

    private static boolean isPlaybackFailure(String status) {
        return status.startsWith("playback_failed")
            || status.equals("entity_channel_unavailable")
            || status.equals("entity_not_loaded_client_side")
            || status.equals("client_api_unavailable")
            || status.equals("previous_player_active")
            || status.equals("fixture_entity_unavailable")
            || status.equals("game_client_unavailable")
            || status.equals("singleplayer_server_unavailable")
            || status.equals("server_api_or_player_connection_unavailable");
    }

    private static void logAndAssertFrameCounts(String phase, boolean expectCaptionFrames) {
        int sent = VoiceGameTestProbe.entityAudioSentFrameCount();
        int expected = VoiceGameTestProbe.expectedPlaybackFrameCount();
        int received = VoiceGameTestProbe.entityAudioFrameCount();
        int accepted = VoiceGameTestProbe.acceptedFrameCount();
        int muted = VoiceGameTestProbe.mutedFrameCount();
        int outOfRange = VoiceGameTestProbe.outOfRangeFrameCount();
        int unavailableEntity = VoiceGameTestProbe.unavailableEntityFrameCount();
        int gateRejected = VoiceGameTestProbe.gateRejectedFrameCount();
        LOGGER.info("VOICE_E2E_SVC_FRAME_COUNTS: phase={}, sourceFramesSent={}, expectedFrames={}, "
                + "clientReceiveSoundFrames={}, gateAccepted={}, muted={}, outOfRange={}, "
                + "entityUnavailable={}, gateRejected={}, clientEntityLoaded={}, playback={}",
            phase, sent, expected, received, accepted, muted, outOfRange,
            unavailableEntity, gateRejected, VoiceGameTestProbe.clientSourceEntityLoaded(), VoiceGameTestProbe.playbackStatus());

        int lossAllowance = Math.max(3, (expected + 19) / 20);
        if (!VoiceGameTestProbe.clientSourceEntityLoaded()) {
            throw new AssertionError("The SVC entity was not loaded on the client before playback.");
        }
        if (expected <= 0 || sent != expected) {
            throw new AssertionError("SVC sent " + sent + " audio frames; expected " + expected + " from the clip.");
        }
        if (received > sent + 1 || received < sent - lossAllowance) {
            throw new AssertionError("SVC delivered " + received + " events for " + sent
                + " encoded frames; allowed loss=" + lossAllowance + ", plus one end-of-stream flush event.");
        }
        long classified = accepted + muted + outOfRange + unavailableEntity + gateRejected;
        if (classified != received) {
            throw new AssertionError("The SVC frame audit does not balance: received=" + received
                + ", accepted=" + accepted + ", muted=" + muted + ", outOfRange=" + outOfRange
                + ", entityUnavailable=" + unavailableEntity + ", gateRejected=" + gateRejected);
        }
        if (expectCaptionFrames && (accepted < received - lossAllowance || muted != 0 || outOfRange != 0
            || unavailableEntity != 0 || gateRejected != 0)) {
            throw new AssertionError("The unmuted SVC stream was rejected before recognition: accepted=" + accepted
                + ", muted=" + muted + ", outOfRange=" + outOfRange + ", entityUnavailable=" + unavailableEntity
                + ", gateRejected=" + gateRejected);
        }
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
        LOGGER.info("VOICE_E2E_CAPTION_OK: path={}, transcript='{}', expected='{}', speaker={}",
            path, caption.originalText(), EXPECTED_TRANSCRIPT, speakerId);
    }

    private static boolean hasPlausibleTranscript(VoiceCaption caption) {
        List<String> expected = transcriptWords(EXPECTED_TRANSCRIPT);
        List<String> actual = transcriptWords(caption.originalText());
        int[][] lcs = new int[expected.size() + 1][actual.size() + 1];
        for (int left = 1; left <= expected.size(); left++) {
            for (int right = 1; right <= actual.size(); right++) {
                lcs[left][right] = expected.get(left - 1).equals(actual.get(right - 1))
                    ? lcs[left - 1][right - 1] + 1
                    : Math.max(lcs[left - 1][right], lcs[left][right - 1]);
            }
        }
        return !actual.isEmpty() && 2.0D * lcs[expected.size()][actual.size()] / (expected.size() + actual.size()) >= 0.7D;
    }

    private static List<String> transcriptWords(String transcript) {
        String normalized = transcript.toLowerCase(java.util.Locale.ROOT)
            .replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        return normalized.isEmpty() ? List.of() : List.of(normalized.split("\\s+"));
    }

    private static void verifyMutedEntityVolume(ClientGameTestContext context, Path audioFile, UUID speakerId) {
        context.waitTicks(20);
        int baselineCaptionCount = ChatglotRuntime.get().voiceCaptionService().captions().captionsForEntity(speakerId).size();
        double originalVolume = originalSvcEntityVolume();
        if (!Double.isFinite(originalVolume)) {
            throw new AssertionError("The SVC fixture did not preserve the original entity volume.");
        }
        double observedVolume = setSvcEntityVolume(speakerId, 0.0D);
        try {
            if (observedVolume != 0.0D) {
                throw new AssertionError("SVC test config did not set the entity volume to zero: " + observedVolume);
            }
            VoiceGameTestProbe.resetPlaybackObservations();
            if (!VoiceGameTestProbe.requestPlayback(audioFile)) {
                throw new AssertionError("The SVC test plugin could not start its second audio playback.");
            }
            awaitPlaybackFinished(context, "muted playback");
            context.waitTicks(20);
            logAndAssertFrameCounts("muted", false);
            UUID mutedPlaybackEntityId = VoiceGameTestProbe.receivedEntityId();
            int finalCaptionCount = ChatglotRuntime.get().voiceCaptionService().captions().captionsForEntity(speakerId).size();
        int muted = VoiceGameTestProbe.mutedFrameCount();
        int accepted = VoiceGameTestProbe.acceptedFrameCount();
            if (!speakerId.equals(mutedPlaybackEntityId)) {
                throw new AssertionError("The muted SVC playback used a different entity UUID; expected=" + speakerId
                    + ", received=" + mutedPlaybackEntityId);
            }
            if (muted == 0 || muted != VoiceGameTestProbe.entityAudioFrameCount() || accepted != 0
                || VoiceGameTestProbe.outOfRangeFrameCount() != 0
                || VoiceGameTestProbe.unavailableEntityFrameCount() != 0
                || VoiceGameTestProbe.gateRejectedFrameCount() != 0) {
                throw new AssertionError("Muted SVC frames were not all rejected as muted: received="
                    + VoiceGameTestProbe.entityAudioFrameCount() + ", muted=" + muted + ", accepted=" + accepted
                    + ", outOfRange=" + VoiceGameTestProbe.outOfRangeFrameCount()
                    + ", entityUnavailable=" + VoiceGameTestProbe.unavailableEntityFrameCount()
                    + ", gateRejected=" + VoiceGameTestProbe.gateRejectedFrameCount());
            }
            if (finalCaptionCount != baselineCaptionCount) {
                throw new AssertionError("A caption was created while the SVC per-entity volume was zero; before="
                    + baselineCaptionCount + ", after=" + finalCaptionCount);
            }
            LOGGER.info("VOICE_E2E_VOLUME_GATE_OK: receivedFrames={}, mutedFrames={}, acceptedFrames=0, captionsBefore={}, captionsAfter={}, restoredVolume={}",
                VoiceGameTestProbe.entityAudioFrameCount(), muted, baselineCaptionCount, finalCaptionCount, originalVolume);
        } finally {
            setSvcEntityVolume(speakerId, originalVolume);
        }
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

    private static double originalSvcEntityVolume() {
        try {
            Class<?> plugin = Class.forName("io.github.chatglot.fabric.gametest.VoiceGameTestVoicechatPlugin");
            return (double) plugin.getMethod("originalEntityVolumeFromTestConfig").invoke(null);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not read the original SVC per-entity volume config.", failure);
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

}

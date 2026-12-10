package io.github.chatglot.fabric.gametest;

import com.mojang.authlib.GameProfile;
import com.yoima.moddeck.api.ModDeckApi;
import com.yoima.moddeck.api.ConfigCategory;
import com.yoima.moddeck.api.ConfigDefinition;
import com.yoima.moddeck.api.ConfigRegistry;
import com.yoima.moddeck.api.OptionPresentation;
import com.yoima.moddeck.api.option.ConfigOption;
import io.github.chatglot.ChatglotConstants;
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
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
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

        try {
            createRenderingScreenshots(context);
            createSettingsScreenshot(context, svcLoaded, modelInstalled);
        } catch (RuntimeException | Error failure) {
            // A failing client shutdown can swallow the framework's report, so log the cause here first.
            LOGGER.error("VOICE_E2E_SCREENSHOT_FAILURE: the screenshot flow stopped before completion.", failure);
            throw failure;
        }
        if (svcLoaded) {
            // Let Simple Voice Chat's connection workers settle before the test closes the integrated server.
            context.waitTicks(20);
        }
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
            Vec3 position = horizontalOffsetFromPlayer(client, 4.0D);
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
        if (!worldCaptionRendered(context, remote.getUUID())) {
            throw new AssertionError("The visible remote player's caption was not submitted above the name tag.");
        }

        setDisplay(context, "hud_only");
        context.waitTicks(25);
        boolean hudOnlyHasNoWorldRender = !worldCaptionRendered(context, remote.getUUID());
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
            Vec3 outside = horizontalOffsetFromPlayer(client, -12.0D);
            remote.setPos(outside.x, client.player.getY(), outside.z);
        });
        context.waitTicks(25);
        if (service.captions().captionsForEntity(remote.getUUID()).isEmpty()) {
            throw new AssertionError("The out-of-view test caption disappeared from the store.");
        }
        context.takeScreenshot("voice-04-out-of-view-hud");

        // Fresh captions so the caption lifetime covers the four display-mode captures that follow.
        service.captions().clear();
        putCaption(remote.getUUID(), "Hello. I'm nearby.", "こんにちは。近くにいます。");

        setDisplay(context, "above_head_only");
        context.waitTicks(25);
        context.takeScreenshot("voice-05-above-head-only-out-of-view");
        if (worldCaptionRendered(context, remote.getUUID()) || hudCaptionRendered(context, remote.getUUID())) {
            throw new AssertionError("Above-player-only mode drew an out-of-view caption above the head or on the HUD.");
        }

        setDisplay(context, "above_head_and_hud");
        context.waitTicks(25);
        context.takeScreenshot("voice-06-above-head-and-hud-out-of-view");
        if (worldCaptionRendered(context, remote.getUUID()) || !hudCaptionRendered(context, remote.getUUID())) {
            throw new AssertionError("Above-player-and-HUD mode did not list the out-of-view caption on the HUD.");
        }

        context.runOnClient(client -> {
            Vec3 front = horizontalOffsetFromPlayer(client, 4.0D);
            remote.setPos(front.x, client.player.getY(), front.z);
        });
        setDisplay(context, "above_head_only");
        context.waitTicks(8);
        context.takeScreenshot("voice-07-above-head-only-visible");
        if (!worldCaptionRendered(context, remote.getUUID()) || hudCaptionRendered(context, remote.getUUID())) {
            throw new AssertionError("Above-player-only mode must draw the visible caption above the head and not on the HUD.");
        }

        setDisplay(context, "above_head_and_hud");
        context.waitTicks(8);
        context.takeScreenshot("voice-08-above-head-and-hud-visible");
        if (!worldCaptionRendered(context, remote.getUUID()) || !hudCaptionRendered(context, remote.getUUID())) {
            throw new AssertionError("Above-player-and-HUD mode must draw the visible caption above the head and on the HUD.");
        }
    }

    private static Vec3 horizontalOffsetFromPlayer(Minecraft client, double distance) {
        Vec3 look = client.player.getLookAngle();
        Vec3 horizontal = new Vec3(look.x, 0, look.z);
        if (horizontal.lengthSqr() < 0.001D) {
            horizontal = new Vec3(0, 0, 1);
        }
        return client.player.position().add(horizontal.normalize().scale(distance));
    }

    private static boolean worldCaptionRendered(ClientGameTestContext context, UUID entityId) {
        return context.computeOnClient(client -> VoiceCaptionRenderer.wasRenderedRecently(
            entityId, System.currentTimeMillis()
        ));
    }

    private static boolean hudCaptionRendered(ClientGameTestContext context, UUID entityId) {
        return context.computeOnClient(client -> {
            ChatglotConfig config = ChatglotRuntime.get().configManager().get();
            long now = System.currentTimeMillis();
            return ChatglotRuntime.get().voiceCaptionService().captions().captionsForEntity(entityId).stream()
                .anyMatch(caption -> VoiceCaptionRenderer.shouldRenderInHud(caption, config, now));
        });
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

    private static void createSettingsScreenshot(
        ClientGameTestContext context,
        boolean svcLoaded,
        boolean modelInstalled
    ) {
        if (svcLoaded && !modelInstalled) {
            throw new AssertionError("The SVC settings screenshots require the staged whisper-base model.");
        }

        SettingsViewport firstViewport = new SettingsViewport(1920, 1080, 2, 2, "gui2");
        Screen categoryCheck = openSettingsScreen(context, firstViewport, "local", MODEL_ID, true);
        boolean voiceCategoryPresent = context.computeOnClient(client -> hasVoiceCategory(
            requireActiveScreen(client, categoryCheck)
        ));
        if (voiceCategoryPresent != svcLoaded) {
            throw new AssertionError("Voice category presence did not match Simple Voice Chat availability: svcLoaded="
                + svcLoaded + ", voiceCategoryPresent=" + voiceCategoryPresent);
        }
        if (!svcLoaded) {
            LOGGER.info("VOICE_E2E_SETTINGS_SKIP: voice category is absent without Simple Voice Chat; no settings screenshots taken.");
            context.runOnClient(client -> client.gui.setScreen(null));
            return;
        }

        String uninstalledModelId = uninstalledModelId(context);
        List<SettingsViewport> viewports = List.of(
            firstViewport,
            new SettingsViewport(1920, 1080, 3, 3, "gui3"),
            new SettingsViewport(1280, 720, 2, 2, "gui2"),
            new SettingsViewport(1280, 720, 0, 3, "guiAuto3")
        );
        for (SettingsViewport viewport : viewports) {
            Screen screen = openSettingsScreen(context, viewport, "local", MODEL_ID, true);
            selectVoiceCategory(context, screen);
            assertVoiceSettingsState(context, screen, "local", true, true);
            captureEveryVoiceSettingsRow(context, screen, viewport, "local-installed");

            screen = changeVoiceProvider(context, screen, "openai_compatible");
            assertVoiceSettingsState(context, screen, "openai_compatible", true, true);
            captureEveryVoiceSettingsRow(context, screen, viewport, "openai-compatible");

            screen = changeVoiceProvider(context, screen, "gemini");
            assertVoiceSettingsState(context, screen, "gemini", true, true);
            captureEveryVoiceSettingsRow(context, screen, viewport, "gemini");

            screen = changeVoiceProvider(context, screen, "local");
            setVoiceOptionDraft(context, screen, "voice_captions_enabled", false);
            context.waitTicks(3);
            assertVoiceSettingsState(context, screen, "local", true, false);
            captureEveryVoiceSettingsRow(context, screen, viewport, "captions-disabled");
            context.runOnClient(client -> client.gui.setScreen(null));

            Screen notInstalledScreen = openSettingsScreen(context, viewport, "local", uninstalledModelId, true);
            selectVoiceCategory(context, notInstalledScreen);
            assertVoiceSettingsState(context, notInstalledScreen, "local", false, true);
            captureEveryVoiceSettingsRow(context, notInstalledScreen, viewport, "local-not-installed");
            context.runOnClient(client -> client.gui.setScreen(null));
        }
        LOGGER.info("VOICE_E2E_SETTINGS_OK: checked all five settings states at 1920x1080 GUI scales 2 and 3, and 1280x720 GUI scale 2 and Auto (effective scale 3). The 1920x1080 Auto layout duplicates GUI scale 2 in ModDeck and was skipped.");
        verifyRefreshKeepsScreenState(context);
        captureDropdownLabelConditions(context);
    }

    /**
     * Refreshes the config screen from Chatglot's own refresh path while the voice category is
     * selected, and asserts that the refreshed screen shows the replacement definition while
     * keeping the tab, the scroll position and the original parent. ModDeck 0.2.0 promises this
     * through ModDeckApi.refreshConfigScreen; the check reads private ModDeck fields only to
     * observe the result.
     */
    private static void verifyRefreshKeepsScreenState(ClientGameTestContext context) {
        SettingsViewport viewport = new SettingsViewport(1920, 1080, 2, 2, "gui2");
        // A plain screen stands in for the vanilla screen the player came from. It is never shown;
        // ModDeck only has to hand it back when the config screen closes.
        Screen parent = context.computeOnClient(client -> new RefreshParentScreen());
        Screen screen = openSettingsScreen(context, viewport, "local", MODEL_ID, true, 8, parent);
        selectVoiceCategory(context, screen);
        scrollToVoiceOption(context, screen, "voice_caption_display");
        int scrollOffset = context.computeOnClient(client -> screenIntField(
            requireActiveScreen(client, screen), "scrollOffset"
        ));
        if (scrollOffset <= 0) {
            throw new AssertionError("The voice settings list did not scroll, so the refresh check cannot "
                + "verify the scroll position.");
        }

        ConfigDefinition definitionBefore = context.computeOnClient(client ->
            selectedDefinition(requireActiveScreen(client, screen)));
        // Changing the recognition provider runs Chatglot's refresh callback, which re-registers the
        // definition and asks ModDeck to refresh the open screen.
        setVoiceOptionDraft(context, screen, "voice_recognition_provider", "openai_compatible");
        context.waitTicks(3);
        Screen rebuilt = activeScreen(context);
        if (rebuilt == null) {
            throw new AssertionError("The config screen closed while the recognition provider changed.");
        }
        // The screen instance may stay the same (ModDeck refreshes in place), so check what it shows.
        context.runOnClient(client -> {
            ConfigDefinition shown = selectedDefinition(requireActiveScreen(client, rebuilt));
            if (shown == definitionBefore) {
                throw new AssertionError("The recognition-provider change did not refresh the config screen.");
            }
            if (shown != ConfigRegistry.get(ChatglotConstants.MOD_ID).orElseThrow()) {
                throw new AssertionError("The refreshed config screen shows a stale definition.");
            }
        });
        String categoryId = context.computeOnClient(client -> activeCategoryId(requireActiveScreen(client, rebuilt)));
        if (!"voice_captions".equals(categoryId)) {
            throw new AssertionError("The rebuilt config screen lost the voice category; selected=" + categoryId);
        }
        Screen rebuiltParent = context.computeOnClient(client -> screenParent(requireActiveScreen(client, rebuilt)));
        if (rebuiltParent != parent) {
            throw new AssertionError("The rebuilt config screen replaced its parent; expected=" + parent
                + ", actual=" + rebuiltParent);
        }
        int expectedScrollOffset = context.computeOnClient(client ->
            Math.min(scrollOffset, settingsPageState(requireActiveScreen(client, rebuilt)).maxScrollOffset())
        );
        int rebuiltScrollOffset = context.computeOnClient(client -> screenIntField(
            requireActiveScreen(client, rebuilt), "scrollOffset"
        ));
        if (rebuiltScrollOffset != expectedScrollOffset) {
            throw new AssertionError("The rebuilt config screen did not keep the scroll position; expected="
                + expectedScrollOffset + ", actual=" + rebuiltScrollOffset);
        }
        LOGGER.info("VOICE_E2E_REFRESH_OK: category={}, scrollOffset={}, parent={}",
            categoryId, rebuiltScrollOffset, rebuiltParent);

        // A refresh that runs after the player closed the screen must not reopen it.
        context.runOnClient(client -> client.gui.setScreen(null));
        context.waitTicks(2);
        context.runOnClient(client -> {
            ConfigDefinition definition = ConfigRegistry.get(ChatglotConstants.MOD_ID).orElseThrow();
            setOptionDraft(option(voiceCategory(definition), "voice_recognition_provider"), "gemini");
        });
        context.waitTicks(3);
        Screen reopened = activeScreen(context);
        if (reopened != null) {
            throw new AssertionError("A Chatglot refresh reopened the config screen after the player closed it: " + reopened);
        }
        LOGGER.info("VOICE_E2E_REFRESH_CLOSED_OK: a refresh with no config screen open left the screen closed.");
    }

    /**
     * Captures the voice tab's selector values under the conditions that could make ModDeck's
     * bundled font render only the first character of a dropdown value. The screenshots are
     * inspected by hand, so this records evidence instead of asserting on pixels.
     *
     * <p>Two conditions from the investigation list cannot be captured here:</p>
     * <ul>
     *   <li>ModDeck's UI-scale selector: this pinned ModDeck build (0.2.0) has none. The only
     *   selector at the top right is the theme selector, and {@code uiScale} is derived from the
     *   logical width ({@code < 760 -> 0.5}), so the 1280x720 capture below is the only way to reach
     *   the other scale. If a later ModDeck adds a UI-scale widget, click it at the same spot.</li>
     *   <li>Full resource reload (F3+T) and the language switch: both need
     *   {@code Minecraft.reloadResourcePacks()} with this screen open, which aborted the client with
     *   NTSTATUS 0xC0000409 twice (no hs_err or crash report) in this environment. The texture/font
     *   atlas reload below covers the font side of that condition; reproduce the full reload by hand
     *   with F3+T on the voice tab, or by switching the language in Options with the screen open.</li>
     * </ul>
     *
     * <p>Result of the last inspected SVC-enabled run: the clipping did not reproduce. Every capture
     * rendered the full value text, including the long label 「頭上とHUDの両方」, in
     * {@code build/run/clientGameTest/screenshots/}: 0057_voice-dropdown-01-first-frame,
     * 0058_voice-dropdown-02-after-1s, 0059_voice-dropdown-03-after-provider-change,
     * 0060_voice-dropdown-04-top-right-selector-open,
     * 0061_voice-dropdown-05-after-top-right-selector-change,
     * 0062_voice-dropdown-06-ui-scale-half (1280x720) and
     * 0063_voice-dropdown-07-after-font-atlas-reload. The run task recreates the run directory, so
     * these files only exist after an SVC-enabled run.</p>
     */
    private static void captureDropdownLabelConditions(ClientGameTestContext context) {
        long startedAt = System.currentTimeMillis();
        SettingsViewport viewport = new SettingsViewport(1920, 1080, 2, 2, "gui2");
        Screen screen = openSettingsScreen(context, viewport, "local", MODEL_ID, true, 0);
        selectVoiceCategory(context, screen);
        scrollToVoiceOption(context, screen, "voice_caption_display");
        context.takeScreenshot("voice-dropdown-01-first-frame");
        context.waitTicks(20);
        context.takeScreenshot("voice-dropdown-02-after-1s");

        // Chatglot rebuilds and re-registers its definition when the recognition provider changes.
        screen = changeVoiceProvider(context, screen, "openai_compatible");
        scrollToVoiceOption(context, screen, "voice_caption_display");
        context.takeScreenshot("voice-dropdown-03-after-provider-change");

        // The top-right selector is the theme selector in this build; changing it rebuilds every widget.
        clickTopRightSelector(context, screen, 22);
        context.waitTicks(2);
        context.takeScreenshot("voice-dropdown-04-top-right-selector-open");
        clickTopRightSelector(context, screen, 8 + 28 + 3 + 25 + 12);
        context.waitTicks(5);
        context.takeScreenshot("voice-dropdown-05-after-top-right-selector-change");
        clickTopRightSelector(context, screen, 22);
        context.waitTicks(2);
        clickTopRightSelector(context, screen, 8 + 28 + 3 + 12);
        context.waitTicks(2);

        // ModDeck derives its UI scale from the logical width (0.5 below 760 pixels), so a smaller
        // window exercises the other scale with the same labels.
        context.getInput().resizeWindow(1280, 720);
        context.waitTicks(5);
        Screen small = activeScreen(context);
        if (small != null) {
            selectVoiceCategory(context, small);
            scrollToVoiceOption(context, small, "voice_caption_display");
            context.takeScreenshot("voice-dropdown-06-ui-scale-half");
        }
        context.getInput().resizeWindow(1920, 1080);
        context.waitTicks(5);
        Screen restored = activeScreen(context);
        if (restored != null) {
            selectVoiceCategory(context, restored);
            scrollToVoiceOption(context, restored, "voice_caption_display");
        }

        // Rebuild the font atlas under the open screen: DeckFonts.ui() resolves its FontSet lazily, so a
        // stale glyph set is the only mechanism that would differ from the row labels.
        long reloadStartedAt = System.currentTimeMillis();
        if (reloadFontAtlas(context)) {
            Screen reloaded = activeScreen(context);
            if (reloaded == null) {
                reloaded = openSettingsScreen(context, viewport, "openai_compatible", MODEL_ID, true, 0);
            }
            selectVoiceCategory(context, reloaded);
            scrollToVoiceOption(context, reloaded, "voice_caption_display");
            context.takeScreenshot("voice-dropdown-07-after-font-atlas-reload");
            LOGGER.info("VOICE_E2E_DROPDOWN_FONT_RELOAD: font atlas reload took {} ms",
                System.currentTimeMillis() - reloadStartedAt);
        }

        context.runOnClient(client -> client.gui.setScreen(null));
        LOGGER.info("VOICE_E2E_DROPDOWN_CAPTURES: captured the dropdown label conditions in {} ms",
            System.currentTimeMillis() - startedAt);
    }

    /** Reloads Minecraft's texture atlases, including the font glyph atlas, without a resource reload. */
    private static boolean reloadFontAtlas(ClientGameTestContext context) {
        CompletableFuture<Void> reload = context.computeOnClient(client -> {
            try {
                return client.delayTextureReload();
            } catch (RuntimeException failure) {
                LOGGER.warn("VOICE_E2E_DROPDOWN_FONT_RELOAD_SKIP: {}", failure.toString());
                return null;
            }
        });
        if (reload == null) {
            return false;
        }
        for (int tick = 0; tick < 200 && !reload.isDone(); tick++) {
            context.waitTick();
        }
        if (!reload.isDone()) {
            LOGGER.warn("VOICE_E2E_DROPDOWN_FONT_RELOAD_SKIP: the texture reload did not finish within 200 ticks.");
            return false;
        }
        // The reload paints a loading overlay over the screen; wait for it to be removed.
        for (int tick = 0; tick < 100; tick++) {
            if (context.computeOnClient(client -> client.gui.overlay() == null)) {
                break;
            }
            context.waitTick();
        }
        context.waitTicks(3);
        return true;
    }

    /** Scrolls the voice list so the requested option sits at the top of the visible rows. */
    private static void scrollToVoiceOption(ClientGameTestContext context, Screen screen, String optionId) {
        int offset = context.computeOnClient(client -> {
            requireActiveScreen(client, screen);
            List<?> options = screenListField(screen, "renderedOptions");
            List<?> rowHeights = screenListField(screen, "renderedRowHeights");
            int rowTop = 0;
            for (int index = 0; index < options.size(); index++) {
                if (optionId.equals(((ConfigOption<?>) options.get(index)).id())) {
                    return Math.min(rowTop, settingsPageState(screen).maxScrollOffset());
                }
                rowTop += (Integer) rowHeights.get(index);
            }
            throw new AssertionError("ModDeck did not render the voice option " + optionId);
        });
        context.runOnClient(client -> setScreenIntField(
            requireActiveScreen(client, screen), "scrollOffset", offset
        ));
        context.waitTicks(2);
    }

    private static Screen activeScreen(ClientGameTestContext context) {
        return context.computeOnClient(client -> client.gui.screen());
    }

    private static void clickTopRightSelector(ClientGameTestContext context, Screen screen, int uiY) {
        if (screen == null) {
            return;
        }
        double[] target = context.computeOnClient(client -> {
            float uiScale = screenFloatField(screen, "uiScale");
            int uiWidth = Math.round(client.getWindow().getGuiScaledWidth() / uiScale);
            return new double[] {(uiWidth - 98) * uiScale, uiY * uiScale};
        });
        context.runOnClient(client -> screen.mouseClicked(
            new MouseButtonEvent(target[0], target[1],
                new MouseButtonInfo(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 0)),
            false
        ));
    }

    private static Screen openSettingsScreen(
        ClientGameTestContext context,
        SettingsViewport viewport,
        String provider,
        String localModelId,
        boolean captionsEnabled
    ) {
        return openSettingsScreen(context, viewport, provider, localModelId, captionsEnabled, 8);
    }

    private static Screen openSettingsScreen(
        ClientGameTestContext context,
        SettingsViewport viewport,
        String provider,
        String localModelId,
        boolean captionsEnabled,
        int settleTicks
    ) {
        return openSettingsScreen(context, viewport, provider, localModelId, captionsEnabled, settleTicks, null);
    }

    /** Opens the config screen with an explicit parent; {@code null} means "opened in game". */
    private static Screen openSettingsScreen(
        ClientGameTestContext context,
        SettingsViewport viewport,
        String provider,
        String localModelId,
        boolean captionsEnabled,
        int settleTicks,
        Screen parent
    ) {
        context.getInput().resizeWindow(viewport.windowWidth(), viewport.windowHeight());
        context.waitTicks(2);
        Screen created = context.computeOnClient(client -> {
            client.gui.setScreen(null);
            ChatglotRuntime runtime = ChatglotRuntime.get();
            ChatglotConfig config = runtime.configManager().get();
            config.enabled = true;
            config.voiceCaptionsEnabled = captionsEnabled;
            config.voiceRecognitionProvider = provider;
            config.voiceLocalModelId = localModelId;
            config.voiceTranslate = false;
            config.voiceShowOriginal = true;
            ChatglotModDeckConfig.refreshRegistration();
            client.options.guiScale().set(viewport.guiScale());
            client.options.save();
            return ModDeckApi.createConfigScreen("chatglot", parent);
        });
        context.runOnClient(client -> client.setScreenAndShow(created));
        context.waitTicks(settleTicks);
        // Chatglot rebuilds its screen when the model status changes, so follow a replacement instead of going stale.
        Screen active = activeScreen(context);
        if (active == null) {
            throw new AssertionError("The config screen closed right after opening at "
                + viewport.windowWidth() + "x" + viewport.windowHeight() + " " + viewport.scaleName());
        }
        if (active != created) {
            LOGGER.info("VOICE_E2E_SETTINGS_REBUILD: the config screen was replaced after opening at {}x{} {}.",
                viewport.windowWidth(), viewport.windowHeight(), viewport.scaleName());
        }
        Screen configScreen = active;
        context.computeOnClient(client -> {
            requireActiveScreen(client, configScreen);
            int effectiveGuiScale = (int) Math.round(client.getWindow().getGuiScale());
            if (effectiveGuiScale != viewport.expectedEffectiveGuiScale()) {
                throw new AssertionError("Minecraft resolved GUI scale " + effectiveGuiScale + " for "
                    + viewport.scaleName() + ", expected " + viewport.expectedEffectiveGuiScale());
            }
            int logicalWidth = client.getWindow().getGuiScaledWidth();
            int logicalHeight = client.getWindow().getGuiScaledHeight();
            float modDeckUiScale = logicalWidth < 760 ? 0.5F : 1.0F;
            LOGGER.info("VOICE_E2E_SETTINGS_VIEWPORT: window={}x{}, scale={}, effectiveGuiScale={}, logical={}x{}, modDeckUiScale={}",
                viewport.windowWidth(), viewport.windowHeight(), viewport.scaleName(), effectiveGuiScale,
                logicalWidth, logicalHeight, modDeckUiScale);
            return null;
        });
        return configScreen;
    }

    private static String uninstalledModelId(ClientGameTestContext context) {
        return context.computeOnClient(client -> LocalSpeechModelCatalog.models().stream()
            .map(LocalSpeechModelCatalog.Model::id)
            .filter(modelId -> !MODEL_ID.equals(modelId))
            .filter(modelId -> !ChatglotRuntime.get().voiceCaptionService().isLocalSpeechModelInstalled(modelId))
            .findFirst()
            .orElseThrow(() -> new AssertionError("The settings screenshot run needs a catalog model that is not installed.")));
    }

    private static boolean hasVoiceCategory(Screen configScreen) {
        return selectedDefinition(configScreen).categories().stream()
            .anyMatch(category -> "voice_captions".equals(category.id()));
    }

    private static void selectVoiceCategory(ClientGameTestContext context, Screen configScreen) {
        double[] voiceTabCenter = context.computeOnClient(client -> voiceCategoryTabCenter(
            requireActiveScreen(client, configScreen), client
        ));
        // ModDeck exposes tab geometry in GUI coordinates; dispatch the click in the same space at every scale.
        context.runOnClient(client -> requireActiveScreen(client, configScreen).mouseClicked(
            new MouseButtonEvent(
                voiceTabCenter[0], voiceTabCenter[1],
                new MouseButtonInfo(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 0)
            ),
            false
        ));
        context.waitTicks(5);
        String selectedCategory = context.computeOnClient(client -> activeCategoryId(
            requireActiveScreen(client, configScreen)
        ));
        if (!"voice_captions".equals(selectedCategory)) {
            throw new AssertionError("Could not select the voice settings category; selected=" + selectedCategory);
        }
    }

    private static void assertVoiceSettingsState(
        ClientGameTestContext context,
        Screen configScreen,
        String provider,
        boolean modelInstalled,
        boolean captionsEnabled
    ) {
        context.computeOnClient(client -> {
            ConfigCategory category = voiceCategory(selectedDefinition(requireActiveScreen(client, configScreen)));
            Set<String> displayed = displayedOptionIds(category);
            requireDisplayed(displayed, "voice_captions_enabled", "voice_recognition_provider",
                "voice_privacy_cache", "voice_privacy_transcripts", "voice_speech_language",
                "voice_caption_display", "voice_caption_duration", "voice_show_original", "voice_translate");

            List<String> orderedDisplayed = category.options().stream()
                .filter(ConfigOption::isDisplayed)
                .map(ConfigOption::id)
                .toList();
            int toggleIndex = orderedDisplayed.indexOf("voice_captions_enabled");
            if (toggleIndex < 0 || toggleIndex > 3) {
                throw new AssertionError("The voice-caption toggle was pushed too far below the top: " + orderedDisplayed);
            }

            switch (provider) {
                case "local" -> {
                    requireDisplayed(displayed, "voice_local_model_id", "voice_local_model_status", "voice_local_model_hint");
                    requireNotDisplayed(displayed, "voice_api_base_url", "voice_api_key", "voice_api_model", "voice_gemini_model");
                    requireDisplayed(displayed, "voice_privacy_audio_local");
                    requireNotDisplayed(displayed, "voice_privacy_audio_remote");
                    ConfigOption<?> deleteOption = option(category, "voice_local_model_delete");
                    if (modelInstalled) {
                        if (!deleteOption.isDisplayed() || deleteOption.isEnabled() != captionsEnabled) {
                            throw new AssertionError("The installed local model must expose an enabled delete action.");
                        }
                        requireNotDisplayed(displayed, "voice_local_model_download");
                    } else {
                        if (deleteOption.isDisplayed() && deleteOption.isEnabled()) {
                            throw new AssertionError("The delete action must be hidden or disabled when no model is installed.");
                        }
                        requireDisplayed(displayed, "voice_local_model_download");
                        requireNotDisplayed(displayed, "voice_local_model_delete");
                    }
                }
                case "openai_compatible" -> {
                    requireDisplayed(displayed, "voice_api_base_url", "voice_api_key", "voice_api_model",
                        "voice_privacy_audio_remote");
                    requireNotDisplayed(displayed, "voice_local_model_id", "voice_local_model_status",
                        "voice_local_model_hint", "voice_local_model_download", "voice_local_model_delete",
                        "voice_gemini_model", "voice_privacy_audio_local");
                }
                case "gemini" -> {
                    requireDisplayed(displayed, "voice_gemini_model", "voice_gemini_key_note", "voice_privacy_audio_remote");
                    requireNotDisplayed(displayed, "voice_api_base_url", "voice_api_key", "voice_api_model",
                        "voice_local_model_id", "voice_local_model_status", "voice_local_model_hint",
                        "voice_local_model_download", "voice_local_model_delete", "voice_privacy_audio_local");
                    boolean hasGeminiTabNotice = category.options().stream()
                        .filter(ConfigOption::isDisplayed)
                        .filter(option -> option.presentation() == OptionPresentation.DESCRIPTION)
                        .map(option -> option.displayNameText().component().getString())
                        .anyMatch(text -> text.contains("Gemini API"));
                    if (!hasGeminiTabNotice) {
                        throw new AssertionError("Gemini settings must explain that the Gemini API tab key is used: " + displayed);
                    }
                }
                default -> throw new AssertionError("Unexpected voice recognition provider: " + provider);
            }

            ConfigOption<?> showOriginal = option(category, "voice_show_original");
            ConfigOption<?> translate = option(category, "voice_translate");
            if (Boolean.FALSE.equals(translate.draftValue()) && showOriginal.isEnabled()) {
                throw new AssertionError("Show-original must be disabled while translation is off.");
            }
            if (!captionsEnabled) {
                for (ConfigOption<?> option : category.options()) {
                    if ("voice_captions_enabled".equals(option.id())) {
                        continue;
                    }
                    if (option.isEnabled()) {
                        throw new AssertionError("Voice option remained enabled while captions were disabled: " + option.id());
                    }
                }
            }
            return null;
        });
    }

    private static void setVoiceOptionDraft(
        ClientGameTestContext context,
        Screen configScreen,
        String optionId,
        Object value
    ) {
        context.runOnClient(client -> {
            ConfigOption<?> option = option(voiceCategory(selectedDefinition(requireActiveScreen(client, configScreen))), optionId);
            setOptionDraft(option, value);
        });
    }

    /**
     * Changes the recognition provider and returns the screen to keep inspecting. The provider's change
     * callback re-registers Chatglot's definition; ModDeck 0.2.0 refreshes the open screen in place, but
     * following whichever screen is active keeps this helper independent of how ModDeck refreshes.
     */
    private static Screen changeVoiceProvider(ClientGameTestContext context, Screen configScreen, String provider) {
        setVoiceOptionDraft(context, configScreen, "voice_recognition_provider", provider);
        context.waitTicks(3);
        Screen rebuilt = activeScreen(context);
        if (rebuilt == null) {
            throw new AssertionError("The config screen closed while changing the recognition provider to " + provider);
        }
        if (rebuilt != configScreen) {
            LOGGER.info("VOICE_E2E_SETTINGS_REBUILD: provider={} rebuilt the config screen.", provider);
            selectVoiceCategory(context, rebuilt);
        }
        return rebuilt;
    }

    @SuppressWarnings("unchecked")
    private static void setOptionDraft(ConfigOption<?> option, Object value) {
        ((ConfigOption<Object>) option).setDraftValue(value);
    }

    private static void captureEveryVoiceSettingsRow(
        ClientGameTestContext context,
        Screen configScreen,
        SettingsViewport viewport,
        String stateName
    ) {
        scrollSettingsToTop(context, configScreen);
        Set<String> expectedRows = context.computeOnClient(client -> displayedOptionIds(
            voiceCategory(selectedDefinition(requireActiveScreen(client, configScreen)))
        ));
        Set<String> capturedRows = new HashSet<>();
        int page = 1;
        while (!capturedRows.containsAll(expectedRows)) {
            SettingsPageState pageState = context.computeOnClient(client -> settingsPageState(
                requireActiveScreen(client, configScreen)
            ));
            capturedRows.addAll(pageState.fullyVisibleRows());
            String screenshotName = "voice-settings-ws" + viewport.windowWidth() + "x" + viewport.windowHeight()
                + "-" + viewport.scaleName() + "-" + stateName + "-p" + page;
            context.takeScreenshot(screenshotName);
            if (capturedRows.containsAll(expectedRows)) {
                break;
            }

            float uiScale = context.computeOnClient(client -> screenFloatField(
                requireActiveScreen(client, configScreen), "uiScale"
            ));
            int targetScrollOffset = context.computeOnClient(client -> firstUncapturedRowScrollOffset(
                requireActiveScreen(client, configScreen), expectedRows, capturedRows
            ));
            if (uiScale >= 1.0f) {
                targetScrollOffset += 16;
            }
            int endInset = uiScale < 1.0f ? 8 : 0;
            targetScrollOffset = Math.min(targetScrollOffset, Math.max(0, pageState.maxScrollOffset() - endInset));
            if (targetScrollOffset <= pageState.scrollOffset()) {
                targetScrollOffset = pageState.maxScrollOffset();
            }
            if (targetScrollOffset <= pageState.scrollOffset()) {
                Set<String> missing = new HashSet<>(expectedRows);
                missing.removeAll(capturedRows);
                throw new AssertionError("Could not scroll to the remaining voice settings rows at "
                    + viewport.windowWidth() + "x" + viewport.windowHeight() + " " + viewport.scaleName()
                    + ": " + missing + ", scrollOffset=" + pageState.scrollOffset());
            }
            int exactTargetScrollOffset = targetScrollOffset;
            context.runOnClient(client -> setScreenIntField(
                requireActiveScreen(client, configScreen), "scrollOffset", exactTargetScrollOffset
            ));
            context.waitTicks(2);
            int updatedScrollOffset = context.computeOnClient(client -> screenIntField(
                requireActiveScreen(client, configScreen), "scrollOffset"
            ));
            if (updatedScrollOffset != targetScrollOffset) {
                throw new AssertionError("ModDeck did not align the voice settings list at "
                    + viewport.windowWidth() + "x" + viewport.windowHeight() + " " + viewport.scaleName());
            }
            page++;
        }
    }

    private static int firstUncapturedRowScrollOffset(
        Screen configScreen,
        Set<String> expectedRows,
        Set<String> capturedRows
    ) {
        List<?> options = screenListField(configScreen, "renderedOptions");
        List<?> rowHeights = screenListField(configScreen, "renderedRowHeights");
        int rowTopOffset = 0;
        for (int index = 0; index < options.size(); index++) {
            ConfigOption<?> option = (ConfigOption<?>) options.get(index);
            if (expectedRows.contains(option.id()) && !capturedRows.contains(option.id())) {
                return rowTopOffset;
            }
            rowTopOffset += (Integer) rowHeights.get(index);
        }
        throw new AssertionError("ModDeck's rendered rows did not contain every displayed voice setting.");
    }

    private static void scrollSettingsToTop(ClientGameTestContext context, Screen configScreen) {
        context.runOnClient(client -> {
            requireActiveScreen(client, configScreen);
            for (int index = 0; index < 128 && screenIntField(configScreen, "scrollOffset") > 0; index++) {
                scrollSettings(configScreen, 1.0D);
            }
        });
        context.waitTicks(2);
        int offset = context.computeOnClient(client -> screenIntField(
            requireActiveScreen(client, configScreen), "scrollOffset"
        ));
        if (offset != 0) {
            throw new AssertionError("Could not return the voice settings list to its first row: scrollOffset=" + offset);
        }
    }

    private static void scrollSettings(Screen configScreen, double deltaY) {
        double x = Minecraft.getInstance().getWindow().getGuiScaledWidth() * 0.75D;
        double y = Minecraft.getInstance().getWindow().getGuiScaledHeight() * 0.65D;
        configScreen.mouseScrolled(x, y, 0, deltaY);
    }

    private static SettingsPageState settingsPageState(Screen configScreen) {
        List<?> options = screenListField(configScreen, "renderedOptions");
        List<?> rowHeights = screenListField(configScreen, "renderedRowHeights");
        int scrollOffset = screenIntField(configScreen, "scrollOffset");
        int contentTop = screenIntField(configScreen, "contentTop");
        int contentBottom = screenIntField(configScreen, "contentBottom");
        if (options.size() != rowHeights.size()) {
            throw new AssertionError("ModDeck's rendered voice row layout is inconsistent: options=" + options.size()
                + ", heights=" + rowHeights.size());
        }
        Set<String> fullyVisibleRows = new HashSet<>();
        int rowTop = contentTop + 8 - scrollOffset;
        for (int index = 0; index < options.size(); index++) {
            ConfigOption<?> option = (ConfigOption<?>) options.get(index);
            int rowHeight = (Integer) rowHeights.get(index);
            if (rowTop >= contentTop - 4 && rowTop + rowHeight <= contentBottom) {
                fullyVisibleRows.add(option.id());
            }
            rowTop += rowHeight;
        }
        int totalRowHeight = rowHeights.stream().mapToInt(value -> (Integer) value).sum();
        int maxScrollOffset = Math.max(0, totalRowHeight + 16 - (contentBottom - contentTop));
        return new SettingsPageState(scrollOffset, maxScrollOffset, fullyVisibleRows);
    }

    private static Screen requireActiveScreen(Minecraft client, Screen expected) {
        Screen active = client.gui.screen();
        if (active != expected) {
            throw new AssertionError("Voice settings were inspected on a stale screen after registration refresh: active="
                + active + ", expected=" + expected);
        }
        return active;
    }

    private static Set<String> displayedOptionIds(ConfigCategory category) {
        Set<String> ids = new HashSet<>();
        category.options().stream().filter(ConfigOption::isDisplayed).map(ConfigOption::id).forEach(ids::add);
        return ids;
    }

    private static void requireDisplayed(Set<String> displayed, String... ids) {
        for (String id : ids) {
            if (!displayed.contains(id)) {
                throw new AssertionError("Expected voice option is hidden: " + id + "; displayed=" + displayed);
            }
        }
    }

    private static void requireNotDisplayed(Set<String> displayed, String... ids) {
        for (String id : ids) {
            if (displayed.contains(id)) {
                throw new AssertionError("Voice option should be hidden for the selected provider: " + id + "; displayed=" + displayed);
            }
        }
    }

    private static ConfigOption<?> option(ConfigCategory category, String id) {
        return category.options().stream().filter(option -> id.equals(option.id())).findFirst()
            .orElseThrow(() -> new AssertionError("Missing voice option: " + id));
    }

    private static ConfigCategory voiceCategory(ConfigDefinition definition) {
        return definition.categories().stream().filter(category -> "voice_captions".equals(category.id())).findFirst()
            .orElseThrow(() -> new AssertionError("ModDeck did not register the voice settings category."));
    }

    private static String activeCategoryId(Screen configScreen) {
        try {
            int activeCategory = screenIntField(configScreen, "activeCategory");
            ConfigDefinition selected = selectedDefinition(configScreen);
            return selected.categories().get(activeCategory).id();
        } catch (IndexOutOfBoundsException failure) {
            throw new IllegalStateException("ModDeck's active category index is invalid.", failure);
        }
    }

    private static ConfigDefinition selectedDefinition(Screen configScreen) {
        try {
            Field selectedField = configScreen.getClass().getDeclaredField("selected");
            selectedField.setAccessible(true);
            return (ConfigDefinition) selectedField.get(configScreen);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not inspect ModDeck's selected config definition.", failure);
        }
    }

    /** Reads the screen ModDeck closes back to, which must stay the screen the player came from. */
    private static Screen screenParent(Screen configScreen) {
        try {
            Field parentField = configScreen.getClass().getDeclaredField("parent");
            parentField.setAccessible(true);
            return (Screen) parentField.get(configScreen);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not inspect ModDeck's config screen parent.", failure);
        }
    }

    private static int screenIntField(Screen configScreen, String name) {
        try {
            Field field = configScreen.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.getInt(configScreen);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not inspect ModDeck screen field " + name + ".", failure);
        }
    }

    private static void setScreenIntField(Screen configScreen, String name, int value) {
        try {
            Field field = configScreen.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.setInt(configScreen, value);
            Method rebuildWidgets = Screen.class.getDeclaredMethod("rebuildWidgets");
            rebuildWidgets.setAccessible(true);
            rebuildWidgets.invoke(configScreen);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not update ModDeck screen field " + name + ".", failure);
        }
    }

    private static float screenFloatField(Screen configScreen, String name) {
        try {
            Field field = configScreen.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.getFloat(configScreen);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not inspect ModDeck screen field " + name + ".", failure);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<?> screenListField(Screen configScreen, String name) {
        try {
            Field field = configScreen.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return (List<Object>) field.get(configScreen);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not inspect ModDeck screen field " + name + ".", failure);
        }
    }

    private record SettingsPageState(int scrollOffset, int maxScrollOffset, Set<String> fullyVisibleRows) {
    }

    private record SettingsViewport(
        int windowWidth,
        int windowHeight,
        int guiScale,
        int expectedEffectiveGuiScale,
        String scaleName
    ) {
    }

    /**
     * Stands in for the vanilla screen a player opens the config from. It is only used as the
     * config screen's parent, so it is never initialized or rendered.
     */
    private static final class RefreshParentScreen extends Screen {
        private RefreshParentScreen() {
            super(Component.literal("Chatglot refresh parent"));
        }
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
            double uiScale = screenFloatField(configScreen, "uiScale");
            return new double[] {(x + width / 2.0D) * uiScale, y * uiScale};
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not locate ModDeck's custom category tab hitbox.", failure);
        }
    }

    private static Path configuredFile(String property) {
        String value = System.getProperty(property, "").trim();
        return value.isEmpty() ? null : Path.of(value).toAbsolutePath().normalize();
    }

}

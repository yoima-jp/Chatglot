package io.github.chatglot.fabric.gametest;

import de.maxhenkel.voicechat.VoicechatClient;
import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatClientApi;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiochannel.AudioPlayer;
import de.maxhenkel.voicechat.api.audiochannel.EntityAudioChannel;
import de.maxhenkel.voicechat.api.events.ClientReceiveSoundEvent;
import de.maxhenkel.voicechat.api.events.ClientVoicechatConnectionEvent;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.PlayerConnectedEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import de.maxhenkel.voicechat.api.opus.OpusEncoderMode;
import de.maxhenkel.voicechat.api.ServerPlayer;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import io.github.chatglot.ChatglotRuntime;
import io.github.chatglot.config.ChatglotConfig;
import io.github.chatglot.voice.VoiceCaptionService;
import de.maxhenkel.voicechat.gui.onboarding.OnboardingManager;
import de.maxhenkel.voicechat.voice.client.ClientManager;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Test-only server fixture that sends a generated WAV through SVC's Opus and UDP path. */
public final class VoiceGameTestVoicechatPlugin implements VoicechatPlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger("Chatglot/VoiceGameTest");
    private static volatile VoicechatServerApi serverApi;
    private static volatile VoicechatClientApi clientApi;
    private static volatile Minecraft gameClient;
    private static volatile VoicechatConnection playerConnection;
    private static volatile Path requestedAudioFile;
    private static volatile AudioPlayer activePlayer;
    private static volatile double originalEntityVolume = Double.NaN;
    private static Entity sourceEntity;

    @Override
    public String getPluginId() {
        return "chatglot_voice_gametest";
    }

    @Override
    public void initialize(VoicechatApi api) {
        VoiceGameTestProbe.pluginInitialized(api instanceof VoicechatServerApi);
        if (api instanceof VoicechatServerApi server) {
            serverApi = server;
        }
        if (api instanceof VoicechatClientApi client) {
            clientApi = client;
            VoiceGameTestProbe.bindPlaybackRequester(VoiceGameTestVoicechatPlugin::requestPlayback);
        }
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        registration.registerEvent(VoicechatServerStartedEvent.class, event -> {
            serverApi = event.getVoicechat();
            VoiceGameTestProbe.serverStarted();
            schedulePlayback();
        });
        registration.registerEvent(PlayerConnectedEvent.class, event -> {
            playerConnection = event.getConnection();
            VoiceGameTestProbe.serverPlayerConnected();
            schedulePlayback();
        });
        registration.registerEvent(ClientVoicechatConnectionEvent.class, event -> {
            VoiceGameTestProbe.bindPlaybackRequester(VoiceGameTestVoicechatPlugin::requestPlayback);
            VoicechatClientApi eventApi = event.getVoicechat();
            clientApi = eventApi;
            if (event.isConnected()) {
                Minecraft.getInstance().execute(() -> {
                    enableClientReceive(eventApi);
                    VoiceGameTestProbe.clientConnectionChanged(true, !eventApi.isDisabled());
                });
            } else {
                VoiceGameTestProbe.clientConnectionChanged(false, false);
            }
        });
        registration.registerEvent(ClientReceiveSoundEvent.EntitySound.class, VoiceGameTestVoicechatPlugin::observeEntityAudio);
    }

    private static void observeEntityAudio(ClientReceiveSoundEvent.EntitySound event) {
        VoiceGameTestProbe.entityAudioReceived(event.getEntityId());
        try {
            VoiceGameTestProbe.classifyEntityAudio(classifyEntityAudio(event));
        } catch (RuntimeException failure) {
            VoiceGameTestProbe.classifyEntityAudio(VoiceGameTestProbe.FrameDisposition.GATE_REJECTED);
            LOGGER.warn("VOICE_E2E_SVC_FRAME_AUDIT_FAILED: could not classify a received entity frame.", failure);
        }
    }

    private static VoiceGameTestProbe.FrameDisposition classifyEntityAudio(ClientReceiveSoundEvent.EntitySound event) {
        // Mirror the production receive predicates; the resulting caption separately proves the production submit and segmentation path.
        if (!ChatglotRuntime.isInitialized()) {
            return VoiceGameTestProbe.FrameDisposition.GATE_REJECTED;
        }
        VoiceCaptionService captions = ChatglotRuntime.get().voiceCaptionService();
        ChatglotConfig config = ChatglotRuntime.get().configManager().get();
        if (!captions.isConfiguredForAudio(config)) {
            return VoiceGameTestProbe.FrameDisposition.GATE_REJECTED;
        }

        VoicechatClientApi api = event.getVoicechat();
        if (api.isDisabled() || api.isDisconnected()) {
            return VoiceGameTestProbe.FrameDisposition.GATE_REJECTED;
        }
        captions.setVoiceChatConnected(true);
        if (!captions.isAcceptingAudio()) {
            return VoiceGameTestProbe.FrameDisposition.GATE_REJECTED;
        }
        if (event.getId() == null) {
            return VoiceGameTestProbe.FrameDisposition.GATE_REJECTED;
        }

        var clientConfig = api.getClientConfig();
        if (!clientConfig.hasKey("voice_chat_volume")) {
            return VoiceGameTestProbe.FrameDisposition.GATE_REJECTED;
        }
        if (clientConfig.getDouble("voice_chat_volume", 1.0D) <= 0.0D) {
            return VoiceGameTestProbe.FrameDisposition.MUTED;
        }
        UUID entityId = event.getEntityId();
        if (entityId == null) {
            return VoiceGameTestProbe.FrameDisposition.GATE_REJECTED;
        }
        if (api.getVolumeConfig().getVolume(entityId) <= 0.0D) {
            return VoiceGameTestProbe.FrameDisposition.MUTED;
        }

        Minecraft client = Minecraft.getInstance();
        if (client.level == null || client.getCameraEntity() == null) {
            return VoiceGameTestProbe.FrameDisposition.GATE_REJECTED;
        }
        Entity speaker = client.level.getEntity(entityId);
        if (speaker == null) {
            return VoiceGameTestProbe.FrameDisposition.ENTITY_UNAVAILABLE;
        }
        if (!withinRange(client.getCameraEntity().getEyePosition(), speaker.getEyePosition(), event.getDistance())) {
            return VoiceGameTestProbe.FrameDisposition.OUT_OF_RANGE;
        }
        return event.getRawAudio() == null
            ? VoiceGameTestProbe.FrameDisposition.GATE_REJECTED
            : VoiceGameTestProbe.FrameDisposition.ACCEPTED;
    }

    private static boolean withinRange(Vec3 cameraEye, Vec3 speakerEye, float distance) {
        if (cameraEye == null || speakerEye == null || !Float.isFinite(distance) || distance < 0.0F) {
            return false;
        }
        double limit = distance + 1.0D;
        return cameraEye.distanceToSqr(speakerEye) <= limit * limit;
    }

    private static void requestPlayback(Path audioFile) {
        requestedAudioFile = audioFile;
        VoiceGameTestProbe.playbackStatus("requested");
        LOGGER.info("VOICE_E2E_SVC_FIXTURE_REQUEST: {}", audioFile);
        schedulePlayback();
    }

    private static void enableClientReceive(VoicechatClientApi api) {
        if (OnboardingManager.isOnboarding()) {
            OnboardingManager.finishOnboarding();
        } else if (api.isDisabled()) {
            ClientManager.getPlayerStateManager().setDisabled(false);
        }
        if (api.isDisabled()) {
            LOGGER.error("VOICE_E2E_SVC_RECEIVE_ENABLE_FAILED: the connected SVC client remains disabled.");
        } else {
            LOGGER.info("VOICE_E2E_SVC_RECEIVE_ENABLED: onboarding complete and client disabled=false.");
        }
    }

    private static void schedulePlayback() {
        if (requestedAudioFile == null) {
            return;
        }
        Minecraft client = gameClient;
        if (client == null) {
            VoiceGameTestProbe.playbackStatus("game_client_unavailable");
            LOGGER.warn("VOICE_E2E_SVC_FIXTURE_CLIENT_UNAVAILABLE");
            return;
        }
        client.execute(() -> {
            MinecraftServer server = client.getSingleplayerServer();
            if (server == null) {
                VoiceGameTestProbe.playbackStatus("singleplayer_server_unavailable");
                LOGGER.warn("VOICE_E2E_SVC_FIXTURE_SERVER_UNAVAILABLE");
                return;
            }
            LOGGER.info("VOICE_E2E_SVC_FIXTURE_SCHEDULED: serverStarted={}, playerConnected={}",
                server.isRunning(), playerConnection != null && playerConnection.isConnected());
            server.execute(VoiceGameTestVoicechatPlugin::startPlaybackOnServer);
        });
    }

    private static void startPlaybackOnServer() {
        Path audioFile = requestedAudioFile;
        VoicechatServerApi api = serverApi;
        VoicechatConnection connection = playerConnection;
        if (audioFile == null || api == null || connection == null || !connection.isConnected()) {
            VoiceGameTestProbe.playbackStatus("server_api_or_player_connection_unavailable");
            LOGGER.warn("VOICE_E2E_SVC_FIXTURE_NOT_READY: audio={}, serverApi={}, playerConnection={}, connected={}",
                audioFile, api != null, connection != null, connection != null && connection.isConnected());
            return;
        }
        AudioPlayer previous = activePlayer;
        if (previous != null && !previous.isStopped()) {
            VoiceGameTestProbe.playbackStatus("previous_player_active");
            return;
        }
        try {
            ServerPlayer player = connection.getPlayer();
            Player playerEntity = (Player) player.getEntity();
            ServerLevel level = (ServerLevel) playerEntity.level();
            Entity source = sourceEntity;
            if (source == null || source.isRemoved()) {
                EntityType<?> pigType = BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.withDefaultNamespace("pig"));
                source = pigType.create(level, EntitySpawnReason.COMMAND);
                if (source == null) {
                    VoiceGameTestProbe.playbackStatus("fixture_entity_unavailable");
                    return;
                }
                source.setPos(playerEntity.getX() + 1.0D, playerEntity.getY(), playerEntity.getZ() + 1.0D);
                source.setYRot(playerEntity.getYRot());
                source.setXRot(playerEntity.getXRot());
                ((Mob) source).setNoAi(true);
                level.addFreshEntity(source);
                sourceEntity = source;
            }
            Minecraft client = gameClient;
            MinecraftServer server = client == null ? null : client.getSingleplayerServer();
            if (client == null || server == null) {
                VoiceGameTestProbe.playbackStatus("singleplayer_server_unavailable");
                return;
            }
            boolean initializeVolume = Double.isNaN(originalEntityVolume);
            waitForClientEntity(client, server, source.getId(), source.getUUID(), audioFile, initializeVolume, 100);
        } catch (Exception failure) {
            VoiceGameTestProbe.playbackStatus("playback_failed: " + failure.getClass().getSimpleName() + ": " + failure.getMessage());
            LOGGER.error("VOICE_E2E_SVC_FIXTURE_FAILED", failure);
        }
    }

    private static void waitForClientEntity(
        Minecraft client,
        MinecraftServer server,
        int entityId,
        UUID entityUuid,
        Path audioFile,
        boolean initializeVolume,
        int attemptsRemaining
    ) {
        CompletableFuture.delayedExecutor(50, TimeUnit.MILLISECONDS).execute(() -> client.execute(() -> {
            if (client.level != null && client.level.getEntity(entityId) != null) {
                VoiceGameTestProbe.clientSourceEntityLoaded(true);
                if (initializeVolume) {
                    VoicechatClientApi api = clientApi;
                    if (api == null) {
                        VoiceGameTestProbe.playbackStatus("client_api_unavailable");
                        return;
                    }
                    originalEntityVolume = api.getVolumeConfig().getVolume(entityUuid);
                    setEntityVolumeFromTestConfig(entityUuid, 1.0D);
                }
                server.execute(() -> sendAudioOnServer(audioFile));
                return;
            }
            if (attemptsRemaining <= 1 || !server.isRunning()) {
                VoiceGameTestProbe.clientSourceEntityLoaded(false);
                VoiceGameTestProbe.playbackStatus("entity_not_loaded_client_side");
                LOGGER.error("VOICE_E2E_SVC_FIXTURE_ENTITY_NOT_LOADED: entity={} after waiting for the client spawn packet.", entityUuid);
                return;
            }
            waitForClientEntity(client, server, entityId, entityUuid, audioFile, initializeVolume, attemptsRemaining - 1);
        }));
    }

    private static void sendAudioOnServer(Path audioFile) {
        VoicechatServerApi api = serverApi;
        Entity source = sourceEntity;
        if (api == null || source == null || source.isRemoved()) {
            VoiceGameTestProbe.playbackStatus("fixture_entity_unavailable");
            return;
        }
        try {
            de.maxhenkel.voicechat.api.Entity apiSource = api.fromEntity(source);
            EntityAudioChannel channel = api.createEntityAudioChannel(UUID.randomUUID(), apiSource);
            if (channel == null) {
                VoiceGameTestProbe.playbackStatus("entity_channel_unavailable");
                return;
            }
            channel.setDistance(64.0F);
            short[] samples = readWavAs48KhzMono(audioFile);
            int expectedFrames = (samples.length + 959) / 960;
            VoiceGameTestProbe.expectedPlaybackFrames(expectedFrames);
            AtomicInteger sentFrames = new AtomicInteger();
            EntityAudioChannel countingChannel = countSentFrames(channel, sentFrames);
            AudioPlayer audioPlayer = api.createAudioPlayer(
                countingChannel, api.createEncoder(OpusEncoderMode.AUDIO), samples
            );
            audioPlayer.setOnStopped(() -> {
                VoiceGameTestProbe.playbackStatus("playback_finished");
                LOGGER.info("VOICE_E2E_SVC_FIXTURE_FINISHED: sentFrames={}, expectedFrames={}, entity={}, channel={}",
                    sentFrames.get(), expectedFrames, source.getUUID(), channel.getId());
            });
            activePlayer = audioPlayer;
            VoiceGameTestProbe.playbackStatus("playback_started");
            audioPlayer.startPlaying();
            LOGGER.info("VOICE_E2E_SVC_FIXTURE_PLAYING: entity={}, channel={}, samples={}, expectedFrames={}, distance={}",
                source.getUUID(), channel.getId(), samples.length, expectedFrames, channel.getDistance());
        } catch (Exception failure) {
            VoiceGameTestProbe.playbackStatus("playback_failed: " + failure.getClass().getSimpleName() + ": " + failure.getMessage());
            LOGGER.error("VOICE_E2E_SVC_FIXTURE_FAILED", failure);
        }
    }

    private static EntityAudioChannel countSentFrames(EntityAudioChannel channel, AtomicInteger sentFrames) {
        return (EntityAudioChannel) Proxy.newProxyInstance(
            EntityAudioChannel.class.getClassLoader(),
            new Class<?>[] {EntityAudioChannel.class},
            (proxy, method, arguments) -> {
                try {
                    Object result = method.invoke(channel, arguments);
                    if ("send".equals(method.getName()) && arguments != null && arguments.length == 1
                        && arguments[0] instanceof byte[] data && data.length > 0) {
                        sentFrames.incrementAndGet();
                        VoiceGameTestProbe.entityAudioSent();
                    }
                    return result;
                } catch (InvocationTargetException failure) {
                    throw failure.getCause();
                }
            }
        );
    }

    public static double setEntityVolumeFromTestConfig(UUID entityId, double volume) {
        VoicechatClientApi api = clientApi;
        if (api == null) {
            throw new IllegalStateException("SVC client API is unavailable.");
        }
        VoicechatClient.PLAYER_VOLUME_CONFIG.setVolume(entityId, volume, "Chatglot voice game test");
        VoicechatClient.PLAYER_VOLUME_CONFIG.saveSync();
        return api.getVolumeConfig().getVolume(entityId);
    }

    public static double originalEntityVolumeFromTestConfig() {
        return originalEntityVolume;
    }

    public static void bindClient(Minecraft client) {
        gameClient = client;
    }

    private static short[] readWavAs48KhzMono(Path path) throws Exception {
        if (!Files.isRegularFile(path)) {
            throw new IOException("Speech WAV was not found: " + path);
        }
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
    }
}

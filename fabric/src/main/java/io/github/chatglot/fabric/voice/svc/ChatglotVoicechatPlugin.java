package io.github.chatglot.fabric.voice.svc;

import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatClientApi;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.Position;
import de.maxhenkel.voicechat.api.config.ConfigAccessor;
import de.maxhenkel.voicechat.api.config.VolumeConfigAccessor;
import de.maxhenkel.voicechat.api.events.ClientReceiveSoundEvent;
import de.maxhenkel.voicechat.api.events.ClientVoicechatConnectionEvent;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.OpenALSoundEvent;
import de.maxhenkel.voicechat.api.events.VoicechatDisableEvent;
import io.github.chatglot.ChatglotRuntime;
import io.github.chatglot.config.ChatglotConfig;
import io.github.chatglot.voice.VoiceCaptionService;
import io.github.chatglot.voice.VoiceSpeaker;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ChatglotVoicechatPlugin implements VoicechatPlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger("Chatglot/VoiceChat");
    private static final String GLOBAL_VOLUME_KEY = "voice_chat_volume";
    private static final long CATEGORY_TTL_NANOS = 600_000_000_000L;
    private static final int MAX_KNOWN_CHANNELS = 512;

    private final ConcurrentHashMap<UUID, CategoryEntry> categories = new ConcurrentHashMap<>();
    private final AtomicBoolean missingApiReported = new AtomicBoolean();

    @Override
    public String getPluginId() {
        return "chatglot";
    }

    @Override
    public void initialize(VoicechatApi api) {
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        try {
            registration.registerEvent(ClientReceiveSoundEvent.EntitySound.class, this::receiveEntity);
            registration.registerEvent(ClientReceiveSoundEvent.LocationalSound.class, this::receiveLocational);
            registration.registerEvent(ClientReceiveSoundEvent.StaticSound.class, this::receiveStatic);
            registration.registerEvent(OpenALSoundEvent.Pre.class, this::observeAudioCategory);
            registration.registerEvent(ClientVoicechatConnectionEvent.class, this::connectionChanged);
            registration.registerEvent(VoicechatDisableEvent.class, this::voicechatDisabled);
        } catch (LinkageError error) {
            disableForMissingApi(error);
        }
    }

    private void receiveEntity(ClientReceiveSoundEvent.EntitySound event) {
        try {
            receive(event, VoiceSpeaker.Kind.ENTITY, event.getEntityId(), event.getDistance(), null);
        } catch (LinkageError error) {
            disableForMissingApi(error);
        } catch (RuntimeException error) {
            LOGGER.debug("Could not inspect an entity voice frame", error);
        }
    }

    private void receiveLocational(ClientReceiveSoundEvent.LocationalSound event) {
        try {
            Position position = event.getPosition();
            receive(event, VoiceSpeaker.Kind.LOCATIONAL, null, event.getDistance(), position);
        } catch (LinkageError error) {
            disableForMissingApi(error);
        } catch (RuntimeException error) {
            LOGGER.debug("Could not inspect a locational voice frame", error);
        }
    }

    private void receiveStatic(ClientReceiveSoundEvent.StaticSound event) {
        try {
            receive(event, VoiceSpeaker.Kind.STATIC, null, Float.NaN, null);
        } catch (LinkageError error) {
            disableForMissingApi(error);
        } catch (RuntimeException error) {
            LOGGER.debug("Could not inspect a static voice frame", error);
        }
    }

    private void receive(
        ClientReceiveSoundEvent event,
        VoiceSpeaker.Kind kind,
        UUID entityId,
        float distance,
        Position position
    ) {
        if (!ChatglotRuntime.isInitialized()) {
            return;
        }
        ChatglotRuntime runtime = ChatglotRuntime.get();
        VoiceCaptionService captions = runtime.voiceCaptionService();
        ChatglotConfig config = runtime.configManager().get();
        if (!captions.isConfiguredForAudio(config)) {
            return;
        }

        VoicechatClientApi api = event.getVoicechat();
        if (api.isDisabled() || api.isDisconnected()) {
            captions.markVoiceChatDisconnectedFromAudioThread();
            return;
        }
        captions.setVoiceChatConnected(true);
        if (!captions.isAcceptingAudio()) {
            return;
        }
        UUID channelId = event.getId();
        if (channelId == null) {
            return;
        }

        ConfigAccessor clientConfig = api.getClientConfig();
        if (!clientConfig.hasKey(GLOBAL_VOLUME_KEY)) {
            throw new LinkageError("Simple Voice Chat does not expose voice_chat_volume through its API");
        }
        if (clientConfig.getDouble(GLOBAL_VOLUME_KEY, 1.0D) <= 0.0D) {
            captions.recordMutedAudioFrame();
            captions.discardChannel(channelId.toString());
            return;
        }

        VolumeConfigAccessor volumeConfig = api.getVolumeConfig();
        Entity speakerEntity = null;
        if (kind == VoiceSpeaker.Kind.ENTITY) {
            if (entityId == null) {
                captions.discardChannel(channelId.toString());
                return;
            }
            if (volumeConfig.getVolume(entityId) <= 0.0D) {
                captions.recordMutedAudioFrame();
                captions.discardChannel(channelId.toString());
                return;
            }
            Minecraft client = Minecraft.getInstance();
            if (client.level == null || client.getCameraEntity() == null) {
                captions.discardChannel(channelId.toString());
                return;
            }
            speakerEntity = client.level.getEntity(entityId);
            if (speakerEntity == null || !withinRange(client.getCameraEntity().getEyePosition(), speakerEntity.getEyePosition(), distance)) {
                captions.recordOutOfRangeAudioFrame();
                captions.discardChannel(channelId.toString());
                return;
            }
        } else if (kind == VoiceSpeaker.Kind.LOCATIONAL) {
            CategoryEntry category = categories.get(channelId);
            if (category == null || category.category == null) {
                captions.discardChannel(channelId.toString());
                return;
            }
            if (volumeConfig.getCategoryVolume(category.category) <= 0.0D) {
                captions.recordMutedAudioFrame();
                captions.discardChannel(channelId.toString());
                return;
            }
            Minecraft client = Minecraft.getInstance();
            if (position == null || client.getCameraEntity() == null
                || !withinRange(client.getCameraEntity().getEyePosition(), position.getX(), position.getY(), position.getZ(), distance)) {
                captions.recordOutOfRangeAudioFrame();
                captions.discardChannel(channelId.toString());
                return;
            }
        } else {
            CategoryEntry category = categories.get(channelId);
            if (category == null || category.category == null) {
                captions.discardChannel(channelId.toString());
                return;
            }
            if (volumeConfig.getCategoryVolume(category.category) <= 0.0D) {
                captions.recordMutedAudioFrame();
                captions.discardChannel(channelId.toString());
                return;
            }
        }

        short[] audio = event.getRawAudio();
        if (audio == null) {
            captions.discardChannel(channelId.toString());
            return;
        }
        String label = speakerEntity == null ? VoiceSpeaker.UNKNOWN_LABEL : speakerEntity.getName().getString();
        VoiceSpeaker speaker = new VoiceSpeaker(channelId.toString(), entityId, kind, label);
        captions.submitFrame(config, speaker, audio);
    }

    private void observeAudioCategory(OpenALSoundEvent.Pre event) {
        try {
            UUID channelId = event.getChannelId();
            if (channelId == null) {
                return;
            }
            String category = event.getCategory();
            if (category == null) {
                categories.remove(channelId);
            } else {
                categories.put(channelId, new CategoryEntry(category, System.nanoTime()));
            }
            if (categories.size() > MAX_KNOWN_CHANNELS) {
                long cutoff = System.nanoTime() - CATEGORY_TTL_NANOS;
                categories.entrySet().removeIf(entry -> entry.getValue().updatedAtNanos < cutoff);
            }
        } catch (LinkageError error) {
            disableForMissingApi(error);
        } catch (RuntimeException error) {
            LOGGER.debug("Could not inspect a Simple Voice Chat audio category", error);
        }
    }

    private void connectionChanged(ClientVoicechatConnectionEvent event) {
        try {
            if (!ChatglotRuntime.isInitialized()) {
                return;
            }
            boolean connected = event.isConnected();
            ChatglotRuntime.get().voiceCaptionService().setVoiceChatConnected(connected);
            if (!connected) {
                categories.clear();
            }
        } catch (LinkageError error) {
            disableForMissingApi(error);
        }
    }

    private void voicechatDisabled(VoicechatDisableEvent event) {
        try {
            if (!ChatglotRuntime.isInitialized()) {
                return;
            }
            if (event.isDisabled()) {
                ChatglotRuntime.get().voiceCaptionService().setVoiceChatConnected(false);
                categories.clear();
            } else {
                VoicechatClientApi api = event.getVoicechat();
                ChatglotRuntime.get().voiceCaptionService().setVoiceChatConnected(!api.isDisconnected());
            }
        } catch (LinkageError error) {
            disableForMissingApi(error);
        }
    }

    private void disableForMissingApi(LinkageError error) {
        if (missingApiReported.compareAndSet(false, true)) {
            LOGGER.warn("Voice captions disabled because this Simple Voice Chat version lacks a required public API method", error);
            if (ChatglotRuntime.isInitialized()) {
                ChatglotRuntime.get().voiceCaptionService().disableForUnsupportedVoiceApi();
            }
        }
    }

    private static boolean withinRange(Vec3 firstEye, Vec3 secondEye, float distance) {
        if (!Float.isFinite(distance) || distance < 0.0F) {
            return false;
        }
        return withinRange(firstEye, secondEye.x, secondEye.y, secondEye.z, distance);
    }

    private static boolean withinRange(Vec3 cameraEye, double x, double y, double z, float distance) {
        if (cameraEye == null || !Float.isFinite(distance) || distance < 0.0F) {
            return false;
        }
        double dx = cameraEye.x - x;
        double dy = cameraEye.y - y;
        double dz = cameraEye.z - z;
        double limit = distance + 1.0D;
        return dx * dx + dy * dy + dz * dz <= limit * limit;
    }

    private record CategoryEntry(String category, long updatedAtNanos) {
    }
}

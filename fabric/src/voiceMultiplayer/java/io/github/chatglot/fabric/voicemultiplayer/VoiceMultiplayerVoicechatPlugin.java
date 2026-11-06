package io.github.chatglot.fabric.voicemultiplayer;

import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.audiochannel.AudioPlayer;
import de.maxhenkel.voicechat.api.events.ClientReceiveSoundEvent;
import de.maxhenkel.voicechat.api.events.ClientSoundEvent;
import de.maxhenkel.voicechat.api.events.ClientVoicechatConnectionEvent;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.MergeClientSoundEvent;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class VoiceMultiplayerVoicechatPlugin implements VoicechatPlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger("Chatglot/VoiceMultiplayer");
    private static final int FRAME_SAMPLES = 960;
    private static final AtomicReference<Playback> ACTIVE_PLAYBACK = new AtomicReference<>();
    private static final ArrayDeque<VoiceMultiplayerHarnessClient.CaseSpec> QUEUE = new ArrayDeque<>();
    private static volatile String loadedCases = "";
    private static volatile long nextClipAtNanos;
    private static volatile String readyCaseId = "";
    private static volatile boolean queueReady;
    private static volatile long lastReadNanos;

    public static void registerClientTick() {
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK
            .register(VoiceMultiplayerVoicechatPlugin::clientTick);
    }

    @Override
    public String getPluginId() {
        return "chatglot_voice_multiplayer_harness";
    }

    @Override
    public void initialize(VoicechatApi api) {
        LOGGER.info("VOICE_MULTIPLAYER_VOICECHAT_PLUGIN_READY: role={}",
            VoiceMultiplayerHarnessClient.isSpeaker() ? "speaker" : "listener");
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        registration.registerEvent(ClientVoicechatConnectionEvent.class, event -> {
            VoiceMultiplayerHarnessClient.setVoiceChatConnected(event.isConnected());
            if (event.isConnected()) {
                readyCaseId = "";
                LOGGER.info("VOICE_MULTIPLAYER_SVC_CONNECTED");
            }
        });
        registration.registerEvent(ClientReceiveSoundEvent.EntitySound.class, event -> {
            if (VoiceMultiplayerHarnessClient.isListener()) {
                VoiceMultiplayerHarnessClient.receivedEntityAudio(event.getEntityId(), event.getRawAudio());
            }
        });
        registration.registerEvent(MergeClientSoundEvent.class, this::mergeAudio);
        registration.registerEvent(ClientSoundEvent.class, this::clientSound);
    }

    private void mergeAudio(MergeClientSoundEvent event) {
        if (!VoiceMultiplayerHarnessClient.isSpeaker()) {
            return;
        }
        Playback playback = ACTIVE_PLAYBACK.get();
        if (playback == null || playback.finishedBeforeClientEvent) {
            return;
        }
        int offset = playback.offset.getAndAdd(FRAME_SAMPLES);
        if (offset >= playback.samples.length) {
            playback.finishedBeforeClientEvent = true;
            return;
        }
        short[] frame = new short[FRAME_SAMPLES];
        int length = Math.min(FRAME_SAMPLES, playback.samples.length - offset);
        System.arraycopy(playback.samples, offset, frame, 0, length);
        event.mergeAudio(frame);
        playback.mergedFrames.incrementAndGet();
        if (offset == 0) {
            playback.firstFrameAtNanos = System.nanoTime();
            LOGGER.info("VOICE_MULTIPLAYER_MERGE_FIRST_FRAME: id={}", playback.spec.id());
        }
        if (offset + length >= playback.samples.length) {
            playback.finishedBeforeClientEvent = true;
            playback.lastFrameAtNanos = System.nanoTime();
            LOGGER.info("VOICE_MULTIPLAYER_MERGE_LAST_FRAME: id={}, mergedFrames={}",
                playback.spec.id(), playback.mergedFrames.get());
        }
    }

    private void clientSound(ClientSoundEvent event) {
        if (!VoiceMultiplayerHarnessClient.isSpeaker()) {
            return;
        }
        Playback playback = ACTIVE_PLAYBACK.get();
        if (playback == null) {
            return;
        }
        int clientSoundFrames = playback.clientSoundFrames.incrementAndGet();
        if (clientSoundFrames == 1) {
            LOGGER.info("VOICE_MULTIPLAYER_CLIENT_SOUND_FIRST_FRAME: id={}", playback.spec.id());
        }
        if (!playback.finishedBeforeClientEvent || playback.completionLogged) {
            return;
        }
        playback.completionLogged = true;
        int frameCount = playback.mergedFrames.get();
        long audioMillis = frameCount * 20L;
        LOGGER.info("VOICE_MULTIPLAYER_SPEAKER_COMPLETE: id={}, mergedFrames={}, clientSoundEvents={}, "
                + "audioMs={}, streamMs={}, lastFrameNano={}",
            playback.spec.id(), frameCount, playback.clientSoundFrames.get(), audioMillis,
            (playback.lastFrameAtNanos - playback.firstFrameAtNanos) / 1_000_000L, playback.lastFrameAtNanos);
        ACTIVE_PLAYBACK.compareAndSet(playback, null);
        nextClipAtNanos = System.nanoTime() + playback.spec.gapAfterMillis() * 1_000_000L;
    }

    private static void clientTick(net.minecraft.client.Minecraft client) {
        if (!VoiceMultiplayerHarnessClient.isSpeaker() || !VoiceMultiplayerHarnessClient.isVoiceChatConnected()
            || client.level == null || client.player == null) {
            return;
        }
        long now = System.nanoTime();
        if (now - lastReadNanos >= 200_000_000L) {
            lastReadNanos = now;
            reloadCasesIfChanged();
        }
        if (ACTIVE_PLAYBACK.get() != null) {
            return;
        }
        VoiceMultiplayerHarnessClient.CaseSpec next;
        synchronized (QUEUE) {
            next = QUEUE.peekFirst();
        }
        if (next == null || now < nextClipAtNanos) {
            return;
        }
        if (!queueReady) {
            readyCaseId = readReadyCaseId();
            if (!next.id().equals(readyCaseId)) {
                return;
            }
            queueReady = true;
        }
        try {
            Playback playback = new Playback(next, readPcm48kMono(next.audio()));
            if (playback.samples.length == 0) {
                throw new IOException("The WAV contains no samples");
            }
            synchronized (QUEUE) {
                if (QUEUE.peekFirst() != next) {
                    return;
                }
                QUEUE.removeFirst();
            }
            ACTIVE_PLAYBACK.set(playback);
            LOGGER.info("VOICE_MULTIPLAYER_SPEAKER_START: id={}, file={}, samples={}, expectedFrames={}, "
                    + "durationMs={}, microphone=synthetic-silence, inputEvent=MergeClientSoundEvent",
                next.id(), next.audio(), playback.samples.length,
                (playback.samples.length + FRAME_SAMPLES - 1) / FRAME_SAMPLES,
                playback.samples.length * 1_000L / 48_000L);
        } catch (IOException failure) {
            LOGGER.error("VOICE_MULTIPLAYER_SPEAKER_AUDIO_FAILED: id={}, file={}", next.id(), next.audio(), failure);
            synchronized (QUEUE) {
                QUEUE.removeFirstOccurrence(next);
            }
        }
    }

    private static void reloadCasesIfChanged() {
        Path caseFile = VoiceMultiplayerHarnessClient.caseFile();
        if (caseFile == null || !Files.isRegularFile(caseFile)) {
            return;
        }
        try {
            String contents = Files.readString(caseFile, java.nio.charset.StandardCharsets.UTF_8);
            if (contents.equals(loadedCases)) {
                return;
            }
            loadedCases = contents;
            List<VoiceMultiplayerHarnessClient.CaseSpec> cases = VoiceMultiplayerHarnessClient.readCases(caseFile);
            synchronized (QUEUE) {
                QUEUE.clear();
                QUEUE.addAll(cases);
            }
            readyCaseId = "";
            queueReady = false;
            nextClipAtNanos = System.nanoTime();
            LOGGER.info("VOICE_MULTIPLAYER_SPEAKER_QUEUE: ids={}", cases.stream().map(VoiceMultiplayerHarnessClient.CaseSpec::id).toList());
        } catch (IOException failure) {
            LOGGER.warn("VOICE_MULTIPLAYER_CASE_FILE_ERROR: {}", failure.toString());
        }
    }

    private static String readReadyCaseId() {
        Path readyFile = VoiceMultiplayerHarnessClient.readyFile();
        if (readyFile == null || !Files.isRegularFile(readyFile)) {
            return "";
        }
        try {
            return Files.readString(readyFile, java.nio.charset.StandardCharsets.UTF_8).trim();
        } catch (IOException failure) {
            return "";
        }
    }

    private static short[] readPcm48kMono(Path path) throws IOException {
        try (AudioInputStream stream = AudioSystem.getAudioInputStream(path.toFile())) {
            AudioFormat format = stream.getFormat();
            if (format.getSampleRate() != 48_000.0F || format.getSampleSizeInBits() != 16
                || format.getChannels() != 1 || format.getEncoding() != AudioFormat.Encoding.PCM_SIGNED
                || format.isBigEndian()) {
                throw new IOException("Expected 48 kHz mono 16-bit little-endian PCM WAV, got " + format);
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            stream.transferTo(bytes);
            byte[] data = bytes.toByteArray();
            short[] samples = new short[data.length / 2];
            for (int index = 0; index < samples.length; index++) {
                int low = data[index * 2] & 0xff;
                int high = data[index * 2 + 1] << 8;
                samples[index] = (short) (high | low);
            }
            return samples;
        } catch (javax.sound.sampled.UnsupportedAudioFileException failure) {
            throw new IOException("Unsupported audio file " + path, failure);
        }
    }

    private static final class Playback {
        private final VoiceMultiplayerHarnessClient.CaseSpec spec;
        private final short[] samples;
        private final AtomicInteger offset = new AtomicInteger();
        private final AtomicInteger mergedFrames = new AtomicInteger();
        private final AtomicInteger clientSoundFrames = new AtomicInteger();
        private volatile long firstFrameAtNanos;
        private volatile long lastFrameAtNanos;
        private volatile boolean finishedBeforeClientEvent;
        private volatile boolean completionLogged;

        private Playback(VoiceMultiplayerHarnessClient.CaseSpec spec, short[] samples) {
            this.spec = spec;
            this.samples = samples;
        }
    }
}

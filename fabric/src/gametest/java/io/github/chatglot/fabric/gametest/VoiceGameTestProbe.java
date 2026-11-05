package io.github.chatglot.fabric.gametest;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Shared observations between the client game test and the optional SVC plugin fixture. */
public final class VoiceGameTestProbe {
    @FunctionalInterface
    interface PlaybackRequester {
        void request(Path audioFile);
    }

    private static final AtomicInteger ENTITY_AUDIO_FRAMES = new AtomicInteger();
    private static final AtomicInteger ENTITY_AUDIO_SENT_FRAMES = new AtomicInteger();
    private static final AtomicInteger ACCEPTED_FRAMES = new AtomicInteger();
    private static final AtomicInteger MUTED_FRAMES = new AtomicInteger();
    private static final AtomicInteger OUT_OF_RANGE_FRAMES = new AtomicInteger();
    private static final AtomicInteger UNAVAILABLE_ENTITY_FRAMES = new AtomicInteger();
    private static final AtomicInteger GATE_REJECTED_FRAMES = new AtomicInteger();
    private static final AtomicReference<UUID> RECEIVED_ENTITY_ID = new AtomicReference<>();
    private static volatile int expectedPlaybackFrames;
    private static volatile boolean clientSourceEntityLoaded;
    private static volatile boolean pluginInitialized;
    private static volatile boolean serverApiInitialized;
    private static volatile boolean serverStarted;
    private static volatile boolean serverPlayerConnected;
    private static volatile boolean clientConnected;
    private static volatile boolean clientReceiveEnabled;
    private static volatile String playbackStatus = "not_requested";
    private static volatile PlaybackRequester playbackRequester;

    private VoiceGameTestProbe() {
    }

    static void pluginInitialized(boolean serverApiAvailable) {
        pluginInitialized = true;
        serverApiInitialized |= serverApiAvailable;
    }

    static void serverStarted() {
        serverStarted = true;
    }

    static void serverPlayerConnected() {
        serverPlayerConnected = true;
    }

    static void clientConnectionChanged(boolean connected, boolean receiveEnabled) {
        clientConnected = connected;
        clientReceiveEnabled = connected && receiveEnabled;
    }

    static void entityAudioReceived(UUID entityId) {
        RECEIVED_ENTITY_ID.set(entityId);
        ENTITY_AUDIO_FRAMES.incrementAndGet();
    }

    static void entityAudioSent() {
        ENTITY_AUDIO_SENT_FRAMES.incrementAndGet();
    }

    static void classifyEntityAudio(FrameDisposition disposition) {
        switch (disposition) {
            case ACCEPTED -> ACCEPTED_FRAMES.incrementAndGet();
            case MUTED -> MUTED_FRAMES.incrementAndGet();
            case OUT_OF_RANGE -> OUT_OF_RANGE_FRAMES.incrementAndGet();
            case ENTITY_UNAVAILABLE -> UNAVAILABLE_ENTITY_FRAMES.incrementAndGet();
            case GATE_REJECTED -> GATE_REJECTED_FRAMES.incrementAndGet();
        }
    }

    static void expectedPlaybackFrames(int value) {
        expectedPlaybackFrames = value;
    }

    static void clientSourceEntityLoaded(boolean value) {
        clientSourceEntityLoaded = value;
    }

    static void playbackStatus(String value) {
        playbackStatus = value;
    }

    static void bindPlaybackRequester(PlaybackRequester requester) {
        playbackRequester = requester;
    }

    static void resetPlaybackObservations() {
        ENTITY_AUDIO_FRAMES.set(0);
        ENTITY_AUDIO_SENT_FRAMES.set(0);
        ACCEPTED_FRAMES.set(0);
        MUTED_FRAMES.set(0);
        OUT_OF_RANGE_FRAMES.set(0);
        UNAVAILABLE_ENTITY_FRAMES.set(0);
        GATE_REJECTED_FRAMES.set(0);
        RECEIVED_ENTITY_ID.set(null);
        expectedPlaybackFrames = 0;
        clientSourceEntityLoaded = false;
        playbackStatus = "not_requested";
    }

    public static boolean pluginInitialized() {
        return pluginInitialized;
    }

    public static boolean serverApiInitialized() {
        return serverApiInitialized;
    }

    public static boolean serverStartedFlag() {
        return serverStarted;
    }

    public static boolean serverPlayerConnectedFlag() {
        return serverPlayerConnected;
    }

    public static boolean clientConnected() {
        return clientConnected;
    }

    public static boolean clientReceiveEnabled() {
        return clientReceiveEnabled;
    }

    public static int entityAudioFrameCount() {
        return ENTITY_AUDIO_FRAMES.get();
    }

    public static int entityAudioSentFrameCount() {
        return ENTITY_AUDIO_SENT_FRAMES.get();
    }

    public static int expectedPlaybackFrameCount() {
        return expectedPlaybackFrames;
    }

    public static boolean clientSourceEntityLoaded() {
        return clientSourceEntityLoaded;
    }

    public static int acceptedFrameCount() {
        return ACCEPTED_FRAMES.get();
    }

    public static int mutedFrameCount() {
        return MUTED_FRAMES.get();
    }

    public static int outOfRangeFrameCount() {
        return OUT_OF_RANGE_FRAMES.get();
    }

    public static int unavailableEntityFrameCount() {
        return UNAVAILABLE_ENTITY_FRAMES.get();
    }

    public static int gateRejectedFrameCount() {
        return GATE_REJECTED_FRAMES.get();
    }

    public static UUID receivedEntityId() {
        return RECEIVED_ENTITY_ID.get();
    }

    public static String playbackStatus() {
        return playbackStatus;
    }

    public static boolean requestPlayback(Path audioFile) {
        PlaybackRequester requester = playbackRequester;
        if (requester == null) {
            return false;
        }
        requester.request(audioFile);
        return true;
    }

    enum FrameDisposition {
        ACCEPTED,
        MUTED,
        OUT_OF_RANGE,
        ENTITY_UNAVAILABLE,
        GATE_REJECTED
    }
}

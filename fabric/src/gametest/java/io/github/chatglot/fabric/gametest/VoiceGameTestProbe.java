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
    private static final AtomicReference<UUID> RECEIVED_ENTITY_ID = new AtomicReference<>();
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

    static void playbackStatus(String value) {
        playbackStatus = value;
    }

    static void bindPlaybackRequester(PlaybackRequester requester) {
        playbackRequester = requester;
    }

    static void resetPlaybackObservations() {
        ENTITY_AUDIO_FRAMES.set(0);
        RECEIVED_ENTITY_ID.set(null);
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
}

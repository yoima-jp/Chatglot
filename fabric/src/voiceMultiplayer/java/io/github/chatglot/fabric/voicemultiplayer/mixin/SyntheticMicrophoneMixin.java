package io.github.chatglot.fabric.voicemultiplayer.mixin;

import de.maxhenkel.voicechat.voice.client.microphone.Microphone;
import de.maxhenkel.voicechat.voice.client.microphone.MicrophoneManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(MicrophoneManager.class)
abstract class SyntheticMicrophoneMixin {
    private static final Logger LOGGER = LoggerFactory.getLogger("Chatglot/VoiceMultiplayer");

    @Inject(method = "createMicrophone", at = @At("HEAD"), cancellable = true)
    private static void chatglot$useSilentSyntheticMicrophone(CallbackInfoReturnable<Microphone> callback) {
        if (Boolean.getBoolean("chatglot.voice.multiplayer.fake-microphone")) {
            LOGGER.info("VOICE_MULTIPLAYER_SYNTHETIC_MICROPHONE: installed=true, deviceAccess=false");
            SilentSyntheticMicrophone microphone = new SilentSyntheticMicrophone();
            microphone.open();
            callback.setReturnValue(microphone);
        }
    }

    private static final class SilentSyntheticMicrophone implements Microphone {
        private final java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        private boolean open;
        private boolean started;
        private long nextFrameNanos;

        @Override
        public void open() {
            open = true;
        }

        @Override
        public void start() {
            started = true;
            nextFrameNanos = System.nanoTime();
        }

        @Override
        public void stop() {
            started = false;
        }

        @Override
        public void close() {
            started = false;
            open = false;
        }

        @Override
        public boolean isOpen() {
            return open;
        }

        @Override
        public boolean isStarted() {
            return started;
        }

        @Override
        public int available() {
            if (!open || !started) {
                return 0;
            }
            long waitNanos = nextFrameNanos - System.nanoTime();
            if (waitNanos > 0L) {
                try {
                    long millis = waitNanos / 1_000_000L;
                    int nanos = (int) (waitNanos % 1_000_000L);
                    Thread.sleep(millis, nanos);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return 0;
                }
            }
            nextFrameNanos = Math.max(nextFrameNanos + 20_000_000L, System.nanoTime());
            return 960;
        }

        @Override
        public short[] read() {
            int count = reads.incrementAndGet();
            if (count == 1 || count % 5_000 == 0) {
                LOGGER.info("VOICE_MULTIPLAYER_SYNTHETIC_MICROPHONE_READS: frames={}", count);
            }
            return new short[960];
        }
    }
}

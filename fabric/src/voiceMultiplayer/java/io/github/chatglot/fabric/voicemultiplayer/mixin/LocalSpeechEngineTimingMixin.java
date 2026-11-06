package io.github.chatglot.fabric.voicemultiplayer.mixin;

import io.github.chatglot.fabric.voicemultiplayer.VoiceMultiplayerHarnessClient;
import io.github.chatglot.voice.local.LocalSpeechEngine;
import io.github.chatglot.voice.local.LocalTranscript;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LocalSpeechEngine.class)
abstract class LocalSpeechEngineTimingMixin {
    @Unique
    private static final ThreadLocal<Long> chatglot$recognitionStartedAt = new ThreadLocal<>();

    @Inject(method = "transcribeOnEngineThread", at = @At("HEAD"))
    private void chatglot$startRecognitionTimer(
        float[] samples,
        String languageHint,
        CallbackInfoReturnable<LocalTranscript> callback
    ) {
        chatglot$recognitionStartedAt.set(System.nanoTime());
    }

    @Inject(method = "transcribeOnEngineThread", at = @At("RETURN"))
    private void chatglot$finishRecognitionTimer(
        float[] samples,
        String languageHint,
        CallbackInfoReturnable<LocalTranscript> callback
    ) {
        Long startedAt = chatglot$recognitionStartedAt.get();
        chatglot$recognitionStartedAt.remove();
        if (startedAt != null) {
            LocalTranscript transcript = callback.getReturnValue();
            VoiceMultiplayerHarnessClient.recordRecognition(
                transcript == null ? "" : transcript.text(),
                startedAt,
                System.nanoTime() - startedAt,
                samples.length
            );
        }
    }
}

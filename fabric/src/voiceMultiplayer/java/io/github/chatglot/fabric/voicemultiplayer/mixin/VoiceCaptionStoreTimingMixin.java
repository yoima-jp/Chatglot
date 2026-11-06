package io.github.chatglot.fabric.voicemultiplayer.mixin;

import io.github.chatglot.fabric.voicemultiplayer.VoiceMultiplayerHarnessClient;
import io.github.chatglot.voice.VoiceCaption;
import io.github.chatglot.voice.VoiceCaptionStore;
import io.github.chatglot.voice.VoiceUtterance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(VoiceCaptionStore.class)
abstract class VoiceCaptionStoreTimingMixin {
    @Inject(method = "add", at = @At("RETURN"))
    private void chatglot$recordTranscriptDisplay(
        VoiceUtterance utterance,
        String originalText,
        String sourceLanguage,
        VoiceCaption.State state,
        CallbackInfoReturnable<VoiceCaption> callback
    ) {
        VoiceMultiplayerHarnessClient.recordCaptionAdded(callback.getReturnValue(), System.nanoTime());
    }

    @Inject(method = "complete", at = @At("RETURN"))
    private void chatglot$recordTranslationDisplay(
        long utteranceId,
        String translatedText,
        VoiceCaption.State state,
        CallbackInfo callback
    ) {
        VoiceMultiplayerHarnessClient.recordCaptionUpdated(utteranceId, translatedText, state, System.nanoTime());
    }
}

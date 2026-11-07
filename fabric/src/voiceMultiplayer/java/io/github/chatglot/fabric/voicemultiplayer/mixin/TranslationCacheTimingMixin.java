package io.github.chatglot.fabric.voicemultiplayer.mixin;

import io.github.chatglot.fabric.voicemultiplayer.VoiceMultiplayerHarnessClient;
import io.github.chatglot.translation.TranslationCache;
import java.util.Optional;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(TranslationCache.class)
abstract class TranslationCacheTimingMixin {
    @Inject(method = "get", at = @At("RETURN"))
    private void chatglot$recordTranslationCacheLookup(
        TranslationCache.Key key,
        int requestedMaxEntries,
        CallbackInfoReturnable<Optional<TranslationCache.Entry>> callback
    ) {
        VoiceMultiplayerHarnessClient.recordTranslationCacheLookup(
            key.text(), callback.getReturnValue().isPresent()
        );
    }
}

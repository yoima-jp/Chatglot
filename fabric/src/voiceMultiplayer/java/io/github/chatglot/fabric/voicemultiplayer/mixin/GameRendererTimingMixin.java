package io.github.chatglot.fabric.voicemultiplayer.mixin;

import io.github.chatglot.fabric.voicemultiplayer.VoiceMultiplayerHarnessClient;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class GameRendererTimingMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void chatglot$recordFrameInterval(CallbackInfo callbackInfo) {
        VoiceMultiplayerHarnessClient.recordFrameTime(System.nanoTime());
    }
}

package io.github.chatglot.fabric.voicemultiplayer.mixin;

import io.github.chatglot.fabric.VoiceCaptionController;
import io.github.chatglot.fabric.voicemultiplayer.VoiceMultiplayerHarnessClient;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(VoiceCaptionController.class)
abstract class VoiceCaptionControllerTimingMixin {
    @Inject(method = "render", at = @At("TAIL"))
    private void chatglot$recordHudSubmission(GuiGraphicsExtractor graphics, CallbackInfo callbackInfo) {
        VoiceMultiplayerHarnessClient.recordHudRender();
    }
}

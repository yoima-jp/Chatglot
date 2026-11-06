package io.github.chatglot.fabric.voicemultiplayer.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.chatglot.fabric.voice.VoiceCaptionRenderData;
import io.github.chatglot.fabric.voice.VoiceCaptionRenderer;
import io.github.chatglot.fabric.voicemultiplayer.VoiceMultiplayerHarnessClient;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(VoiceCaptionRenderer.class)
abstract class VoiceCaptionRendererTimingMixin {
    @Inject(method = "submit", at = @At("TAIL"))
    private static void chatglot$recordAboveHeadSubmission(
        AvatarRenderState state,
        VoiceCaptionRenderData data,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        CameraRenderState camera,
        CallbackInfo callbackInfo
    ) {
        if (data != null) {
            VoiceMultiplayerHarnessClient.recordAboveHeadRender(data.captions());
        }
    }
}

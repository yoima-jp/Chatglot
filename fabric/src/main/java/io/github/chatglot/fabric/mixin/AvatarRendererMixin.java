package io.github.chatglot.fabric.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.chatglot.fabric.voice.VoiceCaptionRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.entity.Avatar;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AvatarRenderer.class)
public abstract class AvatarRendererMixin {
    @Inject(
        method = "extractRenderState(Lnet/minecraft/world/entity/Avatar;Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;F)V",
        at = @At("TAIL")
    )
    private void chatglot$copyVoiceCaptions(Avatar entity, AvatarRenderState state, float partialTick, CallbackInfo callbackInfo) {
        // Render states are extracted before submission, so carry a synchronized store snapshot across that boundary.
        VoiceCaptionRenderer.setRenderData(state, VoiceCaptionRenderer.extract(entity, state, partialTick));
    }

    @Inject(
        method = "submitNameDisplay(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
        at = @At("TAIL")
    )
    private void chatglot$submitVoiceCaptions(
        AvatarRenderState state,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        CameraRenderState camera,
        CallbackInfo callbackInfo
    ) {
        VoiceCaptionRenderer.submit(
            state,
            VoiceCaptionRenderer.getRenderData(state),
            poseStack,
            collector,
            camera
        );
    }
}

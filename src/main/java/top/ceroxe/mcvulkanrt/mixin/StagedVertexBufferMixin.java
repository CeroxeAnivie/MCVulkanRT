package top.ceroxe.mcvulkanrt.mixin;

import java.util.List;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.capture.RtPreparedGeometryCapture;

/** Copies final CPU vertices after builders close and before upload frees their slices. */
@Mixin(StagedVertexBuffer.class)
abstract class StagedVertexBufferMixin {
    @Shadow @Final private List<StagedVertexBuffer.Draw> draws;

    @Inject(
            method = "upload",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/StagedVertexBuffer;finishLastVertexBuilder()V",
                    shift = At.Shift.AFTER
            )
    )
    private void mcvulkanrt$capturePreparedDraws(CallbackInfo callback) {
        RtPreparedGeometryCapture.captureUploadedDraws(draws);
    }
}

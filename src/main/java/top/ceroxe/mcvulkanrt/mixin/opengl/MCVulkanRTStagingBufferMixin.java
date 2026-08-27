package top.ceroxe.mcvulkanrt.mixin.opengl;

import java.nio.ByteBuffer;
import com.mojang.blaze3d.vertex.StagingBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;

/** Publishes exact persistent-staging append ranges without copying bytes. */
@Mixin(value = StagingBuffer.class, remap = false)
public abstract class MCVulkanRTStagingBufferMixin {
    @Inject(method = "tryAppend", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$stagingAppend(ByteBuffer source,
            CallbackInfoReturnable<StagingBuffer.BufferHandle> callback) {
        BorrowedCaptureRuntime.get().stagingAppend(callback.getReturnValue());
    }
}

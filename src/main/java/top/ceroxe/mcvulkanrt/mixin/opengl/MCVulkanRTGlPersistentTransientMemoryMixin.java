package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;
import top.ceroxe.mcvulkanrt.capture.BorrowedMappedViewState;

@Mixin(targets = "com.mojang.blaze3d.opengl.GlTransientMemory$PersistentMapping", remap = false)
public abstract class MCVulkanRTGlPersistentTransientMemoryMixin {
    @Inject(method = "allocateStaging", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$stagingAllocated(long size, long alignment, int usage, long minimumAllocation,
            long elementSize, CallbackInfoReturnable<GpuBufferSlice.MappedView> callback) {
        markMappedAllocation(callback.getReturnValue());
    }

    @Inject(method = "allocateGpuMapped", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$mappedGpuAllocated(long size, long alignment, int usage, long minimumAllocation,
            long elementSize, CallbackInfoReturnable<GpuBufferSlice.MappedView> callback) {
        markMappedAllocation(callback.getReturnValue());
    }

    @Inject(method = "allocateGpu", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$gpuAllocated(long size, long alignment, int usage, long minimumAllocation,
            long elementSize, CallbackInfoReturnable<GpuBufferSlice> callback) {
        BorrowedCaptureRuntime.get().transientSliceAllocated(callback.getReturnValue(), false);
    }

    private static void markMappedAllocation(GpuBufferSlice.MappedView mappedView) {
        ((BorrowedMappedViewState)(Object)mappedView).mcvulkanrt$markWritable();
        BorrowedCaptureRuntime.get().transientSliceAllocated(mappedView.slice(), true);
    }
}

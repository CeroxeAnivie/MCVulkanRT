package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.opengl.GlBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import java.nio.ByteBuffer;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;
import top.ceroxe.mcvulkanrt.capture.BorrowedMappedViewState;

@Mixin(targets = "com.mojang.blaze3d.opengl.GlTransientMemory$Fallback", remap = false)
public abstract class MCVulkanRTGlFallbackTransientMemoryMixin {
    @Inject(method = "allocateStaging", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$stagingAllocated(long size, long alignment, int usage, long minimumAllocation,
            long elementSize, CallbackInfoReturnable<GpuBufferSlice.MappedView> callback) {
        GpuBufferSlice.MappedView mappedView = callback.getReturnValue();
        BorrowedMappedViewState state = (BorrowedMappedViewState)(Object)mappedView;
        state.mcvulkanrt$markWritable();
        state.mcvulkanrt$markTransientUpload();
        BorrowedCaptureRuntime.get().transientSliceAllocated(mappedView.slice(), true);
    }

    @Inject(method = "allocateGlBlock", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$backingAllocated(long size, CallbackInfoReturnable<?> callback) {
        Object allocation = callback.getReturnValue();
        if (!(allocation instanceof MCVulkanRTGlFallbackAllocationAccessor view)) {
            throw new IllegalStateException("Fallback transient allocation accessor was not applied");
        }
        GlBuffer buffer = view.mcvulkanrt$glBuffer();
        BorrowedCaptureRuntime.get().transientBackingCreated(buffer, 40, size);
    }

    @Inject(method = "allocateGpu", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$gpuAllocated(long size, long alignment, int usage, long minimumAllocation,
            long elementSize, CallbackInfoReturnable<GpuBufferSlice> callback) {
        BorrowedCaptureRuntime.get().transientSliceAllocated(callback.getReturnValue(), false);
    }

    @Inject(method = "uploadGpu", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$uploaded(List<ByteBuffer> sources, long alignment, int usage,
            long minimumAllocation, long elementSize, CallbackInfoReturnable<GpuBufferSlice> callback) {
        if (BorrowedCaptureRuntime.highObservationEnabled()) {
            long bytes = 0L;
            for (ByteBuffer source : sources) bytes = Math.addExact(bytes, source.remaining());
            BorrowedCaptureRuntime.get().physicalTransient("fallback", "uploadGpu-return", bytes, alignment, usage,
                    sources.size(), bytes, callback.getReturnValue(), null);
        }
        BorrowedCaptureRuntime.get().transientUploaded(sources, callback.getReturnValue(), null, alignment);
    }

    @Inject(method = "multiUploadGpu", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$multiUploaded(List<ByteBuffer> sources, long alignment, int usage,
            CallbackInfoReturnable<List<GpuBufferSlice>> callback) {
        if (BorrowedCaptureRuntime.highObservationEnabled()) {
            long bytes = 0L;
            for (ByteBuffer source : sources) bytes = Math.addExact(bytes, source.remaining());
            BorrowedCaptureRuntime.get().physicalTransient("fallback", "multiUploadGpu-return", bytes, alignment, usage,
                    sources.size(), bytes, null, callback.getReturnValue());
        }
        BorrowedCaptureRuntime.get().transientUploaded(sources, null, callback.getReturnValue(), alignment);
    }
}

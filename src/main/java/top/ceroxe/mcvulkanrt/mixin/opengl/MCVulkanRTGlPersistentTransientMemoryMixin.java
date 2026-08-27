package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import java.nio.ByteBuffer;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;
import top.ceroxe.mcvulkanrt.capture.BorrowedMappedViewState;

@Mixin(targets = "com.mojang.blaze3d.opengl.GlTransientMemory$PersistentMapping", remap = false)
public abstract class MCVulkanRTGlPersistentTransientMemoryMixin {
    @Inject(method = "upload", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$uploadEntered(List<ByteBuffer> sources, long alignment, int usage,
            long minimumAllocation, long elementSize, boolean staging,
            CallbackInfoReturnable<GpuBufferSlice> callback) {
        if (!BorrowedCaptureRuntime.highObservationEnabled()) return;
        long bytes = 0L;
        for (ByteBuffer source : sources) bytes = Math.addExact(bytes, source.remaining());
        BorrowedCaptureRuntime.get().physicalTransient("persistent", staging ? "uploadStaging-enter" : "uploadGpu-enter",
                bytes, alignment, usage, sources.size(), bytes, null, null);
    }

    @Inject(method = "upload", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$uploadReturned(List<ByteBuffer> sources, long alignment, int usage,
            long minimumAllocation, long elementSize, boolean staging,
            CallbackInfoReturnable<GpuBufferSlice> callback) {
        long bytes = 0L;
        for (ByteBuffer source : sources) bytes = Math.addExact(bytes, source.remaining());
        if (BorrowedCaptureRuntime.highObservationEnabled()) {
            BorrowedCaptureRuntime.get().physicalTransient("persistent",
                    staging ? "uploadStaging-return" : "uploadGpu-return", bytes, alignment, usage,
                    sources.size(), bytes, callback.getReturnValue(), null);
        }
        // PersistentMapping writes directly into its mapped transient allocation and therefore
        // never reaches the fallback upload callback. Publish the borrowed sources at the same
        // physical return boundary while the callback-owned sources are still valid.
        BorrowedCaptureRuntime.get().transientUploaded(sources, callback.getReturnValue(), null, alignment);
    }

    @Inject(method = "multiUpload", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$multiUploadEntered(List<ByteBuffer> sources, long alignment, int usage,
            boolean staging, CallbackInfoReturnable<List<GpuBufferSlice>> callback) {
        if (!BorrowedCaptureRuntime.highObservationEnabled()) return;
        long bytes = 0L;
        for (ByteBuffer source : sources) bytes = Math.addExact(bytes, source.remaining());
        BorrowedCaptureRuntime.get().physicalTransient("persistent", staging ? "multiUploadStaging-enter" : "multiUploadGpu-enter",
                bytes, alignment, usage, sources.size(), bytes, null, null);
    }

    @Inject(method = "multiUpload", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$multiUploadReturned(List<ByteBuffer> sources, long alignment, int usage,
            boolean staging, CallbackInfoReturnable<List<GpuBufferSlice>> callback) {
        long bytes = 0L;
        for (ByteBuffer source : sources) bytes = Math.addExact(bytes, source.remaining());
        if (BorrowedCaptureRuntime.highObservationEnabled()) {
            BorrowedCaptureRuntime.get().physicalTransient("persistent",
                    staging ? "multiUploadStaging-return" : "multiUploadGpu-return", bytes, alignment, usage,
                    sources.size(), bytes, null, callback.getReturnValue());
        }
        // See uploadReturned: multiUpload has the same direct mapped write path, with one exact
        // transient slice per source. The observer consumes each source inline and retains no
        // NativeImage/ByteBuffer reference after this callback returns.
        BorrowedCaptureRuntime.get().transientUploaded(sources, null, callback.getReturnValue(), alignment);
    }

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
        BorrowedMappedViewState state = (BorrowedMappedViewState)(Object)mappedView;
        state.mcvulkanrt$markWritable();
        state.mcvulkanrt$markTransientUpload();
        BorrowedCaptureRuntime.get().transientSliceAllocated(mappedView.slice(), true);
    }
}

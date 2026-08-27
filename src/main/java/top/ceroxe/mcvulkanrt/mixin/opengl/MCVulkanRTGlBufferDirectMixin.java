package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.opengl.GlBuffer;
import java.nio.ByteBuffer;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;
import top.ceroxe.mcvulkanrt.capture.BorrowedBufferMemoryView;
import top.ceroxe.mcvulkanrt.capture.BorrowedBufferMappingState;
import top.ceroxe.mcvulkanrt.capture.BorrowedMappedViewState;
import top.ceroxe.mcvulkanrt.capture.CaptureResourceKind;

@Mixin(value = GlBuffer.Direct.class, remap = false)
public abstract class MCVulkanRTGlBufferDirectMixin implements BorrowedBufferMemoryView {
    @Shadow private boolean closed;
    @Shadow protected @Nullable ByteBuffer mappedBuffer;
    @Unique private boolean mcvulkanrt$closeReported;

    @Inject(method = "map", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$mapped(long offset, long length, boolean read, boolean write,
            CallbackInfoReturnable<GpuBufferSlice.MappedView> callback) {
        if (write) {
            BorrowedMappedViewState state = (BorrowedMappedViewState)(Object)callback.getReturnValue();
            state.mcvulkanrt$markWritable();
            if (((BorrowedBufferMappingState)(Object)this).mcvulkanrt$isPersistentMapping()) {
                state.mcvulkanrt$markPersistent();
            }
        }
    }

    @Override
    public ByteBuffer mcvulkanrt$mappedMemory() {
        return mappedBuffer;
    }

    @Inject(method = "close", at = @At("TAIL"), remap = false)
    private void mcvulkanrt$closed(CallbackInfo callback) {
        if (closed && !mcvulkanrt$closeReported) {
            mcvulkanrt$closeReported = true;
            BorrowedCaptureRuntime.get().resourceClosed(this, CaptureResourceKind.BUFFER);
        }
    }
}

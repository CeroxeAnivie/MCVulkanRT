package top.ceroxe.mcvulkanrt.mixin.buffers;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import java.nio.ByteBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;
import top.ceroxe.mcvulkanrt.capture.BorrowedMappedViewState;

@Mixin(value = GpuBufferSlice.MappedView.class, remap = false)
public abstract class MCVulkanRTMappedViewMixin implements BorrowedMappedViewState {
    @Unique private boolean mcvulkanrt$writable;
    @Unique private boolean mcvulkanrt$closed;

    @Shadow public abstract GpuBufferSlice slice();
    @Shadow public abstract ByteBuffer data();

    @Override
    public void mcvulkanrt$markWritable() {
        mcvulkanrt$writable = true;
    }

    @Redirect(method = "close", at = @At(value = "INVOKE", target = "Ljava/lang/Runnable;run()V"), remap = false)
    private void mcvulkanrt$commitBeforeOriginalClose(Runnable originalClose) {
        if (mcvulkanrt$closed) {
            originalClose.run();
            return;
        }
        mcvulkanrt$closed = true;
        try {
            if (mcvulkanrt$writable) {
                // A mapped buffer's position is ordinary Java cursor state, not a GPU dirty-range
                // contract. Minecraft's std140 writers advance it while filling the UBO, whereas
                // OpenGL exposes the complete mapped slice. Borrow the full mapped view so G2 owns
                // the matrix at offset zero, every later record in a bulk mapping, and the padding
                // bytes that shaders are still allowed to address.
                ByteBuffer committed = data().duplicate();
                committed.clear();
                BorrowedCaptureRuntime.get().mappedBufferCommitted(slice(), committed);
            }
        } finally {
            originalClose.run();
        }
    }
}

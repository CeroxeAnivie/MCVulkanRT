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
                // In high observation mode the complete mapped slice is retained so the audit can
                // prove padding and absolute writes. Ordinary production mode uses the writer's
                // committed prefix when it is non-empty; copying a 128 MiB backing mapping for a
                // 256-byte uniform was the dominant FPS regression. A zero/ambiguous cursor falls
                // back to the complete slice, preserving fail-closed behavior for writers that use
                // absolute puts instead of the sequential cursor.
                ByteBuffer committed = data().duplicate();
                boolean highObservation = Boolean.getBoolean("mcvulkanrt.semantic.audit")
                        || Boolean.getBoolean("mcvulkanrt.semantic.replay");
                if (!highObservation && committed.position() > 0 && committed.position() < committed.capacity()) {
                    committed.flip();
                } else {
                    committed.clear();
                }
                BorrowedCaptureRuntime.get().mappedBufferCommitted(slice(), committed);
            }
        } finally {
            originalClose.run();
        }
    }
}

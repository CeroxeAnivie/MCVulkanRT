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
    @Unique private boolean mcvulkanrt$persistent;
    @Unique private boolean mcvulkanrt$transientUpload;
    @Unique private boolean mcvulkanrt$closed;
    @Unique private long mcvulkanrt$dirtyStart = Long.MAX_VALUE;
    @Unique private long mcvulkanrt$dirtyEnd;
    @Unique private boolean mcvulkanrt$dirtyInvalid;

    @Shadow public abstract GpuBufferSlice slice();
    @Shadow public abstract ByteBuffer data();

    @Override
    public void mcvulkanrt$markWritable() {
        mcvulkanrt$writable = true;
    }

    @Override
    public void mcvulkanrt$recordWrittenRange(long offset, long length) {
        if (offset < 0L || length <= 0L) {
            mcvulkanrt$dirtyInvalid = true;
            return;
        }
        try {
            long end = Math.addExact(offset, length);
            if (end > slice().length()) {
                mcvulkanrt$dirtyInvalid = true;
                return;
            }
            mcvulkanrt$dirtyStart = Math.min(mcvulkanrt$dirtyStart, offset);
            mcvulkanrt$dirtyEnd = Math.max(mcvulkanrt$dirtyEnd, end);
        } catch (ArithmeticException overflow) {
            mcvulkanrt$dirtyInvalid = true;
        }
    }

    @Override
    public void mcvulkanrt$markTransientUpload() {
        mcvulkanrt$transientUpload = true;
    }

    @Override
    public void mcvulkanrt$markPersistent() {
        mcvulkanrt$persistent = true;
    }

    @Redirect(method = "close", at = @At(value = "INVOKE", target = "Ljava/lang/Runnable;run()V"), remap = false)
    private void mcvulkanrt$commitBeforeOriginalClose(Runnable originalClose) {
        if (mcvulkanrt$closed) {
            originalClose.run();
            return;
        }
        mcvulkanrt$closed = true;
        try {
            if (mcvulkanrt$writable && !mcvulkanrt$transientUpload) {
                if (mcvulkanrt$dirtyInvalid) {
                    // The append descriptor was outside the mapped slice. Do
                    // not guess a range; leaving the write unpublished makes
                    // the dependent package fail closed without throwing out
                    // of Minecraft's resource-close path.
                } else if (mcvulkanrt$dirtyStart != Long.MAX_VALUE
                        && mcvulkanrt$dirtyEnd > mcvulkanrt$dirtyStart) {
                    // Persistent StagingBuffer uses native memCopy with an
                    // explicitly positioned destination. That operation does
                    // not advance ByteBuffer.position(), so publish the exact
                    // union of append descriptors instead of inferring a
                    // prefix from the cursor.
                    int offset = Math.toIntExact(mcvulkanrt$dirtyStart);
                    int length = Math.toIntExact(mcvulkanrt$dirtyEnd - mcvulkanrt$dirtyStart);
                    ByteBuffer committed = data().duplicate();
                    committed.position(offset);
                    committed.limit(offset + length);
                    committed = committed.slice();
                    BorrowedCaptureRuntime.get().mappedBufferCommitted(
                            slice().slice(mcvulkanrt$dirtyStart, length), committed, mcvulkanrt$persistent);
                } else {
                    // Direct mapped writers that advance the cursor retain
                    // only that committed prefix. A zero cursor publishes no
                    // write fact and leaves later reads fail-closed.
                    ByteBuffer committed = data().duplicate();
                    if (committed.position() > 0 && committed.position() <= committed.capacity()) {
                        committed.flip();
                        BorrowedCaptureRuntime.get().mappedBufferCommitted(slice(), committed, mcvulkanrt$persistent);
                    }
                }
            }
        } finally {
            originalClose.run();
        }
    }
}

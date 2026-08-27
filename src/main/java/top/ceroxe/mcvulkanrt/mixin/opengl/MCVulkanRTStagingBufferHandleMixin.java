package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.vertex.StagingBuffer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import top.ceroxe.mcvulkanrt.capture.BorrowedStagingBufferHandle;

/** Provides primitive append facts without retaining the source ByteBuffer. */
@Mixin(value = StagingBuffer.BufferHandle.class, remap = false)
public abstract class MCVulkanRTStagingBufferHandleMixin implements BorrowedStagingBufferHandle {
    @Shadow @Final private int offset;
    @Shadow @Final private int size;
    @Shadow @Final private StagingBuffer this$0;

    @Override
    public long mcvulkanrt$offset() {
        return offset;
    }

    @Override
    public long mcvulkanrt$size() {
        return size;
    }

    @Override
    public Object mcvulkanrt$owner() {
        return this$0;
    }
}

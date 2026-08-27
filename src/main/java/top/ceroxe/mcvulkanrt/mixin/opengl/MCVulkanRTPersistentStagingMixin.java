package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import top.ceroxe.mcvulkanrt.capture.BorrowedPersistentStagingState;

/** Connects a persistent staging owner to its one mapped view. */
@Mixin(targets = "com.mojang.blaze3d.vertex.StagingBuffer$PersistentlyMapped", remap = false)
public abstract class MCVulkanRTPersistentStagingMixin implements BorrowedPersistentStagingState {
    @Shadow private GpuBufferSlice.MappedView currentMappedView;

    @Override
    public Object mcvulkanrt$currentMappedView() {
        return currentMappedView;
    }
}

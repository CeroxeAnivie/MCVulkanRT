package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.vertex.StagingBuffer;
import com.mojang.blaze3d.vertex.TlsfAllocator;
import com.mojang.blaze3d.vertex.UberGpuBuffer;
import java.util.Map;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import top.ceroxe.mcvulkanrt.bridge.ChunkAllocationBindings;

@Mixin(UberGpuBuffer.class)
abstract class ChunkUberGpuBufferMixin implements ChunkAllocationBindings.Attachment {
    @Shadow @Final @Mutable
    private Map<Object, TlsfAllocator.Allocation> allocationMap;

    @Override
    public void mcvulkanrt$trackDrawBindings(StagingBuffer staging, ChunkSectionLayer layer, int usage) {
        allocationMap = new ChunkAllocationBindings((UberGpuBuffer<?>) (Object) this, staging,
                layer.ordinal(), usage == GpuBuffer.USAGE_VERTEX);
    }
}

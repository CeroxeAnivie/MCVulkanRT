package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.StagingBuffer;
import com.mojang.blaze3d.vertex.TlsfAllocator;
import com.mojang.blaze3d.vertex.UberGpuBuffer;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Chunk meshes are allocation keys by identity; avoid HashMap node lookup on every visible layer. */
@Mixin(UberGpuBuffer.class)
abstract class ChunkUberGpuBufferMixin {
    private static final Set<String> CHUNK_LAYER_NAMES = Arrays.stream(ChunkSectionLayer.values())
            .map(ChunkSectionLayer::label)
            .collect(Collectors.toUnmodifiableSet());

    @Shadow @Final @Mutable
    private Map<Object, TlsfAllocator.Allocation> allocationMap;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void useIdentityMapForChunkLayers(String name, int bufferUsage, int heapSize, int alignment,
            StagingBuffer stagingBuffer, CallbackInfo ci) {
        if (CHUNK_LAYER_NAMES.contains(name)) allocationMap = new IdentityHashMap<>();
    }
}

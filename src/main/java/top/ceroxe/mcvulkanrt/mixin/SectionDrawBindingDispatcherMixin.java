package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.StagingBuffer;
import com.mojang.blaze3d.vertex.UberGpuBuffer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import top.ceroxe.mcvulkanrt.bridge.ChunkAllocationBindings;
import top.ceroxe.mcvulkanrt.bridge.SectionDrawBindings;

@Mixin(SectionRenderDispatcher.class)
abstract class SectionDrawBindingDispatcherMixin implements SectionDrawBindings.Dispatcher {
    @Shadow @Final private StagingBuffer stagingBuffer;

    @Override public StagingBuffer mcvulkanrt$stagingBuffer() { return stagingBuffer; }

    @WrapOperation(method = "lambda$new$0", at = @At(value = "NEW", target =
            "(Ljava/lang/String;IIILcom/mojang/blaze3d/vertex/StagingBuffer;)Lcom/mojang/blaze3d/vertex/UberGpuBuffer;"),
            require = 2, allow = 2)
    private UberGpuBuffer<?> trackDrawBindings(String label, int usage, int heapSize, int alignment,
            StagingBuffer staging, Operation<UberGpuBuffer<?>> create, @Local(argsOnly = true) ChunkSectionLayer layer) {
        UberGpuBuffer<?> buffer = create.call(label, usage, heapSize, alignment, staging);
        ((ChunkAllocationBindings.Attachment) (Object) buffer).mcvulkanrt$trackDrawBindings(staging, layer, usage);
        return buffer;
    }
}

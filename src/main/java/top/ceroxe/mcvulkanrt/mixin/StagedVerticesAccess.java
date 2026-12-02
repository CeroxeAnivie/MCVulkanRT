package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.StagedVertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;
import top.ceroxe.mcvulkanrt.bridge.WorldFeatureUpload;

@Mixin(StagedVertexBuffer.class)
interface StagedVerticesAccess extends WorldFeatureUpload.Vertices {
    @Override @Invoker("finishLastVertexBuilder") void mcvulkanrt$finishVertices();
}

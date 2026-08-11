package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.List;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Read-only access before StagedVertexBuffer frees the final CPU vertex slices. */
@Mixin(StagedVertexBuffer.Draw.class)
public interface StagedVertexBufferDrawAccessor {
    @Accessor("format") VertexFormat mcvulkanrt$format();
    @Accessor("primitiveTopology") PrimitiveTopology mcvulkanrt$primitiveTopology();
    @Accessor("vertexBufferSlices") List<ByteBufferBuilder.Result> mcvulkanrt$vertexBufferSlices();
    @Accessor("vertexCount") int mcvulkanrt$vertexCount();
}

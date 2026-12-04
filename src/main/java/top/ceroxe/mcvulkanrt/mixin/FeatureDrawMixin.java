package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import java.util.List;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.particle.SingleQuadParticle;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.FeatureDraw;
import top.ceroxe.mcvulkanrt.bridge.FeatureGeometry;
import top.ceroxe.mcvulkanrt.bridge.BlockAtlas;
import top.ceroxe.mcvulkanrt.bridge.VisibleBlockAnimations;
import top.ceroxe.mcvulkanrt.renderer.TranslucentQuadSorting;

@Mixin(StagedVertexBuffer.Draw.class)
abstract class FeatureDrawMixin implements FeatureDraw {
    @Shadow @Final private VertexFormat format;
    @Shadow @Final private @Nullable VertexSorting quadSorting;
    @Shadow @Final private List<ByteBufferBuilder.Result> vertexBufferSlices;
    @Shadow private int vertexCount;

    @Unique private RenderType mcvulkanrt$type;
    @Unique private SingleQuadParticle.Layer mcvulkanrt$particleLayer;
    @Override public void mcvulkanrt$renderType(RenderType type) { mcvulkanrt$type = type; }
    @Override public RenderType mcvulkanrt$renderType() { return mcvulkanrt$type; }
    @Override public void mcvulkanrt$particleLayer(SingleQuadParticle.Layer layer) { mcvulkanrt$particleLayer = layer; }

    @Override public @Nullable CompactVectorArray mcvulkanrt$closestSortingPoints(TranslucentQuadSorting decoder) {
        if (quadSorting != VertexSorting.DISTANCE_TO_ORIGIN) return null;
        var position = format.getElement("Position");
        if (position == null || position.format() != GpuFormat.RGB32_FLOAT) return null;

        var points = new CompactVectorArray(vertexCount / 4);
        int offset = 0;
        int stride = format.getVertexSize();
        for (var slice : vertexBufferSlices) {
            int quads = slice.size() / (4 * stride);
            decoder.decode(slice.byteBuffer(), stride, position.offset(), points, offset, quads);
            offset += quads;
        }
        return points;
    }

    @Inject(method = "append", at = @At("HEAD"))
    private void capture(MeshData mesh, CallbackInfo ci) {
        top.ceroxe.mcvulkanrt.lighting.EquipmentLightCapture.vertices(mesh);
        if (mcvulkanrt$particleLayer != null) {
            if (BlockAtlas.TEXTURE_LOCATION.equals(mcvulkanrt$particleLayer.textureAtlasLocation()) && VisibleBlockAnimations.enabled()) {
                VisibleBlockAnimations.mark(mesh);
            }
            FeatureGeometry.captureParticles(mcvulkanrt$particleLayer, mesh);
        }
        if (mcvulkanrt$type != null) {
            if (VisibleBlockAnimations.enabled()) {
                var setup = (RenderSetupAccess) (Object) ((RenderTypeAccess) mcvulkanrt$type).mcvulkanrt$setup();
                for (var binding : setup.mcvulkanrt$textures().values()) {
                    if (binding instanceof TextureBindingAccess texture && BlockAtlas.TEXTURE_LOCATION.equals(texture.mcvulkanrt$location())) {
                        if (mesh.indexBuffer() == null) VisibleBlockAnimations.mark(mesh);
                        else VisibleBlockAnimations.markAll();
                        break;
                    }
                }
            }
            FeatureGeometry.capture(mcvulkanrt$type, mesh);
        }
    }
}

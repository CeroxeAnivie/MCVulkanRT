package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.MeshData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.TerrainVertexFrames;
import top.ceroxe.mcvulkanrt.bridge.TerrainRoughness;

@Mixin(MeshData.class)
abstract class TerrainNormalMeshMixin implements TerrainVertexFrames.Mesh,top.ceroxe.mcvulkanrt.bridge.TerrainSurfaceFlags.Mesh,TerrainRoughness.Mesh {
    @Unique private TerrainRoughness.Capture mcvulkanrt$roughness;
    @Override public void mcvulkanrt$roughness(TerrainRoughness.Capture capture){mcvulkanrt$roughness=capture;}
    @Override public TerrainRoughness.Capture mcvulkanrt$takeRoughness(){var capture=mcvulkanrt$roughness;mcvulkanrt$roughness=null;return capture;}
    @Unique private java.util.BitSet mcvulkanrt$emissive;
    @Override public void mcvulkanrt$emissiveVertices(java.util.BitSet value){mcvulkanrt$emissive=value;}
    @Override public java.util.BitSet mcvulkanrt$takeEmissiveVertices(){var value=mcvulkanrt$emissive;mcvulkanrt$emissive=null;return value;}
    @Unique private java.util.BitSet mcvulkanrt$rasterOnly;
    @Override public void mcvulkanrt$rasterOnlyQuads(java.util.BitSet value){mcvulkanrt$rasterOnly=value;}
    @Override public java.util.BitSet mcvulkanrt$takeRasterOnlyQuads(){var value=mcvulkanrt$rasterOnly;mcvulkanrt$rasterOnly=null;return value;}
    @Unique private TerrainVertexFrames.Capture mcvulkanrt$normals;
    public void mcvulkanrt$normals(TerrainVertexFrames.Capture value){mcvulkanrt$normals=value;}
    public TerrainVertexFrames.Capture mcvulkanrt$takeNormals(){var value=mcvulkanrt$normals;mcvulkanrt$normals=null;return value;}
    @Inject(method="close",at=@At("HEAD"))
    private void release(CallbackInfo ci){mcvulkanrt$normals=null;mcvulkanrt$emissive=null;mcvulkanrt$rasterOnly=null;mcvulkanrt$roughness=null;}
}

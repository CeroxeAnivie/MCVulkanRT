package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.MeshData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.TerrainVertexFrames;

@Mixin(MeshData.class)
abstract class TerrainNormalMeshMixin implements TerrainVertexFrames.Mesh {
    @Unique private TerrainVertexFrames.Capture mcvulkanrt$normals;
    public void mcvulkanrt$normals(TerrainVertexFrames.Capture value){mcvulkanrt$normals=value;}
    public TerrainVertexFrames.Capture mcvulkanrt$takeNormals(){var value=mcvulkanrt$normals;mcvulkanrt$normals=null;return value;}
    @Inject(method="close",at=@At("HEAD"))
    private void release(CallbackInfo ci){mcvulkanrt$normals=null;}
}

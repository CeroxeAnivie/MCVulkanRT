package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.MeshData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.TerrainAlbedo;
import top.ceroxe.mcvulkanrt.bridge.TerrainVertexFrames;

@Mixin(MeshData.class)
abstract class TerrainAlbedoMeshMixin implements TerrainAlbedo.Mesh, TerrainVertexFrames.Mesh {
    @Unique private int[] mcvulkanrt$tints;
    @Unique private int[] mcvulkanrt$normals;
    @Override public void mcvulkanrt$normals(int[] value){mcvulkanrt$normals=value;}
    @Override public int[] mcvulkanrt$takeNormals(){int[] value=mcvulkanrt$normals;mcvulkanrt$normals=null;return value;}
    @Override public void mcvulkanrt$albedo(int[] value) { mcvulkanrt$tints = value; }
    @Override public int[] mcvulkanrt$takeAlbedo() {
        int[] value = mcvulkanrt$tints;
        mcvulkanrt$tints = null;
        return value;
    }
    @Inject(method = "close", at = @At("HEAD"))
    private void release(CallbackInfo ci) { mcvulkanrt$tints = null; mcvulkanrt$normals = null; }
}

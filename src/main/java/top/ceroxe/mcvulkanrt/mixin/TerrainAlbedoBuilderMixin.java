package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.TerrainAlbedo;

@Mixin(BufferBuilder.class)
abstract class TerrainAlbedoBuilderMixin implements TerrainAlbedo.Buffer {
    @Shadow private int vertices;
    @Unique private IntArrayList mcvulkanrt$tints;

    @Override public void mcvulkanrt$captureAlbedo() {
        Integer color = TerrainAlbedo.current();
        if (color == null) return;
        mcvulkanrt$captureAlbedo(color, color, color, color);
    }
    @Override public void mcvulkanrt$captureAlbedo(int c0, int c1, int c2, int c3) {
        if (mcvulkanrt$tints == null) mcvulkanrt$tints = new IntArrayList();
        mcvulkanrt$tints.add(vertices);
        mcvulkanrt$tints.add(c0);
        mcvulkanrt$tints.add(c1);
        mcvulkanrt$tints.add(c2);
        mcvulkanrt$tints.add(c3);
    }
    @Inject(method = "build", at = @At("RETURN"))
    private void attach(CallbackInfoReturnable<MeshData> result) {
        if (mcvulkanrt$tints == null) return;
        var mesh = result.getReturnValue();
        if (mesh != null) ((TerrainAlbedo.Mesh)mesh).mcvulkanrt$albedo(mcvulkanrt$tints.toIntArray());
        mcvulkanrt$tints = null;
    }
}

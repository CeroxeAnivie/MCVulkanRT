package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.core.SectionPos;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.terrain.TerrainTranslucency;

@Mixin(RenderSection.class)
abstract class TerrainSortCameraMixin {
    @Inject(method = "createVertexSorting", at = @At("HEAD"), cancellable = true)
    private void retainCameraPosition(SectionPos section, Vec3 eye, CallbackInfoReturnable<VertexSorting> callback) {
        callback.setReturnValue(TerrainTranslucency.Camera.at(eye, section.minBlockX(), section.minBlockY(), section.minBlockZ()));
    }
}

package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.systems.GpuBackend;
import com.mojang.blaze3d.vulkan.VulkanBackend;
import net.minecraft.client.Minecraft;
import net.minecraft.client.PreferredGraphicsApi;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.MinecraftRtBridge;

@Mixin(Minecraft.class)
abstract class MinecraftMixin {
    /**
     * The presentation bridge imports Win32 Vulkan objects into Minecraft's device.
     * Trying a second graphics API after Vulkan creation fails would therefore create
     * a client that can collect RT scene data but can never present an RT frame.
     */
    @Redirect(
            method = "<init>",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/PreferredGraphicsApi;getBackendsToTry()[Lcom/mojang/blaze3d/systems/GpuBackend;"
            )
    )
    private GpuBackend[] mcvulkanrt$requireVulkanBackend(PreferredGraphicsApi ignoredPreference) {
        return new GpuBackend[]{new VulkanBackend()};
    }

    @Inject(method = "renderFrame", at = @At("HEAD"))
    private void mcvulkanrt$beginFrame(boolean advanceGameTime, CallbackInfo callback) {
        MinecraftRtBridge.beginFrame();
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void mcvulkanrt$closeRenderer(CallbackInfo callback) {
        MinecraftRtBridge.close();
    }
}

package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.opengl.GlSurface;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.opengl.GlTextureView;
import com.mojang.blaze3d.systems.CommandEncoderBackend;
import com.mojang.blaze3d.systems.GpuSurface;
import com.mojang.blaze3d.textures.GpuTextureView;
import org.lwjgl.glfw.GLFWNativeWin32;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.FrameDeliveryProbe;
import top.ceroxe.mcvulkanrt.bridge.FrameGenerationInputs;

@Mixin(GlSurface.class)
abstract class FrameDeliveryMixin {
    @Shadow @Final private long windowHandle;
    @Shadow private int swapchainWidth;
    @Shadow private int swapchainHeight;
    @Shadow public abstract void blitFromTexture(CommandEncoderBackend encoder, GpuTextureView color);

    @Unique private FrameDeliveryProbe mcvulkanrt$delivery;
    @Unique private GlTextureView mcvulkanrt$color;
    @Unique private CommandEncoderBackend mcvulkanrt$encoder;
    @Unique private boolean mcvulkanrt$vsync;
    @Unique private boolean mcvulkanrt$sizeMismatch;

    @Inject(method = "configure", at = @At("RETURN"))
    private void capturePresentMode(GpuSurface.Configuration configuration, CallbackInfo ci) {
        mcvulkanrt$vsync = configuration.presentMode() == GpuSurface.PresentMode.FIFO;
    }

    @Inject(method = "blitFromTexture", at = @At("HEAD"), cancellable = true)
    private void stageFinalColor(CommandEncoderBackend encoder, GpuTextureView color, CallbackInfo ci) {
        top.ceroxe.mcvulkanrt.bridge.WorldFrameCapture.display(color);
        mcvulkanrt$color = null;
        mcvulkanrt$encoder = null;
        if (!FrameDeliveryProbe.available()) return;
        mcvulkanrt$sizeMismatch = swapchainWidth != color.getWidth(0) || swapchainHeight != color.getHeight(0);
        if (mcvulkanrt$delivery == null) return;
        if (mcvulkanrt$delivery.canPresent(swapchainWidth, swapchainHeight)
                && color instanceof GlTextureView gl && color.baseMipLevel() == 0
                && !mcvulkanrt$sizeMismatch) {
            mcvulkanrt$color = gl;
            mcvulkanrt$encoder = encoder;
            ci.cancel();
        }
    }

    @Inject(method = "present", at = @At("HEAD"), cancellable = true)
    private void deliverFinalColor(CallbackInfo ci) {
        GlTextureView color = mcvulkanrt$color;
        CommandEncoderBackend encoder = mcvulkanrt$encoder;
        mcvulkanrt$color = null;
        mcvulkanrt$encoder = null;
        if (!top.ceroxe.mcvulkanrt.bridge.TerrainBridge.allowDisplay()) {
            ci.cancel();
            return;
        }
        if (color == null) return;
        GlStateManager._disableScissorTest();
        if (FrameDeliveryProbe.available() && mcvulkanrt$delivery.present(color.glId(), swapchainWidth, swapchainHeight, mcvulkanrt$vsync)) ci.cancel();
        else blitFromTexture(encoder, color);
    }

    @Inject(method = "present", at = @At("RETURN"))
    private void afterVanillaSwap(CallbackInfo ci) {
        if (!FrameDeliveryProbe.available()) {
            if (mcvulkanrt$delivery != null) mcvulkanrt$delivery.pauseAfterOpenGlPresent();
            return;
        }
        if (swapchainWidth <= 0 || swapchainHeight <= 0) return;
        if (mcvulkanrt$delivery == null) mcvulkanrt$delivery = new FrameDeliveryProbe();
        boolean sizeMismatch = mcvulkanrt$sizeMismatch;
        mcvulkanrt$sizeMismatch = false;
        mcvulkanrt$delivery.afterOpenGlPresent(GLFWNativeWin32.glfwGetWin32Window(windowHandle),
                swapchainWidth, swapchainHeight, sizeMismatch);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void closeDelivery(CallbackInfo ci) {
        if (mcvulkanrt$delivery != null) mcvulkanrt$delivery.close();
        FrameGenerationInputs.release();
    }
}

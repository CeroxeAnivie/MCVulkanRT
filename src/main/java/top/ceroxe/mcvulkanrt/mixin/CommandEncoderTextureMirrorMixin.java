package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.CommandEncoderBackend;
import com.mojang.blaze3d.textures.GpuTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import top.ceroxe.mcvulkanrt.bridge.material.RtRuntimeTextureMirror;

import java.nio.ByteBuffer;

@Mixin(value = CommandEncoder.class, remap = false)
public abstract class CommandEncoderTextureMirrorMixin {
    @Redirect(
            method = "writeToTexture(Lcom/mojang/blaze3d/textures/GpuTexture;Ljava/nio/ByteBuffer;IIIIII)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/CommandEncoderBackend;writeToTexture(Lcom/mojang/blaze3d/textures/GpuTexture;Ljava/nio/ByteBuffer;IIIIII)V"
            ),
            remap = false
    )
    private void mcvulkanrt$mirrorRuntimeTextureUpload(
            CommandEncoderBackend backend,
            GpuTexture destination,
            ByteBuffer source,
            int mipLevel,
            int depthOrLayer,
            int destinationX,
            int destinationY,
            int width,
            int height
    ) {
        ByteBuffer mirrorSource = source.duplicate();
        backend.writeToTexture(
                destination,
                source,
                mipLevel,
                depthOrLayer,
                destinationX,
                destinationY,
                width,
                height
        );
        RtRuntimeTextureMirror.observeWrite(
                destination,
                mirrorSource,
                mipLevel,
                depthOrLayer,
                destinationX,
                destinationY,
                width,
                height
        );
    }
}

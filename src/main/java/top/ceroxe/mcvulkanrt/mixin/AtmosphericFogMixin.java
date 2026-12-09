package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReceiver;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.buffers.Std140SizeCalculator;
import java.nio.ByteBuffer;
import java.util.List;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.client.renderer.fog.environment.AtmosphericFogEnvironment;
import net.minecraft.client.renderer.fog.environment.FogEnvironment;
import net.minecraft.client.renderer.fog.environment.WaterFogEnvironment;
import net.minecraft.world.level.material.FogType;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import top.ceroxe.mcvulkanrt.RenderControl;
import top.ceroxe.mcvulkanrt.RenderStatus;
import top.ceroxe.mcvulkanrt.bridge.AtmosphericMedium;

@Mixin(FogRenderer.class)
abstract class AtmosphericFogMixin {
    @Shadow @Final private static List<FogEnvironment> FOG_ENVIRONMENTS;
    @Shadow private static boolean fogEnabled;
    @Shadow protected abstract void computeFogColor(Camera camera, float partialTick, ClientLevel level,
            int distanceChunks, float darken, Vector4f color);
    @Unique private boolean mcvulkanrt$samplingAirColor;
    @Unique private final net.minecraft.core.BlockPos.MutableBlockPos mcvulkanrt$skyCell=new net.minecraft.core.BlockPos.MutableBlockPos();

    @ModifyExpressionValue(method = "computeFogColor", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/fog/FogRenderer;getFogType(Lnet/minecraft/client/Camera;)Lnet/minecraft/world/level/material/FogType;"))
    private FogType mcvulkanrt$colorMedium(FogType actual) {
        return mcvulkanrt$samplingAirColor ? FogType.ATMOSPHERIC : actual;
    }

    @WrapOperation(method = "setupFog", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/fog/environment/FogEnvironment;setupFog(Lnet/minecraft/client/renderer/fog/FogData;Lnet/minecraft/client/Camera;Lnet/minecraft/client/multiplayer/ClientLevel;FLnet/minecraft/client/DeltaTracker;)V"))
    private void mcvulkanrt$sampleExterior(FogEnvironment selected, FogData cameraFog, Camera camera, ClientLevel level,
            float distanceBlocks, DeltaTracker delta, Operation<Void> setup, @Local(argsOnly = true) int distanceChunks,
            @Local(argsOnly = true) float darken) {
        setup.call(selected, cameraFog, camera, level, distanceBlocks, delta);
        if (!fogEnabled || RenderControl.disabled() || RenderStatus.current().mode() != RenderStatus.Mode.ACTIVE
                || !AtmosphericMedium.samplesAir(selected, Minecraft.getInstance().gui.hud.getBossOverlay().shouldCreateWorldFog())) return;
        FogData air = cameraFog;
        boolean underwater = selected instanceof WaterFogEnvironment;
        if (underwater) {
            air = new FogData();
            // Advance vanilla's atmospheric rain interpolation once on this frame, including while submerged.
            for (var environment : FOG_ENVIRONMENTS) {
                if (environment instanceof AtmosphericFogEnvironment) {
                    environment.setupFog(air, camera, level, distanceBlocks, delta);
                    break;
                }
            }
            mcvulkanrt$samplingAirColor = true;
            try {
                computeFogColor(camera, delta.getGameTimeDeltaPartialTick(false), level, distanceChunks, darken, air.color);
            } finally {
                mcvulkanrt$samplingAirColor = false;
            }
        }
        float skyAccess=!underwater && top.ceroxe.mcvulkanrt.RenderSettings.CINEMATIC_ATMOSPHERE.enabled()
                ? AtmosphericMedium.skyAccess(level,camera.position(),mcvulkanrt$skyCell) : 1;
        var medium = AtmosphericMedium.sample(air, underwater, skyAccess);
        if (medium != null) cameraFog.setData(AtmosphericMedium.KEY, medium);
    }

    // Append to the vanilla block. All existing fields, including sky and cloud fades, retain their offsets.
    @WrapOperation(method = "<clinit>", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/buffers/Std140SizeCalculator;get()I"))
    private static int mcvulkanrt$fogSize(Std140SizeCalculator size, Operation<Integer> get) {
        return get.call(size.putVec4());
    }

    @ModifyReceiver(method = "<init>", at = @At(value = "INVOKE", target = "Ljava/nio/ByteBuffer;flip()Ljava/nio/ByteBuffer;"))
    private ByteBuffer mcvulkanrt$initializeEmptyBuffer(ByteBuffer buffer) {
        AtmosphericMedium.writeUniform(buffer, null);
        return buffer;
    }

    @WrapOperation(method = "updateBuffer(Lnet/minecraft/client/renderer/fog/FogData;)V", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/fog/FogRenderer;updateBuffer(Ljava/nio/ByteBuffer;ILorg/joml/Vector4f;FFFFFF)V"))
    private void mcvulkanrt$uploadAir(FogRenderer renderer, ByteBuffer buffer, int offset, Vector4f color, float start,
            float end, float near, float far, float sky, float clouds, Operation<Void> write, @Local(argsOnly = true) FogData fog) {
        write.call(renderer, buffer, offset, color, start, end, near, far, sky, clouds);
        AtmosphericMedium.writeUniform(buffer, fog.getData(AtmosphericMedium.KEY));
    }
}

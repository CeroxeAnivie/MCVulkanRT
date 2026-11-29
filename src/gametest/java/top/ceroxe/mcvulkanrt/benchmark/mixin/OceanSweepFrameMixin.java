package top.ceroxe.mcvulkanrt.benchmark.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.OceanSweepGameTest;

/** Ocean-only camera lock and post-world frame capture. */
final class OceanSweepFrameMixin {
    private OceanSweepFrameMixin() {}

    @Mixin(Camera.class)
    abstract static class LockCamera {
        @Shadow protected abstract void setPosition(Vec3 position);
        @Shadow protected abstract void setRotation(float yaw, float pitch);

        @Inject(method = "update", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/client/Camera;alignWithEntity(F)V", shift = At.Shift.AFTER))
        private void lockOceanSweepCamera(DeltaTracker deltaTracker, CallbackInfo ci) {
            Vec3 position = OceanSweepGameTest.lockedCameraPosition();
            if (position == null) return;
            setPosition(position);
            setRotation(OceanSweepGameTest.YAW, OceanSweepGameTest.PITCH);
        }
    }

    @Mixin(LevelRenderer.class)
    abstract static class AfterWorldRender {
        @Inject(method = "render", at = @At("RETURN"), order = 2000)
        private void captureOceanSweepFrame(CallbackInfo ci) {
            OceanSweepGameTest.captureWorld();
        }
    }
}

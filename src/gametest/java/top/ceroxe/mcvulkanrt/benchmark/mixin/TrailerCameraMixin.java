package top.ceroxe.mcvulkanrt.benchmark.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.trailer.TrailerCamera;

/** Applies smooth Catmull-Rom cinematic camera rail poses during trailer recording. */
@Mixin(Camera.class)
abstract class TrailerCameraMixin {
    @Shadow protected abstract void setPosition(Vec3 position);
    @Shadow protected abstract void setRotation(float yaw, float pitch);

    @Inject(method = "update", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Camera;alignWithEntity(F)V", shift = At.Shift.AFTER))
    private void applyTrailerPose(DeltaTracker deltaTracker, CallbackInfo ci) {
        var pose = TrailerCamera.activePose();
        if (pose == null) return;
        setPosition(pose.position());
        setRotation(pose.yaw(), pose.pitch());
    }
}

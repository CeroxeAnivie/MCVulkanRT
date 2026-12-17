package top.ceroxe.mcvulkanrt.benchmark.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.WaterSweepGameTest;

@Mixin(Camera.class)
abstract class WaterSweepCameraMixin {
    @Shadow protected abstract void setPosition(Vec3 position);
    @Shadow protected abstract void setRotation(float yaw, float pitch);

    @Inject(method = "update", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Camera;alignWithEntity(F)V", shift = At.Shift.AFTER))
    private void lockWaterSweep(DeltaTracker deltaTracker, CallbackInfo ci) {
        var stage=top.ceroxe.mcvulkanrt.WorldStageSweep.nextPosition();
        if(stage!=null){setPosition(stage);Camera self=(Camera)(Object)this;
            float yaw=top.ceroxe.mcvulkanrt.WorldStageSweep.yaw(self.yRot());
            float pitch=top.ceroxe.mcvulkanrt.WorldStageSweep.pitch(self.xRot());
            if(yaw!=self.yRot() || pitch!=self.xRot())setRotation(yaw,pitch);return;}
        var pose = WaterSweepGameTest.cameraPose();
        if (pose == null) return;
        setPosition(pose.position());
        setRotation(pose.yaw(), pose.pitch());
        WaterSweepGameTest.traceCameraPose();
    }
}

package top.ceroxe.mcvulkanrt.benchmark.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import top.ceroxe.mcvulkanrt.benchmark.ReflectionTrace;

@Mixin(targets="top.ceroxe.mcvulkanrt.bridge.LightingFrameCopy", remap=false)
abstract class ReflectionTransferMixin {
    @WrapOperation(method="copy(Ltop/ceroxe/rt/renderer/api/LightingFrameLease;IIIIIIII)V", at=@At(value="INVOKE",
            target="Lorg/lwjgl/opengl/GL45C;glCopyImageSubData(IIIIIIIIIIIIIII)V", ordinal=1))
    private void traceSpecularCopy(int source, int sourceTarget, int sourceLevel, int sourceX, int sourceY, int sourceZ,
            int target, int targetType, int targetLevel, int targetX, int targetY, int targetZ,
            int width, int height, int depth, Operation<Void> copy) {
        copy.call(source, sourceTarget, sourceLevel, sourceX, sourceY, sourceZ, target, targetType,
                targetLevel, targetX, targetY, targetZ, width, height, depth);
        ReflectionTrace.transfer(source, target, width, height);
    }
}

package top.ceroxe.mcvulkanrt.mixin;

import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VkAccelerationStructureInstanceKHR;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.NativeTraversalScope;

/** API 5.0.0 adapter. Only owned, explicitly tagged, all-frame opaque instances qualify. */
@Mixin(targets="top.ceroxe.rt.renderer.rt.acceleration.RtTlasInstanceEncoder",remap=false)
abstract class NativeOpaqueInstanceMixin {
    @Inject(method="write",at=@At("RETURN"),remap=false)
    private static void provenOpaque(VkAccelerationStructureInstanceKHR target,@Coerce Object instance,CallbackInfo ci) {
        if(NativeTraversalScope.active() && target.mask()==0x85) {
            target.flags((target.flags() | KHRAccelerationStructure.VK_GEOMETRY_INSTANCE_FORCE_OPAQUE_BIT_KHR)
                    & ~KHRAccelerationStructure.VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR);
            NativeTraversalScope.encoded();
        }
    }
}

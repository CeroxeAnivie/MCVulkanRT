package top.ceroxe.mcvulkanrt.benchmark.mixin;

import net.fabricmc.fabric.impl.client.gametest.context.ClientGameTestContextImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(ClientGameTestContextImpl.class)
abstract class AnisotropyOptionMixin {
    @ModifyArg(method = "initGameOptions", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/OptionInstance;set(Ljava/lang/Object;)V", ordinal = 1), index = 0)
    private static Object mcvulkanrt$clampGameTestAnisotropy(Object value) {
        return Integer.valueOf(0).equals(value) ? 1 : value;
    }
}

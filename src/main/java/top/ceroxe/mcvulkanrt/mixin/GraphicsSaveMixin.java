package top.ceroxe.mcvulkanrt.mixin;

import java.io.File;
import net.minecraft.client.Options;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.FirstInstall;
import top.ceroxe.mcvulkanrt.GraphicsSave;

@Mixin(Options.class)
abstract class GraphicsSaveMixin {
    @Inject(method = "<init>", at = @At("RETURN"))
    private void mcvulkanrt$firstInstall(net.minecraft.client.Minecraft client, File directory, CallbackInfo ci) {
        if (!client.isRunning() && directory.equals(client.gameDirectory)) FirstInstall.apply((Options)(Object)this);
    }

    @ModifyArg(method = "save", index = 0, require = 1, allow = 1,
            at = @At(value = "INVOKE", target = "Ljava/io/FileOutputStream;<init>(Ljava/io/File;)V"))
    private File mcvulkanrt$stageOptions(File original) { return GraphicsSave.destination(original); }
}

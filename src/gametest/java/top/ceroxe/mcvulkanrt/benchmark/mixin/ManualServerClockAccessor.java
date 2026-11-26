package top.ceroxe.mcvulkanrt.benchmark.mixin;

import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(MinecraftServer.class)
public interface ManualServerClockAccessor {
    @Accessor("nextTickTimeNanos")
    void mcvulkanrt$setNextTickTimeNanos(long nextTickTimeNanos);
}

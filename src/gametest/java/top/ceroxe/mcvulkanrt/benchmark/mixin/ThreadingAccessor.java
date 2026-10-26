package top.ceroxe.mcvulkanrt.benchmark.mixin;

import net.fabricmc.fabric.impl.client.gametest.threading.ThreadingImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Test harness only; suspend Fabric's deterministic rendezvous during real-time sampling. */
@Mixin(value = ThreadingImpl.class, remap = false)
public interface ThreadingAccessor {
    @Accessor("enablePhases")
    static void setPhasesEnabled(boolean enabled) { throw new AssertionError(); }
}

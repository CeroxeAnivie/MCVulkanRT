package top.ceroxe.mcvulkanrt.mixin;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import top.ceroxe.mcvulkanrt.RtClientRuntimeProfile;

import java.util.List;
import java.util.Set;

/** Keeps Minecraft hooks and their downstream owners on the same process runtime profile. */
public final class RtMixinRuntimeGate implements IMixinConfigPlugin {
    @Override
    public void onLoad(String mixinPackage) {
        // Profile resolution is intentionally forced during Mixin configuration. An explicitly
        // invalid smoke stage therefore fails before any target class can be transformed.
        RtClientRuntimeProfile.current();
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return RtClientRuntimeProfile.current().installsDownstreamOwners();
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(
            String targetClassName,
            ClassNode targetClass,
            String mixinClassName,
            IMixinInfo mixinInfo
    ) {
    }

    @Override
    public void postApply(
            String targetClassName,
            ClassNode targetClass,
            String mixinClassName,
            IMixinInfo mixinInfo
    ) {
    }
}

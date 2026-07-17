package top.ceroxe.mcvulkanrt.mixin;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/** Applies per-block Oracle hooks only when observation is explicitly enabled. */
public final class OracleMixinConfigPlugin implements IMixinConfigPlugin {
    private static final String SECTION_COMPILER_ORACLE =
            "top.ceroxe.mcvulkanrt.mixin.SectionCompilerOracleMixin";
    private static final String FLUID_RENDERER_ACCESSOR =
            "top.ceroxe.mcvulkanrt.mixin.accessor.FluidRendererAccessor";

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (SECTION_COMPILER_ORACLE.equals(mixinClassName) || FLUID_RENDERER_ACCESSOR.equals(mixinClassName)) {
            return observationEnabled();
        }
        return true;
    }

    static boolean observationEnabled() {
        return Boolean.getBoolean("mcvulkanrt.oracleTrace.enabled")
                || Boolean.getBoolean("mcvulkanrt.oracleReplay.enabled");
    }

    @Override public void onLoad(String mixinPackage) { }
    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) { }
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo info) { }
    @Override public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo info) { }
}

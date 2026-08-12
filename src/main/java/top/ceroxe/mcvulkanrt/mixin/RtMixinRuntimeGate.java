package top.ceroxe.mcvulkanrt.mixin;

import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import top.ceroxe.mcvulkanrt.RtClientRuntimeProfile;

/** Allows only the direct capture-first hooks required by the active runtime surface. */
public final class RtMixinRuntimeGate implements IMixinConfigPlugin {
    public static final String CAPTURE_FIRST_IMAGE_ORACLE_PROPERTY =
            "mcvulkanrt.captureFirst.imageOracle";

    private static final Set<String> CAPTURE_FIRST_MIXINS = Set.of(
            "CaptureFirstGameRendererMixin",
            "CaptureFirstLevelExtractorMixin",
            "CaptureFirstTextureAtlasMixin",
            "SectionRenderDispatcherRenderSectionCaptureMixin",
            "SpriteAnimatedTextureAccessor",
            "SpriteAnimationFrameAccessor",
            "SpriteContentsAccessor",
            "SpriteContentsAnimationMixin",
            "TextureAtlasSpriteAccessor"
    );
    private static final Set<String> G6_WORLD_COMPOSITION_MIXINS = Set.of(
            "CaptureFirstAtlasManagerMixin",
            "FeaturePreparedFrameMixin",
            "FeaturePreparedGroupMixin",
            "FeatureRenderDispatcherAccessor",
            "GpuDeviceAccessor",
            "HudMixin",
            "LevelRendererMixin",
            "QuadParticleFeatureRendererMixin",
            "QuadParticlePreparedGroupAccessor",
            "RenderSetupAccessor",
            "RenderTypeAccessor",
            "RenderTypeFeatureGroupMixin",
            "StagedVertexBufferDrawAccessor",
            "StagedVertexBufferMixin",
            "TextureBindingAccessor",
            "VulkanGpuSurfaceMixin"
    );

    @Override
    public void onLoad(String mixinPackage) {
        RtClientRuntimeProfile.current();
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return allowsMixin(RtClientRuntimeProfile.current(), mixinClassName);
    }

    static boolean allowsMixin(RtClientRuntimeProfile profile, String mixinClassName) {
        String simpleName = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        if (profile == RtClientRuntimeProfile.CAPTURE_ONLY) {
            return CAPTURE_FIRST_MIXINS.contains(simpleName)
                    || (simpleName.equals("CaptureFirstLevelRendererMixin")
                    && Boolean.getBoolean(CAPTURE_FIRST_IMAGE_ORACLE_PROPERTY));
        }
        if (profile == RtClientRuntimeProfile.G5_PROVIDER_ONLY) {
            return CAPTURE_FIRST_MIXINS.contains(simpleName)
                    || (simpleName.equals("CaptureFirstLevelRendererMixin")
                    && Boolean.getBoolean(CAPTURE_FIRST_IMAGE_ORACLE_PROPERTY));
        }
        if (profile == RtClientRuntimeProfile.G6_WORLD_COMPOSITION) {
            return CAPTURE_FIRST_MIXINS.contains(simpleName)
                    || G6_WORLD_COMPOSITION_MIXINS.contains(simpleName)
                    || (simpleName.equals("CaptureFirstLevelRendererMixin")
                    && Boolean.getBoolean(CAPTURE_FIRST_IMAGE_ORACLE_PROPERTY));
        }
        return false;
    }

    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) { }
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode targetClass,
                                   String mixinClassName, IMixinInfo mixinInfo) { }
    @Override public void postApply(String targetClassName, ClassNode targetClass,
                                    String mixinClassName, IMixinInfo mixinInfo) { }
}

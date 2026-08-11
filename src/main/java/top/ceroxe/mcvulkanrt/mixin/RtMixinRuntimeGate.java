package top.ceroxe.mcvulkanrt.mixin;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import top.ceroxe.mcvulkanrt.RtClientRuntimeProfile;

import java.util.List;
import java.util.Set;

/** Keeps Minecraft hooks and their downstream owners on the same process runtime profile. */
public final class RtMixinRuntimeGate implements IMixinConfigPlugin {
    public static final String CAPTURE_FIRST_IMAGE_ORACLE_PROPERTY =
            "mcvulkanrt.captureFirst.imageOracle";
    private static final Set<String> SHARED_AUTHORITY_MIXINS = Set.of(
            "BlockEntityMixin",
            "ClientChunkCacheMixin",
            "ClientChunkCacheStorageMixin",
            "ClientLevelEntityCallbacksMixin",
            "ClientPacketListenerMixin",
            "LevelChunkMixin",
            "ParticleEngineMixin"
    );
    private static final Set<String> G2_ONLY_AUTHORITY_MIXINS = Set.of(
            "G2AuthorityBlockEntityRenderDispatcherMixin",
            "G2AuthorityClientLevelMixin",
            "G2AuthorityEntityRenderDispatcherMixin",
            "G2AuthorityGameRendererMixin",
            "G2AuthorityLevelExtractorMixin",
            "G2AuthorityModelManagerMixin"
    );
    /**
     * G3 still needs the authoritative world-transition input. This hook only emits the
     * LEVEL_CHANGED fact; it does not install a frame, actor, transient, or production owner.
     */
    private static final Set<String> G3_REGISTRY_LIFECYCLE_MIXINS = Set.of(
            "G2AuthorityLevelExtractorMixin"
    );
    /** G4 adds only the exact resource/config inputs required by its dependency revisions. */
    private static final Set<String> G4_CONTENT_DEPENDENCY_MIXINS = Set.of(
            "G4AuthorityClientLevelMixin",
            "G4AuthorityLevelExtractorMixin",
            "G4AuthorityModelManagerMixin"
    );
    /** G5 owns exact resource freezing plus G4's level/light inputs, but no G6+ render hooks. */
    private static final Set<String> G5_SNAPSHOT_MIXINS = Set.of(
            "G4AuthorityClientLevelMixin",
            "G4AuthorityLevelExtractorMixin",
            "MinecraftMixin",
            "ModelManagerMixin",
            "ModelManagerAccessor",
            "MultiPartModelAccessor",
            "SingleVariantAccessor",
            "WeightedVariantsAccessor",
            "TextureAtlasAccessor",
            "SpriteAnimatedTextureAccessor",
            "SpriteAnimationFrameAccessor",
            "SpriteContentsAccessor",
            "SpriteContentsAnimationMixin",
            "TextureAtlasSpriteAccessor"
    );
    /** CPU capture hooks required only by the opt-in G5 public-API Provider lane. */
    private static final Set<String> G5_PROVIDER_CAPTURE_MIXINS = Set.of(
            "CaptureFirstLevelExtractorMixin",
            "CaptureFirstTextureAtlasMixin",
            "SectionRenderDispatcherRenderSectionCaptureMixin"
    );
    /** The new G0 route proves only camera causality plus CPU-owned terrain capture. */
    private static final Set<String> CAPTURE_FIRST_MIXINS = Set.of(
            "CaptureFirstLevelExtractorMixin",
            "CaptureFirstGameRendererMixin",
            "CaptureFirstTextureAtlasMixin",
            "SectionRenderDispatcherRenderSectionCaptureMixin",
            "SpriteAnimatedTextureAccessor",
            "SpriteAnimationFrameAccessor",
            "SpriteContentsAccessor",
            "SpriteContentsAnimationMixin",
            "TextureAtlasSpriteAccessor"
    );
    private static final Set<String> G1_CAPTURE_MIXINS = Set.of(
            "CaptureFirstLevelExtractorMixin",
            "CaptureFirstGameRendererMixin",
            "CaptureFirstLevelRendererMixin",
            "CaptureFirstTextureAtlasMixin",
            "SectionRenderDispatcherRenderSectionCaptureMixin",
            "SpriteAnimatedTextureAccessor",
            "SpriteAnimationFrameAccessor",
            "SpriteContentsAccessor",
            "SpriteContentsAnimationMixin",
            "TextureAtlasSpriteAccessor"
    );
    private static final Set<String> G0_ONLY_CAPTURE_MIXINS = Set.of(
            "CaptureFirstLevelExtractorMixin",
            "CaptureFirstGameRendererMixin",
            "CaptureFirstTextureAtlasMixin"
    );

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
        return allowsMixin(RtClientRuntimeProfile.current(), mixinClassName);
    }

    static boolean allowsMixin(RtClientRuntimeProfile profile, String mixinClassName) {
        String simpleName = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        boolean providerCapture = profile == RtClientRuntimeProfile.G5_SNAPSHOT_ONLY
                && Boolean.getBoolean("mcvulkanrt.captureFirst.provider")
                && Boolean.getBoolean("mcvulkanrt.captureFirst.apiTranslation");
        if (profile == RtClientRuntimeProfile.G0_REFERENCE_ONLY) {
            return CAPTURE_FIRST_MIXINS.contains(simpleName)
                    || (simpleName.equals("CaptureFirstLevelRendererMixin")
                    && Boolean.getBoolean(CAPTURE_FIRST_IMAGE_ORACLE_PROPERTY));
        }
        if (profile == RtClientRuntimeProfile.G1_LIFECYCLE_ONLY) {
            return G1_CAPTURE_MIXINS.contains(simpleName);
        }
        if (G0_ONLY_CAPTURE_MIXINS.contains(simpleName)
                && !(providerCapture && G5_PROVIDER_CAPTURE_MIXINS.contains(simpleName))) {
            return false;
        }
        if (simpleName.equals("CaptureFirstLevelRendererMixin")) {
            // G5's normal Provider path has no framebuffer readback. The cumulative G1 Oracle
            // explicitly opts into this isolated hook, so the G5 smoke can retain the same
            // visual evidence without granting an ordinary G5 run a composition owner.
            return profile == RtClientRuntimeProfile.PRODUCTION
                    || providerCapture && Boolean.getBoolean(CAPTURE_FIRST_IMAGE_ORACLE_PROPERTY);
        }
        if (profile == RtClientRuntimeProfile.G2_AUTHORITY_ONLY) {
            return SHARED_AUTHORITY_MIXINS.contains(simpleName)
                    || G2_ONLY_AUTHORITY_MIXINS.contains(simpleName);
        }
        if (profile == RtClientRuntimeProfile.G3_REGISTRY_ONLY) {
            return SHARED_AUTHORITY_MIXINS.contains(simpleName)
                    || G3_REGISTRY_LIFECYCLE_MIXINS.contains(simpleName);
        }
        if (profile == RtClientRuntimeProfile.G4_CONTENT_DEPENDENCY_ONLY) {
            return SHARED_AUTHORITY_MIXINS.contains(simpleName)
                    || G4_CONTENT_DEPENDENCY_MIXINS.contains(simpleName);
        }
        if (profile == RtClientRuntimeProfile.G5_SNAPSHOT_ONLY
                || profile == RtClientRuntimeProfile.G6_SEMANTIC_ONLY
                || profile == RtClientRuntimeProfile.G7_ASSET_COMPILATION_ONLY) {
            return SHARED_AUTHORITY_MIXINS.contains(simpleName)
                    || G5_SNAPSHOT_MIXINS.contains(simpleName)
                    || (providerCapture && G5_PROVIDER_CAPTURE_MIXINS.contains(simpleName));
        }
        if (!profile.installsProductionHooks()) return false;
        // Production already has the richer LevelExtractor/ModelManager hooks. Letting an
        // isolated G4 input hook through here would duplicate the same authority fact.
        return !G2_ONLY_AUTHORITY_MIXINS.contains(simpleName)
                && !G4_CONTENT_DEPENDENCY_MIXINS.contains(simpleName);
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

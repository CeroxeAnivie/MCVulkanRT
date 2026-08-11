package top.ceroxe.mcvulkanrt.mixin;

import java.util.Set;
import top.ceroxe.mcvulkanrt.RtClientRuntimeProfile;

/** Proves that the new route cannot reacquire retired authority or semantic hooks. */
public final class RtMixinRuntimeGateSelfTest {
    private static final Set<String> CAPTURE = Set.of(
            "CaptureFirstGameRendererMixin", "CaptureFirstLevelExtractorMixin",
            "CaptureFirstTextureAtlasMixin", "SectionRenderDispatcherRenderSectionCaptureMixin",
            "SpriteAnimatedTextureAccessor", "SpriteAnimationFrameAccessor",
            "SpriteContentsAccessor", "SpriteContentsAnimationMixin", "TextureAtlasSpriteAccessor");
    private static final Set<String> COMPOSITION = Set.of(
            "CaptureFirstAtlasManagerMixin", "FeaturePreparedFrameMixin", "FeaturePreparedGroupMixin", "FeatureRenderDispatcherAccessor",
            "GpuDeviceAccessor", "HudMixin", "LevelRendererMixin", "RenderSetupAccessor",
            "RenderTypeAccessor", "RenderTypeFeatureGroupMixin", "StagedVertexBufferDrawAccessor",
            "StagedVertexBufferMixin", "TextureBindingAccessor", "VulkanGpuSurfaceMixin");
    private static final Set<String> RETIRED = Set.of(
            "BlockEntityMixin", "ClientChunkCacheMixin", "ClientChunkCacheStorageMixin",
            "ClientLevelEntityCallbacksMixin", "ClientPacketListenerMixin", "LevelChunkMixin",
            "ParticleEngineMixin", "MinecraftMixin", "ModelManagerMixin", "ModelManagerAccessor",
            "TextureManagerMixin", "BlockEntityRenderDispatcherMixin", "EntityRenderDispatcherMixin",
            "ClientLevelMixin", "MovingBlockFeatureRendererMixin", "QuadParticleRenderStateMixin",
            "G2AuthorityLevelExtractorMixin", "G4AuthorityLevelExtractorMixin");

    private RtMixinRuntimeGateSelfTest() { }

    public static void main(String[] args) {
        for (RtClientRuntimeProfile profile : RtClientRuntimeProfile.values()) {
            for (String mixin : CAPTURE) require(allowed(profile, mixin),
                    profile + " rejected capture hook " + mixin);
            for (String mixin : RETIRED) require(!allowed(profile, mixin),
                    profile + " allowed retired hook " + mixin);
            for (String mixin : COMPOSITION) {
                boolean expected = profile == RtClientRuntimeProfile.G6_WORLD_COMPOSITION;
                require(allowed(profile, mixin) == expected,
                        profile + " composition decision mismatch for " + mixin);
            }
        }
        String previous = System.getProperty(RtMixinRuntimeGate.CAPTURE_FIRST_IMAGE_ORACLE_PROPERTY);
        try {
            System.clearProperty(RtMixinRuntimeGate.CAPTURE_FIRST_IMAGE_ORACLE_PROPERTY);
            require(!allowed(RtClientRuntimeProfile.CAPTURE_ONLY, "CaptureFirstLevelRendererMixin"),
                    "image oracle hook was enabled without its switch");
            System.setProperty(RtMixinRuntimeGate.CAPTURE_FIRST_IMAGE_ORACLE_PROPERTY, "true");
            require(allowed(RtClientRuntimeProfile.CAPTURE_ONLY, "CaptureFirstLevelRendererMixin"),
                    "image oracle switch did not enable its isolated hook");
        } finally {
            if (previous == null) System.clearProperty(RtMixinRuntimeGate.CAPTURE_FIRST_IMAGE_ORACLE_PROPERTY);
            else System.setProperty(RtMixinRuntimeGate.CAPTURE_FIRST_IMAGE_ORACLE_PROPERTY, previous);
        }
        System.out.printf("CAPTURE_FIRST_MIXIN_PROFILE_PASS capture=%d composition=%d retired=%d%n",
                CAPTURE.size(), COMPOSITION.size(), RETIRED.size());
    }

    private static boolean allowed(RtClientRuntimeProfile profile, String simpleName) {
        return RtMixinRuntimeGate.allowsMixin(profile,
                "top.ceroxe.mcvulkanrt.mixin." + simpleName);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

package top.ceroxe.mcvulkanrt.mixin;

import top.ceroxe.mcvulkanrt.RtClientRuntimeProfile;

import java.util.Set;

/** Proves that each isolated runtime transforms exactly the classes whose owners it installs. */
public final class RtMixinRuntimeGateSelfTest {
    private static final Set<String> G2_SHARED = Set.of(
            "BlockEntityMixin",
            "ClientChunkCacheMixin",
            "ClientChunkCacheStorageMixin",
            "ClientLevelEntityCallbacksMixin",
            "ClientPacketListenerMixin",
            "LevelChunkMixin",
            "ParticleEngineMixin"
    );
    private static final Set<String> G2_ONLY = Set.of(
            "G2AuthorityBlockEntityRenderDispatcherMixin",
            "G2AuthorityClientLevelMixin",
            "G2AuthorityEntityRenderDispatcherMixin",
            "G2AuthorityGameRendererMixin",
            "G2AuthorityLevelExtractorMixin",
            "G2AuthorityModelManagerMixin"
    );
    private static final Set<String> G4_ONLY = Set.of(
            "G4AuthorityClientLevelMixin",
            "G4AuthorityLevelExtractorMixin",
            "G4AuthorityModelManagerMixin"
    );
    private static final Set<String> G5_RESOURCE = Set.of(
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
    private static final Set<String> PRODUCTION_ONLY_SAMPLES = Set.of(
            "GameRendererMixin",
            "HudMixin",
            "LevelExtractorMixin",
            "VulkanGpuSurfaceMixin",
            "SectionRenderDispatcherRenderSectionCaptureMixin"
    );
    private static final Set<String> CAPTURE_FIRST = Set.of(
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
    private static final String G1_IMAGE_CAPTURE = "CaptureFirstLevelRendererMixin";

    private RtMixinRuntimeGateSelfTest() {
    }

    public static void main(String[] args) {
        for (String mixin : union(
                G2_SHARED, G2_ONLY, G4_ONLY, G5_RESOURCE, PRODUCTION_ONLY_SAMPLES,
                Set.of(G1_IMAGE_CAPTURE))) {
            if (!CAPTURE_FIRST.contains(mixin)) {
                require(!allowed(RtClientRuntimeProfile.G0_REFERENCE_ONLY, mixin),
                        "G0 allowed " + mixin);
            }
            if (!CAPTURE_FIRST.contains(mixin) && !mixin.equals(G1_IMAGE_CAPTURE)) {
                require(!allowed(RtClientRuntimeProfile.G1_LIFECYCLE_ONLY, mixin),
                        "G1 allowed " + mixin);
            }
        }
        for (String mixin : Set.of(
                "CaptureFirstLevelExtractorMixin",
                "CaptureFirstGameRendererMixin",
                "CaptureFirstTextureAtlasMixin")) {
            require(allowed(RtClientRuntimeProfile.G0_REFERENCE_ONLY, mixin),
                    "G0 rejected capture-first mixin " + mixin);
            require(allowed(RtClientRuntimeProfile.G1_LIFECYCLE_ONLY, mixin),
                    "G1 rejected shared capture mixin " + mixin);
        }
        require(allowed(RtClientRuntimeProfile.G1_LIFECYCLE_ONLY,
                        "SectionRenderDispatcherRenderSectionCaptureMixin"),
                "G1 rejected the shared section terrain capture mixin");
        require(allowed(RtClientRuntimeProfile.G1_LIFECYCLE_ONLY, G1_IMAGE_CAPTURE),
                "G1 rejected the opaque image capture mixin");
        require(allowed(RtClientRuntimeProfile.PRODUCTION, G1_IMAGE_CAPTURE),
                "production rejected the shared opaque image capture mixin");
        require(!allowed(RtClientRuntimeProfile.G2_AUTHORITY_ONLY, G1_IMAGE_CAPTURE),
                "G2 acquired the G1-only image capture mixin");
        String previousImageOracle = System.getProperty(
                RtMixinRuntimeGate.CAPTURE_FIRST_IMAGE_ORACLE_PROPERTY);
        try {
            System.setProperty(RtMixinRuntimeGate.CAPTURE_FIRST_IMAGE_ORACLE_PROPERTY, "true");
            require(allowed(RtClientRuntimeProfile.G0_REFERENCE_ONLY, G1_IMAGE_CAPTURE),
                    "capture-first image Oracle switch did not add the isolated G1 hook to G0");
        } finally {
            if (previousImageOracle == null) {
                System.clearProperty(RtMixinRuntimeGate.CAPTURE_FIRST_IMAGE_ORACLE_PROPERTY);
            } else {
                System.setProperty(
                        RtMixinRuntimeGate.CAPTURE_FIRST_IMAGE_ORACLE_PROPERTY,
                        previousImageOracle);
            }
        }
        require(!allowed(RtClientRuntimeProfile.PRODUCTION, "CaptureFirstLevelExtractorMixin"),
                "production duplicated the G0-only camera capture mixin");
        require(!allowed(RtClientRuntimeProfile.PRODUCTION, "CaptureFirstGameRendererMixin"),
                "production duplicated the G0-only world-frame capture mixin");
        require(!allowed(RtClientRuntimeProfile.PRODUCTION, "CaptureFirstTextureAtlasMixin"),
                "production duplicated the G0-only atlas capture mixin");
        String previousProvider = System.getProperty("mcvulkanrt.captureFirst.provider");
        String previousApiTranslation = System.getProperty("mcvulkanrt.captureFirst.apiTranslation");
        String previousG5ImageOracle = System.getProperty(
                RtMixinRuntimeGate.CAPTURE_FIRST_IMAGE_ORACLE_PROPERTY);
        try {
            System.clearProperty("mcvulkanrt.captureFirst.provider");
            System.clearProperty("mcvulkanrt.captureFirst.apiTranslation");
            require(!allowed(RtClientRuntimeProfile.G5_SNAPSHOT_ONLY,
                            "CaptureFirstLevelExtractorMixin"),
                    "G5 enabled the Provider capture hook without both feature switches");
            require(!allowed(RtClientRuntimeProfile.G5_SNAPSHOT_ONLY,
                            "CaptureFirstTextureAtlasMixin"),
                    "G5 enabled the Provider atlas hook without both feature switches");
            System.setProperty("mcvulkanrt.captureFirst.provider", "true");
            System.setProperty("mcvulkanrt.captureFirst.apiTranslation", "true");
            require(allowed(RtClientRuntimeProfile.G5_SNAPSHOT_ONLY,
                            "CaptureFirstLevelExtractorMixin"),
                    "G5 Provider capture did not allow the camera/scene hook");
            require(allowed(RtClientRuntimeProfile.G5_SNAPSHOT_ONLY,
                            "CaptureFirstTextureAtlasMixin"),
                    "G5 Provider capture did not allow the atlas hook");
            require(allowed(RtClientRuntimeProfile.G5_SNAPSHOT_ONLY,
                            "SectionRenderDispatcherRenderSectionCaptureMixin"),
                    "G5 Provider capture did not allow the section hook");
            require(!allowed(RtClientRuntimeProfile.G5_SNAPSHOT_ONLY, G1_IMAGE_CAPTURE),
                    "G5 enabled the image Oracle hook without the explicit Oracle switch");
            System.setProperty(RtMixinRuntimeGate.CAPTURE_FIRST_IMAGE_ORACLE_PROPERTY, "true");
            require(allowed(RtClientRuntimeProfile.G5_SNAPSHOT_ONLY, G1_IMAGE_CAPTURE),
                    "G5 cumulative image Oracle did not allow its isolated framebuffer hook");
        } finally {
            restoreProperty("mcvulkanrt.captureFirst.provider", previousProvider);
            restoreProperty("mcvulkanrt.captureFirst.apiTranslation", previousApiTranslation);
            restoreProperty(
                    RtMixinRuntimeGate.CAPTURE_FIRST_IMAGE_ORACLE_PROPERTY, previousG5ImageOracle);
        }
        for (String mixin : G4_ONLY) {
            require(allowed(RtClientRuntimeProfile.G4_CONTENT_DEPENDENCY_ONLY, mixin),
                    "G4 rejected its content input mixin " + mixin);
            require(!allowed(RtClientRuntimeProfile.G3_REGISTRY_ONLY, mixin),
                    "G3 allowed a G4 content input mixin " + mixin);
            require(!allowed(RtClientRuntimeProfile.PRODUCTION, mixin),
                    "production allowed duplicate G4 mixin " + mixin);
            boolean requiredByG5 = !mixin.equals("G4AuthorityModelManagerMixin");
            require(allowed(RtClientRuntimeProfile.G5_SNAPSHOT_ONLY, mixin) == requiredByG5,
                    "G5 selected the wrong isolated G4 input hook " + mixin);
            require(allowed(RtClientRuntimeProfile.G6_SEMANTIC_ONLY, mixin) == requiredByG5,
                    "G6 selected the wrong isolated G4 input hook " + mixin);
            require(allowed(RtClientRuntimeProfile.G7_ASSET_COMPILATION_ONLY, mixin)
                            == requiredByG5,
                    "G7 selected the wrong isolated G4 input hook " + mixin);
        }
        for (String mixin : G5_RESOURCE) {
            require(allowed(RtClientRuntimeProfile.G5_SNAPSHOT_ONLY, mixin),
                    "G5 rejected required resource snapshot mixin " + mixin);
            require(allowed(RtClientRuntimeProfile.G6_SEMANTIC_ONLY, mixin),
                    "G6 rejected required resource snapshot mixin " + mixin);
            require(allowed(RtClientRuntimeProfile.G7_ASSET_COMPILATION_ONLY, mixin),
                    "G7 rejected required resource snapshot mixin " + mixin);
            require(allowed(RtClientRuntimeProfile.PRODUCTION, mixin),
                    "production rejected shared G5 resource mixin " + mixin);
            require(!allowed(RtClientRuntimeProfile.G4_CONTENT_DEPENDENCY_ONLY, mixin),
                    "G4 allowed G5 resource owner " + mixin);
            require(!allowed(RtClientRuntimeProfile.G3_REGISTRY_ONLY, mixin),
                    "G3 allowed G5 resource owner " + mixin);
        }
        for (String mixin : G2_SHARED) {
            require(allowed(RtClientRuntimeProfile.G4_CONTENT_DEPENDENCY_ONLY, mixin),
                    "G4 rejected shared authority mixin " + mixin);
            require(allowed(RtClientRuntimeProfile.G5_SNAPSHOT_ONLY, mixin),
                    "G5 rejected shared authority mixin " + mixin);
            require(allowed(RtClientRuntimeProfile.G6_SEMANTIC_ONLY, mixin),
                    "G6 rejected shared authority mixin " + mixin);
        }
        for (String mixin : G2_SHARED) {
            require(allowed(RtClientRuntimeProfile.G2_AUTHORITY_ONLY, mixin),
                    "G2 rejected shared authority mixin " + mixin);
            require(allowed(RtClientRuntimeProfile.G3_REGISTRY_ONLY, mixin),
                    "G3 rejected shared authority mixin " + mixin);
            require(allowed(RtClientRuntimeProfile.PRODUCTION, mixin),
                    "production rejected shared authority mixin " + mixin);
        }
        for (String mixin : G2_ONLY) {
            require(allowed(RtClientRuntimeProfile.G2_AUTHORITY_ONLY, mixin),
                    "G2 rejected isolated authority mixin " + mixin);
            require(!allowed(RtClientRuntimeProfile.G4_CONTENT_DEPENDENCY_ONLY, mixin),
                    "G4 allowed duplicate or out-of-scope G2 mixin " + mixin);
            require(!allowed(RtClientRuntimeProfile.PRODUCTION, mixin),
                    "production allowed duplicate G2-only mixin " + mixin);
            if (mixin.equals("G2AuthorityLevelExtractorMixin")) {
                require(allowed(RtClientRuntimeProfile.G3_REGISTRY_ONLY, mixin),
                        "G3 rejected the required world-transition input hook");
            } else {
                require(!allowed(RtClientRuntimeProfile.G3_REGISTRY_ONLY, mixin),
                        "G3 allowed G2-only downstream mixin " + mixin);
            }
        }
        for (String mixin : PRODUCTION_ONLY_SAMPLES) {
            require(!allowed(RtClientRuntimeProfile.G2_AUTHORITY_ONLY, mixin),
                    "G2 allowed production mixin " + mixin);
            require(!allowed(RtClientRuntimeProfile.G4_CONTENT_DEPENDENCY_ONLY, mixin),
                    "G4 allowed production mixin " + mixin);
            require(!allowed(RtClientRuntimeProfile.G6_SEMANTIC_ONLY, mixin),
                    "G6 allowed production mixin " + mixin);
            require(allowed(RtClientRuntimeProfile.PRODUCTION, mixin),
                    "production rejected " + mixin);
            require(!allowed(RtClientRuntimeProfile.G3_REGISTRY_ONLY, mixin),
                    "G3 allowed production mixin " + mixin);
        }
        System.out.printf("G2_MIXIN_PROFILE_PASS shared=%d isolated=%d%n",
                G2_SHARED.size(), G2_ONLY.size());
    }

    private static boolean allowed(RtClientRuntimeProfile profile, String simpleName) {
        return RtMixinRuntimeGate.allowsMixin(profile, "top.ceroxe.mcvulkanrt.mixin." + simpleName);
    }

    @SafeVarargs
    private static Set<String> union(Set<String>... groups) {
        java.util.HashSet<String> result = new java.util.HashSet<>();
        for (Set<String> group : groups) result.addAll(group);
        return Set.copyOf(result);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void restoreProperty(String name, String value) {
        if (value == null) System.clearProperty(name);
        else System.setProperty(name, value);
    }
}

package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldPublication;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.reflect.Modifier;
import java.util.Set;

/**
 * Guards the bridge replacement boundary without Minecraft or Vulkan runtime.
 * The old bridge owned a second renderer and exposed an independent terrain
 * residency write. Reintroducing either would restore the two-world-clock bug.
 */
public final class MinecraftBridgeArchitectureSelfTest {
    private MinecraftBridgeArchitectureSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        require(RendererSceneObservationPort.class.getMethod("onWorldPublication", RendererWorldPublication.class) != null,
                "scene port must expose the versioned world publication");
        requireScenePortContainsOnlyPublicationAndDynamicObservations();
        requireNoMethod("onTerrainResidency");
        requireNoTerrainBypassMethods();
        requireExplicitMixinFacade();
        requireAbsent("top.ceroxe.mcvulkanrt.bridge.MinecraftBridge");
        requireAbsent("top.ceroxe.mcvulkanrt.bridge.RendererClientLifecycle");
        requireAbsent("top.ceroxe.mcvulkanrt.bridge.runtime.MinecraftRendererBridge");
        requireAbsent("top.ceroxe.mcvulkanrt.bridge.MinecraftTerrainPublicationOwner");
        requireSourceAdmissionOwnershipIsNotSplitBackIntoRuntime();
        requireTerrainResidencyOwnershipIsNotSplitBackIntoRuntime();
        requireBlockMutationOwnershipIsNotSplitBackIntoRuntime();
        requireSourcePublicationTransactionOwnership();
        requireVisibilityAndFrameEndTransactionOwnership();
        requireDynamicAndMaterialLifecycleOwnership();
        requireSingleLifecycleClock();
        requireUnconditionalImmutableSourceRequestBoundary();
        System.out.println("MinecraftBridgeArchitectureSelfTest passed");
    }

    private static void requireNoMethod(String name) {
        for (var method : RendererSceneObservationPort.class.getMethods()) {
            if (method.getName().equals(name)) {
                throw new AssertionError("retired direct scene API is visible: " + name);
            }
        }
    }

    private static void requireScenePortContainsOnlyPublicationAndDynamicObservations() {
        Set<String> allowed = Set.of(
                "onWorldPublication",
                "onObservedDynamicScene",
                "onObservedDynamicFrameCollectionStart",
                "onObservedDynamicFrameCollectionEnd",
                "onObservedDynamicPrimitive",
                "onObservedDynamicModelObservation",
                "onObservedDynamicParticle",
                "onObservedDynamicBeam",
                "onObservedDynamicBlockDecal",
                "onObservedDynamicWeatherColumn",
                "onObservedDynamicCelestialBody",
                "onObservedDynamicLight",
                "onObservedDynamicEnvironmentState",
                "onObservedDynamicSceneClear"
        );
        for (var method : RendererSceneObservationPort.class.getDeclaredMethods()) {
            require(allowed.contains(method.getName()),
                    "scene port exposes an unreviewed renderer mutation: " + method.getName());
        }
    }

    private static void requireNoTerrainBypassMethods() {
        String[] retired = {
                "onForegroundSectionSnapshotReplacements",
                "onVisibleSectionKeys",
                "onSectionDirtyWithNeighbors",
                "onSectionRangeDirty",
                "onBlockMutation",
                "onBlockMutationSectionSnapshot",
                "onChunkPacketReplacement",
                "onChunkUnload"
        };
        for (String method : retired) {
            requireNoMethod(method);
        }
        try {
            Class<?> core = Class.forName(
                    "top.ceroxe.mcvulkanrt.renderer.RendererCore",
                    false,
                    MinecraftBridgeArchitectureSelfTest.class.getClassLoader()
            );
            core.getMethod("sceneIngress");
            throw new AssertionError("mutable scene ingress escaped RendererCore");
        } catch (NoSuchMethodException expected) {
            // Expected: host code can query ownership but cannot bypass publication.
        } catch (ClassNotFoundException missing) {
            throw new AssertionError("renderer core is missing", missing);
        }
        try {
            Class<?> ingress = Class.forName(
                    "top.ceroxe.mcvulkanrt.renderer.RendererSceneIngress",
                    false,
                    MinecraftBridgeArchitectureSelfTest.class.getClassLoader()
            );
            require(!Modifier.isPublic(ingress.getModifiers()),
                    "mutable scene ingress must stay renderer-internal");
        } catch (ClassNotFoundException missing) {
            throw new AssertionError("renderer scene ingress is missing", missing);
        }
    }

    private static void requireExplicitMixinFacade() throws Exception {
        Class<?> facade = Class.forName(
                "top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks",
                false,
                MinecraftBridgeArchitectureSelfTest.class.getClassLoader()
        );
        require(facade.getSuperclass() == Object.class,
                "mixin facade must not inherit the complete bridge runtime surface");
        require(facade.getDeclaredFields().length == 0,
                "mixin facade must remain stateless");
        Set<String> allowed = Set.of(
                "frameStart", "frameEnd", "frameThrottleState",
                "levelLoadingScreenHidden", "levelLoadingScreenReady", "takeoverLifecycleEdge",
                "worldChanged", "clientLevelCleared", "shutdownClient", "textureAnimationsTick",
                "resourceReloadObserved", "applyCompletedResourceReloads",
                "vanillaWorldFrameGraphBegin", "vanillaWorldFrameGraphEnd",
                "prepareRtTerrainFrame", "pumpRtBootstrap", "gameLevelRenderStart", "gameLevelRenderEnd",
                "levelRendererStart", "levelRendererFrameState", "visibleSections",
                "compiledSectionMeshProduced", "levelExtractorSectionUpdateSource",
                "immutableSourceTargetSectionKeys", "requestVisibleSectionsForImmutableSource",
                "frustumVisibleSectionsPublished", "levelRendererEnd", "lightmapRenderState",
                "skyRenderState", "environmentRenderState", "dynamicFrameCollectionStart",
                "dynamicFrameCollectionEnd", "dynamicPrimitive", "dynamicModelObservation",
                "dynamicParticle", "dynamicBeam", "dynamicBlockDecal",
                "tryReplaceLevelRender", "tryReplaceLevelRenderBeforeVanillaWorldFrameGraph",
                "decideWorldPassBeforeVanillaFrameGraph", "consumeRtOwnedWorldFrameGraph",
                "renderReplacementOwnsWorldTail", "capturesDynamicWorldFacts", "dynamicEntityTerrainReady",
                "sectionDirty", "sectionDirtyWithNeighbors", "sectionRangeDirty", "blockStateChanged",
                "chunkPacketReplaced", "chunkDropped", "clientChunkCacheCenterUpdated",
                "clientChunkCacheRadiusUpdated"
        );
        for (var method : facade.getDeclaredMethods()) {
            require(Modifier.isPublic(method.getModifiers()) && Modifier.isStatic(method.getModifiers()),
                    "mixin facade entry must be public static: " + method.getName());
            require(allowed.contains(method.getName()),
                    "mixin facade exposes an unreviewed entry: " + method.getName());
        }
    }

    private static void requireAbsent(String className) throws Exception {
        try {
            Class.forName(className, false, MinecraftBridgeArchitectureSelfTest.class.getClassLoader());
            throw new AssertionError("retired bridge class is still loadable: " + className);
        } catch (ClassNotFoundException expected) {
            // Expected: the replacement must not leave an executable compatibility path behind.
        }
    }

    private static void requireSourceAdmissionOwnershipIsNotSplitBackIntoRuntime() throws Exception {
        Class<?> runtime = Class.forName(
                "top.ceroxe.mcvulkanrt.bridge.RenderObservationRuntime",
                false,
                MinecraftBridgeArchitectureSelfTest.class.getClassLoader()
        );
        requireDeclaredField(runtime, "SOURCE_ADMISSION");
        requireDeclaredField(runtime, "SOURCE_PUBLICATIONS");
        requireNoDeclaredField(runtime, "IMMUTABLE_SOURCE_ADMISSION_TARGET");
        requireNoDeclaredField(runtime, "COMPILED_SECTION_SNAPSHOT_INBOX");
        requireNoDeclaredField(runtime, "ASYNC_FALLBACK_SNAPSHOT_PIPELINE");
        requireNoDeclaredField(runtime, "PENDING_SECTION_REFRESHES");
        requireDeclaredField(runtime, "CHUNK_INGRESS");
        requireNoDeclaredField(runtime, "PENDING_CHUNK_REPLACEMENTS");
        requireNoDeclaredField(runtime, "PENDING_RESIDENT_CHUNK_REPLACEMENTS");
        requireNoDeclaredField(runtime, "PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS");
        requireNoDeclaredField(runtime, "SNAPSHOTTED_CHUNK_KEYS");
        requireNoDeclaredField(runtime, "BACKGROUND_CHUNK_INVALIDATION_KEYS");
        requireNoDeclaredField(runtime, "latestPacketGenerationByChunk");
        requireNoDeclaredField(runtime, "admittedPacketGenerationByChunk");
        requireDeclaredField(runtime, "RESIDENT_WINDOW");
        requireNoDeclaredField(runtime, "RESIDENT_WINDOW_SNAPSHOT");
        requireNoDeclaredField(runtime, "RESIDENT_ONLY_CHUNK_COUNT_CACHE");
        requireNoDeclaredField(runtime, "CLIENT_CHUNK_CACHE_WINDOW");
        requireNoDeclaredField(runtime, "lastImmutableSourceRequestFrame");
        requireNoDeclaredField(runtime, "nextSourceRecoveryDiagnosticNanos");
        requireDeclaredField(runtime, "EXTRACTION_TARGETS");
        requireNoDeclaredField(runtime, "RT_SOURCE_PREPARATION_TARGET");
        requireNoDeclaredField(runtime, "EFFECTIVE_EXTRACTION_TARGET");
        requireNoDeclaredMethod(
                "top.ceroxe.mcvulkanrt.bridge.RenderObservationRuntime",
                "foregroundColumnsRequiringAdmission"
        );
        requireNoDeclaredMethod(
                "top.ceroxe.mcvulkanrt.mixin.SectionRenderDispatcherCompileTaskMixin",
                "mcvulkanrt$compileRtOwnedMetadata"
        );
    }

    private static void requireTerrainResidencyOwnershipIsNotSplitBackIntoRuntime() throws Exception {
        Class<?> runtime = Class.forName(
                "top.ceroxe.mcvulkanrt.bridge.RenderObservationRuntime",
                false,
                MinecraftBridgeArchitectureSelfTest.class.getClassLoader()
        );
        requireDeclaredField(runtime, "TERRAIN_RESIDENCY");
        requireNoDeclaredField(runtime, "TERRAIN_PUBLICATIONS");
        requireNoDeclaredField(runtime, "WORLD_PUBLICATION_COORDINATOR");
        requireNoDeclaredFieldOfType(runtime, "top.ceroxe.mcvulkanrt.bridge.TerrainResidencyCoordinator");
        requireNoDeclaredFieldOfType(runtime, "top.ceroxe.mcvulkanrt.bridge.MinecraftWorldPublicationCoordinator");
        Class<?> owner = Class.forName(
                "top.ceroxe.mcvulkanrt.bridge.MinecraftTerrainResidencyOwner",
                false,
                MinecraftBridgeArchitectureSelfTest.class.getClassLoader()
        );
        requireDeclaredField(owner, "residency");
        requireDeclaredField(owner, "publications");
        requireDeclaredFieldOfType(owner, "top.ceroxe.mcvulkanrt.bridge.TerrainResidencyCoordinator");
        requireDeclaredFieldOfType(owner, "top.ceroxe.mcvulkanrt.bridge.MinecraftWorldPublicationCoordinator");
        requireNoDeclaredMethod(
                "top.ceroxe.mcvulkanrt.bridge.RenderObservationRuntime",
                "publishTerrainResidency"
        );
    }

    private static void requireDynamicAndMaterialLifecycleOwnership() throws Exception {
        Class<?> collector = Class.forName(
                "top.ceroxe.mcvulkanrt.renderer.DynamicRenderSceneCollector",
                false,
                MinecraftBridgeArchitectureSelfTest.class.getClassLoader()
        );
        collector.getDeclaredMethod("resetCapturedModelObservationsForWorld");
        requireAbsentNestedClass(collector, "CaptureModelSlot");
        requirePresent("top.ceroxe.mcvulkanrt.renderer.CapturedModelObservationRegistry");

        Class<?> materialResolver = Class.forName(
                "top.ceroxe.mcvulkanrt.bridge.VanillaModelMaterialResolver",
                false,
                MinecraftBridgeArchitectureSelfTest.class.getClassLoader()
        );
        materialResolver.getMethod("resetClientCaches");
        requirePresent("top.ceroxe.mcvulkanrt.bridge.VanillaModelMaterialCache");
        requirePresent("top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialGenerationOwner");
        requirePresent("top.ceroxe.mcvulkanrt.bridge.material.VanillaQuadGeometry");
        requirePresent("top.ceroxe.mcvulkanrt.bridge.material.VanillaTexturePixels");
        requireNoDeclaredMethod(
                "top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor",
                "reorderFaceUvsForGeneratedVertices"
        );
        requireNoDeclaredMethod(
                "top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor",
                "copyFramePixels"
        );
        requireNoDeclaredMethod(
                "top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor",
                "copyFrameMipPixels"
        );
        requireNoDeclaredMethod(
                "top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor",
                "copyMipImagePixels"
        );

        Class<?> submitContext = Class.forName(
                "top.ceroxe.mcvulkanrt.bridge.VanillaSubmitCaptureContext",
                false,
                MinecraftBridgeArchitectureSelfTest.class.getClassLoader()
        );
        submitContext.getMethod("resetClientCaches");
        requireDeclaredField(submitContext, "WORLD_CAPTURE_CACHE");
        requireDeclaredField(submitContext, "lifecycleEpoch");
        requireNoDeclaredField(submitContext, "OWNER_CUSTOM_ASSETS");
        requireNoDeclaredField(submitContext, "OWNER_SUBMISSION_SLOTS");
        requirePresent("top.ceroxe.mcvulkanrt.bridge.VanillaDynamicCaptureCache");

        Class<?> captureSession = Class.forName(
                "top.ceroxe.mcvulkanrt.bridge.VanillaCaptureSession",
                false,
                MinecraftBridgeArchitectureSelfTest.class.getClassLoader()
        );
        requireDeclaredField(captureSession, "lifecycleEpoch");
    }

    private static void requireSingleLifecycleClock() throws Exception {
        Class<?> runtime = Class.forName(
                "top.ceroxe.mcvulkanrt.bridge.RenderObservationRuntime",
                false,
                MinecraftBridgeArchitectureSelfTest.class.getClassLoader()
        );
        requireDeclaredField(runtime, "WORLD_LIFECYCLE");
        Class<?> owner = Class.forName(
                "top.ceroxe.mcvulkanrt.bridge.MinecraftWorldLifecycleOwner",
                false,
                MinecraftBridgeArchitectureSelfTest.class.getClassLoader()
        );
        requireDeclaredField(owner, "epochs");
        requireDeclaredField(owner, "resourceReloads");
        requirePresent("top.ceroxe.mcvulkanrt.bridge.MinecraftLifecycleEpochs");
        requirePresent("top.ceroxe.mcvulkanrt.bridge.MinecraftResourceReloadOwner");
        requireDeclaredField(runtime, "RESOURCE_RELOADS");
        requirePresent("top.ceroxe.mcvulkanrt.bridge.MinecraftChunkFlushOwner");
        requireDeclaredField(runtime, "CHUNK_FLUSH");
        requirePresent("top.ceroxe.mcvulkanrt.bridge.MinecraftChunkSourceAdmissionOwner");
        requireDeclaredField(runtime, "CHUNK_SOURCE_ADMISSION");
        requirePresent("top.ceroxe.mcvulkanrt.bridge.MinecraftChunkFlushTransactionOwner");
        requireDeclaredField(runtime, "CHUNK_FLUSH_TRANSACTIONS");
        requireNoDeclaredMethod(
                "top.ceroxe.mcvulkanrt.bridge.RenderObservationRuntime",
                "flushPendingChunkReplacementBatch"
        );
        requireNoDeclaredMethod(
                "top.ceroxe.mcvulkanrt.bridge.RenderObservationRuntime",
                "classifyDeferredChunkPackets"
        );
        requireNoDeclaredMethod(
                "top.ceroxe.mcvulkanrt.bridge.RenderObservationRuntime",
                "flushPendingForegroundSectionReplacementBatch"
        );
        requirePresent("top.ceroxe.mcvulkanrt.bridge.MinecraftChunkAdmissionOwner");
        requireDeclaredField(runtime, "CHUNK_ADMISSION");
        requirePresent("top.ceroxe.mcvulkanrt.bridge.MinecraftResidentWindowOwner");
        requireDeclaredField(runtime, "RESIDENT_WINDOWS");
        requirePresent("top.ceroxe.mcvulkanrt.bridge.MinecraftSourceRequestOwner");
        requireDeclaredField(runtime, "SOURCE_REQUESTS");
        requirePresent("top.ceroxe.mcvulkanrt.bridge.MinecraftSectionRefreshOwner");
        requireDeclaredField(runtime, "SECTION_REFRESHES");
        requireNoDeclaredMethod(
                "top.ceroxe.mcvulkanrt.bridge.RenderObservationRuntime",
                "recordInteractiveRefreshDecision"
        );
        requireNoDeclaredMethod(
                "top.ceroxe.mcvulkanrt.bridge.RenderObservationRuntime",
                "recordSourceRecoveryDecision"
        );
        requireNoDeclaredMethod(
                "top.ceroxe.mcvulkanrt.bridge.RenderObservationRuntime",
                "shouldEnqueueChunkSnapshot"
        );
        requireNoDeclaredMethod("top.ceroxe.mcvulkanrt.MCVulkanRT", "shutdownClient");
        requireNoDeclaredMethod("top.ceroxe.mcvulkanrt.bridge.MinecraftWorldLifecycleOwner", "clearClient");
    }

    /**
     * Guards the bootstrap edge that a pure owner test cannot observe: RT must be able to create
     * dirty work when vanilla currently exposes no section-update iteration.  Anchoring the request
     * at getDirtyState() creates a circular dependency (dirty work is required before RT can mark
     * work dirty), which caused moving successor generations to contract to one section.
     */
    private static void requireUnconditionalImmutableSourceRequestBoundary() throws Exception {
        Path source = Path.of(System.getProperty("user.dir"))
                .toAbsolutePath()
                .normalize()
                .resolve("src/main/java/top/ceroxe/mcvulkanrt/mixin/LevelExtractorMixin.java");
        String text = Files.readString(source, StandardCharsets.UTF_8);
        String repositionBoundary =
                "target = \"Lnet/minecraft/client/SectionUpdateTracker;repositionCamera"
                        + "(Lnet/minecraft/core/SectionPos;)V\"";
        String conditionalDirtyScan =
                "target = \"Lnet/minecraft/client/SectionUpdateTracker;getDirtyState"
                        + "(J)Lnet/minecraft/client/SectionUpdateTracker$SectionDirtyState;\"";
        require(text.contains(repositionBoundary),
                "immutable source request must run after the once-per-extraction tracker reposition boundary");
        require(!text.contains(conditionalDirtyScan),
                "immutable source request must not depend on vanilla already iterating dirty sections");
    }

    private static void requireBlockMutationOwnershipIsNotSplitBackIntoRuntime() throws Exception {
        Class<?> runtime = Class.forName(
                "top.ceroxe.mcvulkanrt.bridge.RenderObservationRuntime",
                false,
                MinecraftBridgeArchitectureSelfTest.class.getClassLoader()
        );
        requireDeclaredField(runtime, "BLOCK_MUTATIONS");
        requireNoDeclaredMethod("top.ceroxe.mcvulkanrt.bridge.RenderObservationRuntime", "enqueueBlockDirtyRefreshes");
        Class<?> owner = Class.forName(
                "top.ceroxe.mcvulkanrt.bridge.MinecraftBlockMutationOwner",
                false,
                MinecraftBridgeArchitectureSelfTest.class.getClassLoader()
        );
        owner.getDeclaredMethod("plan", net.minecraft.core.BlockPos.class, boolean.class);
        owner.getDeclaredMethod("affectedSections", net.minecraft.core.BlockPos.class);
    }

    private static void requireSourcePublicationTransactionOwnership() throws Exception {
        requirePresent("top.ceroxe.mcvulkanrt.bridge.MinecraftSourcePublicationTransaction");
        requirePresent("top.ceroxe.mcvulkanrt.bridge.MinecraftSourcePublicationOwner");
        requireNoDeclaredMethod("top.ceroxe.mcvulkanrt.bridge.RenderObservationRuntime", "mergeCompletedSnapshots");
        requireNoDeclaredMethod("top.ceroxe.mcvulkanrt.bridge.RenderObservationRuntime", "mergeSourceFlags");
        requireNoDeclaredMethod("top.ceroxe.mcvulkanrt.bridge.RenderObservationRuntime", "mergeMutationGenerations");
    }

    private static void requireVisibilityAndFrameEndTransactionOwnership() throws Exception {
        Class<?> runtime = Class.forName(
                "top.ceroxe.mcvulkanrt.bridge.RenderObservationRuntime",
                false,
                MinecraftBridgeArchitectureSelfTest.class.getClassLoader()
        );
        requirePresent("top.ceroxe.mcvulkanrt.bridge.MinecraftVisibilityPublicationOwner");
        requireDeclaredField(runtime, "VISIBILITY_PUBLICATIONS");
        requireNoDeclaredField(runtime, "VISIBLE_PROFILE");
        requireNoDeclaredField(runtime, "VISIBLE_RAY_GEOMETRY_BUILDER");
        requireNoDeclaredField(runtime, "VISIBLE_DRAWABLE_MEMBERSHIP");
        requirePresent("top.ceroxe.mcvulkanrt.bridge.MinecraftFrameEndOwner");
        requireDeclaredField(runtime, "FRAME_END");
    }

    private static void requireAbsentNestedClass(Class<?> type, String simpleName) {
        for (Class<?> nested : type.getDeclaredClasses()) {
            if (nested.getSimpleName().equals(simpleName)) {
                throw new AssertionError("lifecycle owner leaked back into collector: " + simpleName);
            }
        }
    }

    private static void requirePresent(String className) throws Exception {
        Class.forName(className, false, MinecraftBridgeArchitectureSelfTest.class.getClassLoader());
    }

    private static void requireDeclaredField(Class<?> type, String name) {
        try {
            type.getDeclaredField(name);
        } catch (NoSuchFieldException missing) {
            throw new AssertionError("bridge owner field is missing: " + name, missing);
        }
    }

    private static void requireNoDeclaredField(Class<?> type, String name) {
        try {
            type.getDeclaredField(name);
            throw new AssertionError("retired bridge state escaped its owner: " + name);
        } catch (NoSuchFieldException expected) {
            // Expected: only MinecraftSourceAdmissionOwner may own this state.
        }
    }

    private static void requireDeclaredFieldOfType(Class<?> owner, String fieldTypeName) {
        for (var field : owner.getDeclaredFields()) {
            if (field.getType().getName().equals(fieldTypeName)) {
                return;
            }
        }
        throw new AssertionError("required bridge ownership type is missing: owner="
                + owner.getName() + ", type=" + fieldTypeName);
    }

    private static void requireNoDeclaredFieldOfType(Class<?> owner, String fieldTypeName) {
        for (var field : owner.getDeclaredFields()) {
            if (field.getType().getName().equals(fieldTypeName)) {
                throw new AssertionError("bridge ownership escaped its sole owner: owner="
                        + owner.getName() + ", type=" + fieldTypeName);
            }
        }
    }

    private static void requireNoDeclaredMethod(String className, String methodName) throws Exception {
        Class<?> type = Class.forName(className, false, MinecraftBridgeArchitectureSelfTest.class.getClassLoader());
        for (var method : type.getDeclaredMethods()) {
            if (method.getName().equals(methodName)) {
                throw new AssertionError("retired compiler-semantic bypass is still loadable: " + methodName);
            }
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}

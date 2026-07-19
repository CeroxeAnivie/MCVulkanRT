package top.ceroxe.mcvulkanrt.renderer.rt.device;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.RendererViewState;
import top.ceroxe.mcvulkanrt.renderer.SectionRevisionSnapshot;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtSceneCausalityRecorder;
import top.ceroxe.mcvulkanrt.renderer.rt.RtFrameTraceContext;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtAccelerationStructure;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtDynamicBlasCache;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtDynamicTlasCache;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtWorldTlasCache;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtSceneMaterialTable;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable descriptor-visible RT scene generation.
 *
 * <p>The acceleration caches own native TLAS resources, the material table owns
 * GPU material buffers, and the pipeline owns descriptor generations. This
 * value owns none of those resources. It is the single publication authority
 * which proves that handles, coverage and revisions became visible together.
 * A candidate build or upload must never appear here before every owning
 * component has committed its side of the transaction.</p>
 */
final class RtScenePublication {
    private final long generation;
    private final long descriptorGeneration;
    private final RtAccelerationStructure worldTlas;
    private final long worldTlasRevision;
    private final RtAccelerationStructure dynamicTlas;
    private final long dynamicTlasRevision;
    private final PackedSectionMembership worldSectionKeys;
    private final SectionRevisionSnapshot worldSectionContentRevisions;
    private final RendererViewState worldViewState;
    private final RtSceneMaterialTable.Snapshot materialSnapshot;
    private final long sectionMaterialRevision;
    private final long dynamicMaterialRevision;
    private final DynamicRenderScene dynamicScene;
    private final int terrainMaterialCount;
    private final Reason reason;

    private RtScenePublication(
            long generation,
            long descriptorGeneration,
            RtAccelerationStructure worldTlas,
            long worldTlasRevision,
            RtAccelerationStructure dynamicTlas,
            long dynamicTlasRevision,
            PackedSectionMembership worldSectionKeys,
            SectionRevisionSnapshot worldSectionContentRevisions,
            RendererViewState worldViewState,
            RtSceneMaterialTable.Snapshot materialSnapshot,
            long sectionMaterialRevision,
            long dynamicMaterialRevision,
            DynamicRenderScene dynamicScene,
            int terrainMaterialCount,
            Reason reason
    ) {
        this(
                generation,
                descriptorGeneration,
                worldTlas,
                worldTlasRevision,
                dynamicTlas,
                dynamicTlasRevision,
                worldSectionKeys,
                worldSectionContentRevisions,
                worldViewState,
                materialSnapshot,
                sectionMaterialRevision,
                dynamicMaterialRevision,
                dynamicScene,
                terrainMaterialCount,
                reason,
                true
        );
    }

    private RtScenePublication(
            long generation,
            long descriptorGeneration,
            RtAccelerationStructure worldTlas,
            long worldTlasRevision,
            RtAccelerationStructure dynamicTlas,
            long dynamicTlasRevision,
            PackedSectionMembership worldSectionKeys,
            SectionRevisionSnapshot worldSectionContentRevisions,
            RendererViewState worldViewState,
            RtSceneMaterialTable.Snapshot materialSnapshot,
            long sectionMaterialRevision,
            long dynamicMaterialRevision,
            DynamicRenderScene dynamicScene,
            int terrainMaterialCount,
            Reason reason,
            boolean validateWorldCoverage
    ) {
        if (generation < 0L || descriptorGeneration <= 0L) {
            throw new IllegalArgumentException("scene publication generations are invalid");
        }
        this.generation = generation;
        this.descriptorGeneration = descriptorGeneration;
        this.worldTlas = worldTlas;
        this.worldTlasRevision = worldTlasRevision;
        this.dynamicTlas = Objects.requireNonNull(dynamicTlas, "dynamicTlas");
        this.dynamicTlasRevision = dynamicTlasRevision;
        this.worldSectionKeys = Objects.requireNonNull(worldSectionKeys, "worldSectionKeys");
        this.worldSectionContentRevisions = Objects.requireNonNull(
                worldSectionContentRevisions,
                "worldSectionContentRevisions"
        );
        this.worldViewState = Objects.requireNonNull(worldViewState, "worldViewState");
        this.materialSnapshot = Objects.requireNonNull(materialSnapshot, "materialSnapshot");
        this.sectionMaterialRevision = sectionMaterialRevision;
        this.dynamicMaterialRevision = dynamicMaterialRevision;
        this.dynamicScene = Objects.requireNonNull(dynamicScene, "dynamicScene");
        this.terrainMaterialCount = terrainMaterialCount;
        this.reason = Objects.requireNonNull(reason, "reason");
        validate(validateWorldCoverage);
        recordPublicationEvent();
    }

    static RtScenePublication bootstrap(RtAccelerationStructure bootstrapTlas, long descriptorGeneration) {
        return new RtScenePublication(
                0L,
                descriptorGeneration,
                null,
                -1L,
                Objects.requireNonNull(bootstrapTlas, "bootstrapTlas"),
                -1L,
                PackedSectionMembership.empty(),
                SectionRevisionSnapshot.empty(),
                RendererViewState.allResident(),
                RtSceneMaterialTable.Snapshot.empty(),
                -1L,
                -1L,
                DynamicRenderScene.empty(),
                0,
                Reason.BOOTSTRAP
        );
    }

    RtScenePublication publishWorld(
            RtWorldTlasCache.WorldTlasUpdate update,
            long nextDescriptorGeneration,
            Reason publicationReason
    ) {
        Objects.requireNonNull(update, "update");
        return new RtScenePublication(
                nextGeneration(),
                nextDescriptorGeneration,
                update.topLevelAccelerationStructure(),
                update.revision(),
                dynamicTlas,
                dynamicTlasRevision,
                update.sectionKeys(),
                update.sectionContentRevisions(),
                update.viewState(),
                update.materialSnapshot(),
                update.sectionMaterialRevision(),
                update.dynamicMaterialRevision(),
                dynamicScene,
                update.terrainMaterialCount(),
                publicationReason
        );
    }

    RtScenePublication publishDynamic(
            RtDynamicTlasCache.Update update,
            RtSceneMaterialTable.Snapshot nextMaterialSnapshot,
            long nextDynamicMaterialRevision,
            long nextDescriptorGeneration,
            Reason publicationReason
    ) {
        Objects.requireNonNull(update, "update");
        return new RtScenePublication(
                nextGeneration(),
                nextDescriptorGeneration,
                worldTlas,
                worldTlasRevision,
                update.topLevelAccelerationStructure(),
                update.revision(),
                worldSectionKeys,
                worldSectionContentRevisions,
                worldViewState,
                Objects.requireNonNull(nextMaterialSnapshot, "nextMaterialSnapshot"),
                sectionMaterialRevision,
                nextDynamicMaterialRevision,
                update.dynamicScene(),
                terrainMaterialCount,
                publicationReason,
                false
        );
    }

    RtScenePublication publishMaterial(
            RtSceneMaterialTable.Snapshot nextMaterialSnapshot,
            long nextSectionMaterialRevision,
            long nextDynamicMaterialRevision,
            long nextDescriptorGeneration,
            Reason publicationReason
    ) {
        return new RtScenePublication(
                nextGeneration(),
                nextDescriptorGeneration,
                worldTlas,
                worldTlasRevision,
                dynamicTlas,
                dynamicTlasRevision,
                worldSectionKeys,
                worldSectionContentRevisions,
                worldViewState,
                Objects.requireNonNull(nextMaterialSnapshot, "nextMaterialSnapshot"),
                nextSectionMaterialRevision,
                nextDynamicMaterialRevision,
                dynamicScene,
                terrainMaterialCount,
                publicationReason,
                false
        );
    }

    /**
     * Advances only the logical world-view generation after the BLAS owner has
     * proved that this publication's existing TLAS already covers it.
     *
     * <p>No descriptor or native resource changes here. The publication keeps
     * the exact TLAS, material, membership and revision identities while making
     * the completed transaction visible to frame dispatch and presentation.</p>
     */
    RtScenePublication promoteWorldView(RendererViewState nextWorldViewState) {
        RendererViewState promotedViewState = Objects.requireNonNull(
                nextWorldViewState,
                "nextWorldViewState"
        );
        if (!worldViewPromotionAllowed(worldViewState, promotedViewState)) {
            throw new IllegalArgumentException("world view promotion must advance an authoritative generation");
        }
        return new RtScenePublication(
                nextGeneration(),
                descriptorGeneration,
                worldTlas,
                worldTlasRevision,
                dynamicTlas,
                dynamicTlasRevision,
                worldSectionKeys,
                worldSectionContentRevisions,
                promotedViewState,
                materialSnapshot,
                sectionMaterialRevision,
                dynamicMaterialRevision,
                dynamicScene,
                terrainMaterialCount,
                Reason.WORLD_VIEW_METADATA_ONLY,
                false
        );
    }

    static boolean worldViewPromotionAllowed(
            RendererViewState currentViewState,
            RendererViewState candidateViewState
    ) {
        Objects.requireNonNull(currentViewState, "currentViewState");
        Objects.requireNonNull(candidateViewState, "candidateViewState");
        return candidateViewState.authoritative()
                && candidateViewState.revision() > currentViewState.revision();
    }

    RtAccelerationStructure worldTlas() {
        return worldTlas;
    }

    long worldTlasRevision() {
        return worldTlasRevision;
    }

    RtAccelerationStructure dynamicTlas() {
        return dynamicTlas;
    }

    PackedSectionMembership worldSectionKeys() {
        return worldSectionKeys;
    }

    SectionRevisionSnapshot worldSectionContentRevisions() {
        return worldSectionContentRevisions;
    }

    RendererViewState worldViewState() {
        return worldViewState;
    }

    long worldViewRevision() {
        return worldViewState.revision();
    }

    RtSceneMaterialTable.Snapshot materialSnapshot() {
        return materialSnapshot;
    }

    long sectionMaterialRevision() {
        return sectionMaterialRevision;
    }

    long dynamicMaterialRevision() {
        return dynamicMaterialRevision;
    }

    DynamicRenderScene dynamicScene() {
        return dynamicScene;
    }

    int terrainMaterialCount() {
        return terrainMaterialCount;
    }

    long descriptorGeneration() {
        return descriptorGeneration;
    }

    long generation() {
        return generation;
    }

    RtCore.ScenePublicationState snapshot() {
        return new RtCore.ScenePublicationState(
                generation,
                descriptorGeneration,
                worldTlasRevision,
                dynamicTlasRevision,
                materialSnapshot.revision(),
                sectionMaterialRevision,
                dynamicMaterialRevision,
                worldViewRevision(),
                worldSectionKeys.size(),
                dynamicScene.revision(),
                reason.token
        );
    }

    private long nextGeneration() {
        return Math.addExact(generation, 1L);
    }

    private void validate(boolean validateWorldCoverage) {
        /*
         * World coverage is an invariant of publishWorld(). Dynamic TLAS and
         * material-only publications deliberately carry forward the already
         * validated immutable world sets; re-running keySet.equals() there was
         * sampled in JFR as ACTIVE main-thread SetN/MapN probing with no new
         * correctness signal.
         */
        if (validateWorldCoverage && worldSectionContentRevisions.membership() != worldSectionKeys) {
            throw new IllegalArgumentException(
                    "published section revisions must retain the exact section membership publication"
            );
        }
        if (worldTlas == null) {
            if (worldTlasRevision != -1L || !worldSectionKeys.isEmpty()
                    || !worldViewState.equals(RendererViewState.allResident())
                    || sectionMaterialRevision != -1L || materialSnapshot.sectionCount() != 0
                    || terrainMaterialCount != 0) {
                throw new IllegalArgumentException("bootstrap publication must not claim a world scene");
            }
        } else if (worldTlasRevision < 0L || sectionMaterialRevision < 0L || materialSnapshot.sectionCount() <= 0) {
            throw new IllegalArgumentException("published world scene requires TLAS and material generations");
        }
        if (terrainMaterialCount < 0
                || terrainMaterialCount > RtDynamicBlasCache.DYNAMIC_MATERIAL_INDEX_BIT
                || terrainMaterialCount > materialSnapshot.sectionCount()) {
            throw new IllegalArgumentException("published terrain material count exceeds material slots");
        }
        if (dynamicTlasRevision < -1L || dynamicMaterialRevision < -1L) {
            throw new IllegalArgumentException("published dynamic generations must be -1 or greater");
        }
    }

    private void recordPublicationEvent() {
        if (generation == 0L) {
            return;
        }
        RtSceneCausalityRecorder.recordPublication(
                RtFrameTraceContext.activeTraceId(),
                generation,
                descriptorGeneration,
                worldTlasRevision,
                dynamicTlasRevision,
                dynamicScene.revision(),
                reason.code,
                worldSectionContentRevisions
        );
        ScenePublicationEvent event = new ScenePublicationEvent();
        if (!event.isEnabled()) {
            return;
        }
        event.frameTransactionTraceId = RtFrameTraceContext.activeTraceId();
        event.publicationGeneration = generation;
        event.descriptorGeneration = descriptorGeneration;
        event.worldTlasRevision = worldTlasRevision;
        event.dynamicTlasRevision = dynamicTlasRevision;
        event.materialRevision = materialSnapshot.revision();
        event.sectionMaterialRevision = sectionMaterialRevision;
        event.dynamicMaterialRevision = dynamicMaterialRevision;
        event.viewRevision = worldViewRevision();
        event.sectionCount = worldSectionKeys.size();
        event.dynamicSceneRevision = dynamicScene.revision();
        event.reason = reason.code;
        event.commit();
    }

    enum Reason {
        BOOTSTRAP(0, "bootstrap"),
        DYNAMIC_TLAS(1, "dynamicTlasBound"),
        DYNAMIC_TLAS_WITH_MATERIAL(2, "dynamicTlasAtomicBound"),
        WORLD_TLAS(3, "worldTlasBound"),
        WORLD_TRANSFORM_REFIT(4, "dynamicTransformRefit"),
        MATERIAL_ONLY(5, "materialOnlyBound"),
        MATERIAL_METADATA_ONLY(6, "materialGenerationAdvancedWithoutUpload"),
        MATERIAL_UPLOAD_DEDUPLICATED(7, "materialUploadDeduplicated"),
        WORLD_VIEW_METADATA_ONLY(8, "worldViewGenerationAdvancedWithoutTlasRebuild");

        private final int code;
        private final String token;

        Reason(int code, String token) {
            this.code = code;
            this.token = token;
        }
    }

    @Name("top.ceroxe.mcvulkanrt.ScenePublication")
    @Label("RT Scene Publication")
    @Category({"MCVulkanRT", "Causality"})
    @StackTrace(false)
    static final class ScenePublicationEvent extends Event {
        long frameTransactionTraceId;
        long publicationGeneration;
        long descriptorGeneration;
        long worldTlasRevision;
        long dynamicTlasRevision;
        long materialRevision;
        long sectionMaterialRevision;
        long dynamicMaterialRevision;
        long viewRevision;
        int sectionCount;
        long dynamicSceneRevision;
        int reason;
    }
}

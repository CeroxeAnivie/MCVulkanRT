package top.ceroxe.mcvulkanrt.renderer.diagnostics;

import top.ceroxe.mcvulkanrt.diagnostics.RtMaterialDiagnostics;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameCausality;
import top.ceroxe.mcvulkanrt.renderer.RendererCausalityEvidence;
import top.ceroxe.mcvulkanrt.renderer.RendererRtDiagnostics;
import top.ceroxe.mcvulkanrt.renderer.RtBuildTelemetrySink;
import top.ceroxe.mcvulkanrt.renderer.RtCausalitySink;
import top.ceroxe.mcvulkanrt.renderer.RtEdgeSink;
import top.ceroxe.mcvulkanrt.renderer.RtMaterialTelemetrySink;
import top.ceroxe.mcvulkanrt.renderer.RtStallTelemetrySink;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Map;

/** Composition-root adapters for the existing bounded log and JFR implementations. */
public final class ProductionRtDiagnostics {
    private static final TimelineAdapter TIMELINE = new TimelineAdapter();
    private static final RendererRtDiagnostics INSTANCE = new RendererRtDiagnostics(
            TIMELINE,
            CausalityAdapter.INSTANCE,
            TIMELINE,
            MaterialAdapter.INSTANCE,
            TIMELINE
    );

    private ProductionRtDiagnostics() {
    }

    public static RendererRtDiagnostics create() {
        return INSTANCE;
    }

    private static final class TimelineAdapter
            implements RtEdgeSink, RtBuildTelemetrySink, RtStallTelemetrySink {
        @Override
        public boolean enabled() {
            return RtTakeoverTimeline.edgeLoggingEnabled();
        }

        @Override
        public boolean verboseIoEnabled() {
            return RtTakeoverTimeline.verboseIoEnabled();
        }

        @Override
        public long elapsedMillis() {
            return RtTakeoverTimeline.elapsedMillis();
        }

        @Override
        public void edge(String edge, String details) {
            RtTakeoverTimeline.logEdge(edge, details);
        }

        @Override
        public void edgeOnce(String key, String edge, String details) {
            RtTakeoverTimeline.logEdgeOnce(key, edge, details);
        }

        @Override
        public void aggregate(String subsystem, String details) {
            RtTakeoverTimeline.logSmokeAggregate(subsystem, details);
        }

        @Override
        public void commandHostStall(
                String thread,
                long commandPool,
                String stage,
                long waitNanos,
                long workNanos
        ) {
            RtTakeoverTimeline.logCommandHostStall(thread, commandPool, stage, waitNanos, workNanos);
        }

        @Override
        public void gpuMemoryHostStall(String stage, long bytes, long elapsedNanos) {
            String message = "rt gpu memory host stall: T={}ms, thread={}, stage={}, bytes={}, elapsedMs={}";
            Object[] arguments = {
                    RtTakeoverTimeline.elapsedMillis(),
                    Thread.currentThread().getName(),
                    stage,
                    bytes,
                    elapsedNanos / 1_000_000L
            };
            if (elapsedNanos >= 16_000_000L) {
                MCVulkanRT.LOGGER.warn(message, arguments);
            } else {
                MCVulkanRT.LOGGER.debug(message, arguments);
            }
        }
    }

    private enum CausalityAdapter implements RtCausalitySink {
        INSTANCE;

        @Override
        public boolean generationEventsEnabled() {
            return RtSceneCausalityRecorder.enabled();
        }

        @Override
        public void publication(
                RendererFrameCausality causality,
                long publicationGeneration,
                long descriptorGeneration,
                long worldTlasRevision,
                long dynamicTlasRevision,
                long dynamicSceneRevision,
                int publicationReason,
                Map<SectionKey, Long> sectionContentRevisions
        ) {
            RtSceneCausalityRecorder.recordPublication(
                    causality.traceId(),
                    publicationGeneration,
                    descriptorGeneration,
                    worldTlasRevision,
                    dynamicTlasRevision,
                    dynamicSceneRevision,
                    publicationReason,
                    sectionContentRevisions
            );
        }

        @Override
        public void section(
                Stage stage,
                SectionKey key,
                long contentRevision,
                long generation,
                long value,
                int flags
        ) {
            RtSceneCausalityRecorder.recordSection(
                    stageCode(stage), key, contentRevision, generation, value, flags
            );
        }

        @Override
        public void sectionGeneration(
                RendererFrameCausality causality,
                SectionKey key,
                long contentRevision,
                long geometryRevision,
                long materialRevision,
                long buildSequence,
                long blasGeneration,
                long tlasRevision,
                long publicationGeneration,
                int discardReason
        ) {
            RtSceneCausalityRecorder.recordSectionGeneration(
                    causality, key, contentRevision, geometryRevision, materialRevision,
                    buildSequence, blasGeneration, tlasRevision, publicationGeneration, discardReason
            );
        }

        @Override
        public void entityGeneration(
                RendererFrameCausality causality,
                long entityId,
                long assetRevision,
                long dynamicSceneRevision,
                long dynamicBlasRevision,
                long dynamicTlasRevision,
                long publicationGeneration,
                int discardReason
        ) {
            RtSceneCausalityRecorder.recordEntityGeneration(
                    causality, entityId, assetRevision, dynamicSceneRevision,
                    dynamicBlasRevision, dynamicTlasRevision, publicationGeneration, discardReason
            );
        }

        @Override
        public void world(long worldRevision, long sectionCount, long viewRevision, int flags) {
            RtSceneCausalityRecorder.recordWorld(worldRevision, sectionCount, viewRevision, flags);
        }

        @Override
        public void frame(Stage stage, long frameSequence, long relatedRevision, long value, int flags) {
            RtSceneCausalityRecorder.recordFrame(
                    stageCode(stage), frameSequence, relatedRevision, value, flags
            );
        }

        @Override
        public void frameReason(Stage stage, long frameSequence, long relatedRevision, long value, Reason reason) {
            RtSceneCausalityRecorder.recordFrame(
                    stageCode(stage), frameSequence, relatedRevision, value, reasonCode(reason)
            );
        }

        @Override
        public void frameCausality(
                Stage stage,
                RendererFrameCausality causality,
                RendererCausalityEvidence evidence
        ) {
            RtSceneCausalityRecorder.recordFrameCausality(
                    stageCode(stage),
                    causality,
                    evidence
            );
        }

        @Override
        public void dispatch(
                RendererFrameCausality causality,
                long frameSequence,
                long publicationGeneration,
                long descriptorGeneration,
                long dispatchSequence,
                Reason reason
        ) {
            RtSceneCausalityRecorder.recordDispatch(
                    causality,
                    frameSequence,
                    publicationGeneration,
                    descriptorGeneration,
                    dispatchSequence,
                    reasonCode(reason)
            );
        }

        @Override
        public void firstFrontSection(String stage, SectionKey key, long contentRevision, String details) {
            RtFirstFrontCausalityRecorder.recordSection(stage, key, contentRevision, details);
        }

        @Override
        public void firstFrontWorld(String stage, long worldRevision, String details) {
            RtFirstFrontCausalityRecorder.recordWorld(stage, worldRevision, details);
        }

        @Override
        public void firstFrontFrame(String stage, long frameSequence, String details) {
            RtFirstFrontCausalityRecorder.recordFrame(stage, frameSequence, details);
        }

        private static int stageCode(Stage stage) {
            return switch (stage) {
                case BLAS_GENERATION -> RtSceneCausalityRecorder.BLAS_GENERATION;
                case BLAS_ACTIVE -> RtSceneCausalityRecorder.BLAS_ACTIVE;
                case BLAS_REMOVED -> RtSceneCausalityRecorder.BLAS_REMOVED;
                case SECTION_TLAS_BOUND -> RtSceneCausalityRecorder.SECTION_TLAS_BOUND;
                case WORLD_TLAS_BOUND -> RtSceneCausalityRecorder.WORLD_TLAS_BOUND;
                case GPU_DISPATCH -> RtSceneCausalityRecorder.GPU_DISPATCH;
                case GPU_COMPLETED -> RtSceneCausalityRecorder.GPU_COMPLETED;
                case FRAME_REJECTED -> RtSceneCausalityRecorder.FRAME_REJECTED;
            };
        }

        private static int reasonCode(Reason reason) {
            return switch (reason) {
                case NONE -> RtSceneCausalityRecorder.REASON_NONE;
                case SUBMITTED -> RtSceneCausalityRecorder.REASON_SUBMITTED;
                case PRESENTATION_ELIGIBILITY -> RtSceneCausalityRecorder.REASON_PRESENTATION_ELIGIBILITY;
                case INVALID_FRAME_STATE -> RtSceneCausalityRecorder.REASON_INVALID_FRAME_STATE;
                case DISPATCH_INTERVAL -> RtSceneCausalityRecorder.REASON_DISPATCH_INTERVAL;
                case MAX_PENDING_SUBMISSIONS -> RtSceneCausalityRecorder.REASON_MAX_PENDING_SUBMISSIONS;
                case FRAME_SLOT_RING_BUSY -> RtSceneCausalityRecorder.REASON_FRAME_SLOT_RING_BUSY;
                case NO_WRITABLE_FRAME_SLOT -> RtSceneCausalityRecorder.REASON_NO_WRITABLE_FRAME_SLOT;
                case VISUAL_GATE -> RtSceneCausalityRecorder.REASON_VISUAL_GATE;
            };
        }
    }

    private enum MaterialAdapter implements RtMaterialTelemetrySink {
        INSTANCE;

        @Override
        public boolean dynamicMaterialDiagnosticsEnabled() {
            return RtMaterialDiagnostics.dynamicMaterialDiagnosticsEnabled();
        }

        @Override
        public void materialSnapshotChanged(String stage, long materialRevision, int sectionCount, int faceCount,
                int fallbackColorFaces, int fluidFaces, int emissiveFaces, int textureRecords, int texturePixels,
                long textureRevision, int instanceLayoutHash, int sectionRecordHash, int faceRecordHash) {
            RtMaterialDiagnostics.materialSnapshotChanged(stage, materialRevision, sectionCount, faceCount,
                    fallbackColorFaces, fluidFaces, emissiveFaces, textureRecords, texturePixels, textureRevision,
                    instanceLayoutHash, sectionRecordHash, faceRecordHash);
        }

        @Override
        public void dynamicMeshBuilt(String meshKind, long assetId, long revision, int primitiveCount,
                int vertexCount, int triangleCount, int materialFaces, long estimatedBytes) {
            RtMaterialDiagnostics.dynamicMeshBuilt(meshKind, assetId, revision, primitiveCount, vertexCount,
                    triangleCount, materialFaces, estimatedBytes);
        }

        @Override
        public void dynamicMeshMaterialPacked(String meshKind, long assetId, long revision, long primitiveId,
                int primitiveCount, int faceCount, int texturedFaces, int tintedFaces, int alphaCutoutFaces,
                int translucentFaces, int emissiveFaces, int foilFaces, int minimumTextureId, int maximumTextureId,
                int textureSignature, int materialSignature) {
            RtMaterialDiagnostics.dynamicMeshMaterialPacked(meshKind, assetId, revision, primitiveId,
                    primitiveCount, faceCount, texturedFaces, tintedFaces, alphaCutoutFaces, translucentFaces,
                    emissiveFaces, foilFaces, minimumTextureId, maximumTextureId, textureSignature,
                    materialSignature);
        }

        @Override
        public void materialOnlyDecision(String decision, long boundMaterialRevision,
                long candidateMaterialRevision, long boundTextureRevision, long candidateTextureRevision) {
            RtMaterialDiagnostics.materialOnlyDecision(decision, boundMaterialRevision, candidateMaterialRevision,
                    boundTextureRevision, candidateTextureRevision);
        }

        @Override
        public void materialBindDeferred(String bindKind, String reason, long materialRevision,
                long textureRevision) {
            RtMaterialDiagnostics.materialBindDeferred(bindKind, reason, materialRevision, textureRevision);
        }

        @Override
        public void materialUploadAwaiting(String bindKind, long materialRevision, long textureRevision) {
            RtMaterialDiagnostics.materialUploadAwaiting(bindKind, materialRevision, textureRevision);
        }

        @Override
        public void materialFailure(String stage, long materialRevision, long textureRevision, String failureType) {
            RtMaterialDiagnostics.materialFailure(stage, materialRevision, textureRevision, failureType);
        }

        @Override
        public void materialUploadDeduplicated(long materialRevision, long textureRevision, int sectionCount,
                int faceCount) {
            RtMaterialDiagnostics.materialUploadDeduplicated(materialRevision, textureRevision, sectionCount,
                    faceCount);
        }

        @Override
        public void materialUploadSubmitted(long materialRevision, long textureRevision, int sectionCount,
                int faceCount, int textureRecords, int texturePixels, boolean materialBuffersChanged,
                boolean fullUpload, boolean copiedPreviousBuffers, int allocatedBufferCount,
                long dirtySectionRecords, long dirtyFaceRecords, long dirtyTextureRecords, long dirtyTexturePixels,
                long stagedBytes, long requiredSectionBytes, long requiredFaceBytes, long requiredTextureRecordBytes,
                long requiredTexturePixelBytes, double cpuPrepareMillis, double recordAndSubmitMillis) {
            RtMaterialDiagnostics.materialUploadSubmitted(materialRevision, textureRevision, sectionCount,
                    faceCount, textureRecords, texturePixels, materialBuffersChanged, fullUpload,
                    copiedPreviousBuffers, allocatedBufferCount, dirtySectionRecords, dirtyFaceRecords,
                    dirtyTextureRecords, dirtyTexturePixels, stagedBytes, requiredSectionBytes, requiredFaceBytes,
                    requiredTextureRecordBytes, requiredTexturePixelBytes, cpuPrepareMillis, recordAndSubmitMillis);
        }

        @Override
        public void materialUploadCompleted(long materialRevision, long textureRevision, long elapsedMillis,
                boolean materialBuffersChanged, boolean fullUpload, long stagedBytes, double cpuPrepareMillis,
                double recordAndSubmitMillis, double queueLockWaitMillis, double vkQueueSubmitMillis,
                double fenceResidencyUpperBoundMillis, double lastNotReadyToObservationMillis,
                long notReadyPolls) {
            RtMaterialDiagnostics.materialUploadCompleted(materialRevision, textureRevision, elapsedMillis,
                    materialBuffersChanged, fullUpload, stagedBytes, cpuPrepareMillis, recordAndSubmitMillis,
                    queueLockWaitMillis, vkQueueSubmitMillis, fenceResidencyUpperBoundMillis,
                    lastNotReadyToObservationMillis, notReadyPolls);
        }

        @Override
        public void materialUploadActivated(long materialRevision, long textureRevision,
                boolean materialBuffersChanged, boolean fullUpload, long stagedBytes) {
            RtMaterialDiagnostics.materialUploadActivated(materialRevision, textureRevision,
                    materialBuffersChanged, fullUpload, stagedBytes);
        }

        @Override
        public void materialUploadCommitted(long materialRevision, long textureRevision,
                long retiredDescriptorGeneration, boolean materialBuffersChanged, boolean fullUpload,
                long stagedBytes) {
            RtMaterialDiagnostics.materialUploadCommitted(materialRevision, textureRevision,
                    retiredDescriptorGeneration, materialBuffersChanged, fullUpload, stagedBytes);
        }

        @Override
        public void materialUploadRolledBack(long materialRevision, long textureRevision,
                boolean materialBuffersChanged, String reason) {
            RtMaterialDiagnostics.materialUploadRolledBack(materialRevision, textureRevision,
                    materialBuffersChanged, reason);
        }

        @Override
        public void materialBuffersRetired(long descriptorGeneration, int pendingRetirements) {
            RtMaterialDiagnostics.materialBuffersRetired(descriptorGeneration, pendingRetirements);
        }

        @Override
        public void materialBuffersReleased(long completedDescriptorGeneration, int releasedBatches,
                int reusableBatches, int pendingRetirements) {
            RtMaterialDiagnostics.materialBuffersReleased(completedDescriptorGeneration, releasedBatches,
                    reusableBatches, pendingRetirements);
        }

        @Override
        public void materialBufferOverflowClosed(long sectionBytes, long faceBytes, long textureRecordBytes,
                long texturePixelBytes) {
            RtMaterialDiagnostics.materialBufferOverflowClosed(sectionBytes, faceBytes, textureRecordBytes,
                    texturePixelBytes);
        }

        @Override
        public void materialBufferDecision(boolean allowInPlaceUpdate, boolean currentBuffersPresent,
                long requiredSectionBytes, long requiredFaceBytes, long requiredTextureRecordBytes,
                long requiredTexturePixelBytes, long currentSectionBytes, long currentFaceBytes,
                long currentTextureRecordBytes, long currentTexturePixelBytes, int reusablePoolSize,
                boolean reusedBatch, boolean allocatedBatch) {
            RtMaterialDiagnostics.materialBufferDecision(allowInPlaceUpdate, currentBuffersPresent,
                    requiredSectionBytes, requiredFaceBytes, requiredTextureRecordBytes, requiredTexturePixelBytes,
                    currentSectionBytes, currentFaceBytes, currentTextureRecordBytes, currentTexturePixelBytes,
                    reusablePoolSize, reusedBatch, allocatedBatch);
        }

        @Override
        public void descriptorGenerationBound(String bindKind, long previousGeneration, long nextGeneration,
                long topLevelAccelerationStructure, boolean materialBuffersChanged, long sectionBufferBytes,
                long faceBufferBytes, long textureRecordBufferBytes, long texturePixelBufferBytes) {
            RtMaterialDiagnostics.descriptorGenerationBound(bindKind, previousGeneration, nextGeneration,
                    topLevelAccelerationStructure, materialBuffersChanged, sectionBufferBytes, faceBufferBytes,
                    textureRecordBufferBytes, texturePixelBufferBytes);
        }

        @Override
        public void descriptorSetWritten(long descriptorGeneration, int descriptorIndex, long descriptorSet,
                long topLevelAccelerationStructure, long dynamicTopLevelAccelerationStructure,
                long sectionBuffer, long sectionBufferBytes, long faceBuffer, long faceBufferBytes,
                long textureRecordBuffer, long textureRecordBufferBytes, long texturePixelBuffer,
                long texturePixelBufferBytes) {
            RtMaterialDiagnostics.descriptorSetWritten(descriptorGeneration, descriptorIndex, descriptorSet,
                    topLevelAccelerationStructure, dynamicTopLevelAccelerationStructure, sectionBuffer,
                    sectionBufferBytes, faceBuffer, faceBufferBytes, textureRecordBuffer,
                    textureRecordBufferBytes, texturePixelBuffer, texturePixelBufferBytes);
        }

        @Override
        public void textureRegistered(int textureId, long catalogRevision, int catalogTextureCount,
                String catalogName, int width, int height, int pixelCount, boolean transparent,
                int animationFrameCount) {
            RtMaterialDiagnostics.textureRegistered(textureId, catalogRevision, catalogTextureCount,
                    catalogName, width, height, pixelCount, transparent, animationFrameCount);
        }

        @Override
        public void textureCatalogSnapshot(long catalogRevision, int textureCount, int texturePixels,
                int estimatedBytes) {
            RtMaterialDiagnostics.textureCatalogSnapshot(catalogRevision, textureCount, texturePixels,
                    estimatedBytes);
        }

        @Override
        public void textureAnimationAdvanced(long animationTicks, long catalogRevision, int animatedTextures,
                int changedTextures, int changedPixels) {
            RtMaterialDiagnostics.textureAnimationAdvanced(animationTicks, catalogRevision, animatedTextures,
                    changedTextures, changedPixels);
        }

        @Override
        public void materialSlotUpdated(int slot, boolean newSlot, boolean changed, String rangeDecision,
                int requiredFaces, int previousFirstFace, int previousCapacity, int currentFirstFace,
                int currentCapacity, int activeSlots, int slotCount, int freeSlots, int faceCapacity,
                int freeRanges) {
            RtMaterialDiagnostics.materialSlotUpdated(slot, newSlot, changed, rangeDecision, requiredFaces,
                    previousFirstFace, previousCapacity, currentFirstFace, currentCapacity, activeSlots, slotCount,
                    freeSlots, faceCapacity, freeRanges);
        }

        @Override
        public void materialSlotAllocated(int slot, boolean reusedSlot, boolean restoredRetiredCapacity,
                int requiredFaces, int firstFace, int capacity, int activeSlots, int slotCount, int freeSlots,
                int faceCapacity, int freeRanges) {
            RtMaterialDiagnostics.materialSlotAllocated(slot, reusedSlot, restoredRetiredCapacity, requiredFaces,
                    firstFace, capacity, activeSlots, slotCount, freeSlots, faceCapacity, freeRanges);
        }

        @Override
        public void materialSlotReleased(Integer slot, int firstFace, int capacity, int activeSlots,
                int slotCount, int freeSlots, int faceCapacity, int freeRanges) {
            RtMaterialDiagnostics.materialSlotReleased(slot, firstFace, capacity, activeSlots, slotCount,
                    freeSlots, faceCapacity, freeRanges);
        }

        @Override
        public void materialSlotsCleared(int activeSlots, int slotCount, int faceCapacity, int freeRanges) {
            RtMaterialDiagnostics.materialSlotsCleared(activeSlots, slotCount, faceCapacity, freeRanges);
        }

        @Override
        public void materialDirtySlotsConsumed(int dirtySlots, int activeSlots, int slotCount) {
            RtMaterialDiagnostics.materialDirtySlotsConsumed(dirtySlots, activeSlots, slotCount);
        }

        @Override
        public void materialTrailingSlotsTrimmed(int trimmedSlots, int retainedPreferredCapacity,
                int activeSlots, int slotCount, int faceCapacity, int freeRanges) {
            RtMaterialDiagnostics.materialTrailingSlotsTrimmed(trimmedSlots, retainedPreferredCapacity,
                    activeSlots, slotCount, faceCapacity, freeRanges);
        }
    }
}

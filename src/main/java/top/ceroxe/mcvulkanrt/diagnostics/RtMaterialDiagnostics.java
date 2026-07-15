package top.ceroxe.mcvulkanrt.diagnostics;

import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverTimeline;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Low-I/O navigation telemetry for the renderer-owned material path.
 *
 * <p>Material state can change at Minecraft frame cadence, while the useful
 * debugging questions are lifecycle questions: which vanilla resource was
 * decoded, which snapshot changed, whether upload was incremental, and which
 * descriptor generation eventually observed it. This collector records every
 * event in counters but emits detailed records only for an initial burst and
 * then at fixed intervals. The result keeps production frame pacing intact
 * while retaining enough evidence to reconstruct the whole material journey.</p>
 */
public final class RtMaterialDiagnostics {
    /*
     * Section extraction fans a single newly observed block state into several
     * material callbacks.  The old initial-128 policy therefore guaranteed
     * hundreds of formatted log records during every 32-chunk warmup.  Keep a
     * small representative sample for the smoke evidence window; the counters
     * below retain every event and the one-second summary exposes the totals.
     */
    private static final long INITIAL_DETAIL_EVENTS = 8L;
    private static final long PERIODIC_DETAIL_EVENTS = 4_096L;
    private static final long PERIODIC_HOT_DETAIL_EVENTS = 4_096L;
    private static final long SUMMARY_INTERVAL_NANOS = 1_000_000_000L;
    private static final int MODEL_MATERIAL_FINGERPRINT_SLOTS = 512;
    private static final int DYNAMIC_MATERIAL_FINGERPRINT_SLOTS = 1_024;

    private static final AtomicLong nextSummaryNanos = new AtomicLong();
    private static final AtomicLong textureLoadRequests = new AtomicLong();
    private static final AtomicLong textureLoadDecoded = new AtomicLong();
    private static final AtomicLong textureLoadFallbacks = new AtomicLong();
    private static final AtomicLong textureRegistrations = new AtomicLong();
    private static final AtomicLong textureCatalogSnapshots = new AtomicLong();
    private static final AtomicLong textureAnimationBatches = new AtomicLong();
    private static final AtomicLong textureAnimationChanges = new AtomicLong();
    private static final AtomicLong textureAnimationPixels = new AtomicLong();
    private static final AtomicLong textureCacheAccesses = new AtomicLong();
    private static final AtomicLong textureCacheHits = new AtomicLong();
    private static final AtomicLong textureCacheStores = new AtomicLong();
    private static final AtomicLong textureCacheClears = new AtomicLong();
    private static final AtomicLong blockFaceResolutions = new AtomicLong();
    private static final AtomicLong fluidResolutions = new AtomicLong();
    private static final AtomicLong modelQuadResolutions = new AtomicLong();
    private static final AtomicLong vanillaModelMaterialPasses = new AtomicLong();
    private static final AtomicLong vanillaModelMaterialUniquePasses = new AtomicLong();
    private static final AtomicLong vanillaModelMaterialSkips = new AtomicLong();
    private static final AtomicLong vanillaModelMaterialFingerprintCollisions = new AtomicLong();
    private static final AtomicLong materialSnapshotChanges = new AtomicLong();
    private static final AtomicLong materialUploadDeduplications = new AtomicLong();
    private static final AtomicLong materialUploadSubmissions = new AtomicLong();
    private static final AtomicLong materialUploadCompletions = new AtomicLong();
    private static final AtomicLong materialUploadActivations = new AtomicLong();
    private static final AtomicLong materialUploadCommits = new AtomicLong();
    private static final AtomicLong materialUploadRollbacks = new AtomicLong();
    private static final AtomicLong materialFailures = new AtomicLong();
    private static final AtomicLong materialUploadStagedBytes = new AtomicLong();
    private static final AtomicLong materialUploadFull = new AtomicLong();
    private static final AtomicLong materialUploadInPlace = new AtomicLong();
    private static final AtomicLong materialBufferDecisions = new AtomicLong();
    private static final AtomicLong materialBufferInPlaceDisallowed = new AtomicLong();
    private static final AtomicLong materialBufferCurrentAbsent = new AtomicLong();
    private static final AtomicLong materialBufferCurrentCapacitySufficient = new AtomicLong();
    private static final AtomicLong materialBufferSectionCapacityMisses = new AtomicLong();
    private static final AtomicLong materialBufferFaceCapacityMisses = new AtomicLong();
    private static final AtomicLong materialBufferTextureRecordCapacityMisses = new AtomicLong();
    private static final AtomicLong materialBufferTexturePixelCapacityMisses = new AtomicLong();
    private static final AtomicLong materialBufferReusableHits = new AtomicLong();
    private static final AtomicLong materialBufferReusablePoolEmptyMisses = new AtomicLong();
    private static final AtomicLong materialBufferReusablePoolIncompatibleMisses = new AtomicLong();
    private static final AtomicLong materialBufferAllocations = new AtomicLong();
    private static final AtomicLong materialBufferOverflowCloses = new AtomicLong();
    private static final AtomicLong materialBufferOverflowClosedBytes = new AtomicLong();
    private static final AtomicLong materialBufferOverflowMaxBatchBytes = new AtomicLong();
    private static final AtomicLong materialBufferLatestRequiredSectionBytes = new AtomicLong();
    private static final AtomicLong materialBufferLatestRequiredFaceBytes = new AtomicLong();
    private static final AtomicLong materialBufferLatestRequiredTextureRecordBytes = new AtomicLong();
    private static final AtomicLong materialBufferLatestRequiredTexturePixelBytes = new AtomicLong();
    private static final AtomicLong materialBufferLatestCurrentSectionBytes = new AtomicLong();
    private static final AtomicLong materialBufferLatestCurrentFaceBytes = new AtomicLong();
    private static final AtomicLong materialBufferLatestCurrentTextureRecordBytes = new AtomicLong();
    private static final AtomicLong materialBufferLatestCurrentTexturePixelBytes = new AtomicLong();
    private static final AtomicLong materialBufferRetirements = new AtomicLong();
    private static final AtomicLong materialBufferReleases = new AtomicLong();
    private static final AtomicLong materialOnlyDecisions = new AtomicLong();
    private static final AtomicLong materialBindDeferrals = new AtomicLong();
    private static final AtomicLong materialUploadAwaiting = new AtomicLong();
    private static final AtomicLong descriptorGenerationBinds = new AtomicLong();
    private static final AtomicLong descriptorSetWrites = new AtomicLong();
    private static final AtomicLong materialSlotAllocations = new AtomicLong();
    private static final AtomicLong materialSlotUpdates = new AtomicLong();
    private static final AtomicLong materialSlotReleases = new AtomicLong();
    private static final AtomicLong materialSlotClears = new AtomicLong();
    private static final AtomicLong materialDirtySlotBatches = new AtomicLong();
    private static final AtomicLong materialTrailingSlotTrims = new AtomicLong();
    private static final AtomicLong dynamicMeshBuilds = new AtomicLong();
    private static final AtomicLong dynamicMeshMaterialPacks = new AtomicLong();
    private static final AtomicLong dynamicMeshMaterialUniquePacks = new AtomicLong();
    private static final AtomicLong dynamicMeshMaterialFingerprintCollisions = new AtomicLong();
    private static final AtomicLongArray modelMaterialFingerprints =
            new AtomicLongArray(MODEL_MATERIAL_FINGERPRINT_SLOTS);
    private static final AtomicLongArray dynamicMaterialFingerprints =
            new AtomicLongArray(DYNAMIC_MATERIAL_FINGERPRINT_SLOTS);

    private RtMaterialDiagnostics() {
    }

    public static void textureLoadRequested(
            String sourceKind,
            String catalogName,
            String resourceName
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = textureLoadRequests.incrementAndGet();
        if (shouldLog(sequence)) {
            logInfo(
                    "rt material texture load requested: sequence={}, sourceKind={}, catalogName={}, resource={}",
                    sequence,
                    sourceKind,
                    catalogName,
                    resourceName
            );
        }
        maybeLogSummary();
    }

    public static void textureDecoded(
            String sourceKind,
            String catalogName,
            String resourceName,
            int imageWidth,
            int imageHeight,
            int frameWidth,
            int frameHeight,
            int pixelCount,
            boolean transparent,
            int animationFrameCount
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = textureLoadDecoded.incrementAndGet();
        if (shouldLog(sequence)) {
            logInfo(
                    "rt material texture decoded: sequence={}, sourceKind={}, catalogName={}, resource={}, image={}x{}, frame={}x{}, pixels={}, transparent={}, animationFrames={}",
                    sequence,
                    sourceKind,
                    catalogName,
                    resourceName,
                    imageWidth,
                    imageHeight,
                    frameWidth,
                    frameHeight,
                    pixelCount,
                    transparent,
                    animationFrameCount
            );
        }
        maybeLogSummary();
    }

    public static void textureFallback(
            String sourceKind,
            String catalogName,
            String resourceName,
            String reason
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = textureLoadFallbacks.incrementAndGet();
        if (shouldLog(sequence)) {
            logWarn(
                    "rt material texture fallback: sequence={}, sourceKind={}, catalogName={}, resource={}, reason={}",
                    sequence,
                    sourceKind,
                    catalogName,
                    resourceName,
                    reason
            );
        }
        maybeLogSummary();
    }

    public static void textureRegistered(
            int textureId,
            long catalogRevision,
            int catalogTextureCount,
            String catalogName,
            int width,
            int height,
            int pixelCount,
            boolean transparent,
            int animationFrameCount
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = textureRegistrations.incrementAndGet();
        if (shouldLog(sequence)) {
            logInfo(
                    "rt material texture registered: sequence={}, textureId={}, catalogRevision={}, catalogTextureCount={}, catalogName={}, size={}x{}, pixels={}, transparent={}, animationFrames={}",
                    sequence,
                    textureId,
                    catalogRevision,
                    catalogTextureCount,
                    catalogName,
                    width,
                    height,
                    pixelCount,
                    transparent,
                    animationFrameCount
            );
        }
        maybeLogSummary();
    }

    public static void textureCatalogSnapshot(
            long catalogRevision,
            int textureCount,
            int texturePixels,
            int estimatedBytes
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = textureCatalogSnapshots.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material texture catalog snapshot: sequence={}, catalogRevision={}, textureCount={}, texturePixels={}, estimatedBytes={}",
                    sequence,
                    catalogRevision,
                    textureCount,
                    texturePixels,
                    estimatedBytes
            );
        }
        maybeLogSummary();
    }

    public static void textureAnimationAdvanced(
            long animationTicks,
            long catalogRevision,
            int animatedTextures,
            int changedTextures,
            int changedPixels
    ) {
        if (!enabled() || changedTextures <= 0) {
            return;
        }
        long sequence = textureAnimationBatches.incrementAndGet();
        textureAnimationChanges.addAndGet(changedTextures);
        textureAnimationPixels.addAndGet(changedPixels);
        if (shouldLog(sequence)) {
            logInfo(
                    "rt material texture animation advanced: sequence={}, animationTicks={}, catalogRevision={}, animatedTextures={}, changedTextures={}, changedPixels={}",
                    sequence,
                    animationTicks,
                    catalogRevision,
                    animatedTextures,
                    changedTextures,
                    changedPixels
            );
        }
        maybeLogSummary();
    }

    public static void textureResolutionCacheAccess(
            String cacheKind,
            boolean hit,
            int primaryKey,
            int secondaryKey,
            int cacheEntries,
            int resolvedValue
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = textureCacheAccesses.incrementAndGet();
        if (hit) {
            textureCacheHits.incrementAndGet();
        }
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material texture cache access: sequence={}, cacheKind={}, hit={}, primaryKey={}, secondaryKey={}, cacheEntries={}, resolvedValue={}",
                    sequence, cacheKind, hit, primaryKey, secondaryKey, cacheEntries, resolvedValue
            );
        }
        maybeLogSummary();
    }

    public static void textureResolutionCacheStored(
            String cacheKind,
            int primaryKey,
            int secondaryKey,
            int cacheEntries,
            int resolvedValue
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = textureCacheStores.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material texture cache stored: sequence={}, cacheKind={}, primaryKey={}, secondaryKey={}, cacheEntries={}, resolvedValue={}",
                    sequence, cacheKind, primaryKey, secondaryKey, cacheEntries, resolvedValue
            );
        }
        maybeLogSummary();
    }

    public static void textureResolutionCacheCleared(
            String cacheKind,
            String reason,
            int clearedEntries,
            int capacityLimit
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = textureCacheClears.incrementAndGet();
        logInfo(
                "rt material texture cache cleared: sequence={}, cacheKind={}, reason={}, clearedEntries={}, capacityLimit={}",
                sequence, cacheKind, reason, clearedEntries, capacityLimit
        );
        maybeLogSummary();
    }

    public static void blockFaceTextureResolved(
            int blockStateId,
            int direction,
            String source,
            int textureId,
            boolean tinted,
            int tintIndex,
            boolean alphaCutout,
            boolean shade
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = blockFaceResolutions.incrementAndGet();
        if (shouldLog(sequence)) {
            logInfo(
                    "rt material block face texture resolved: sequence={}, blockStateId={}, direction={}, source={}, textureId={}, tinted={}, tintIndex={}, alphaCutout={}, shade={}",
                    sequence, blockStateId, direction, source, textureId, tinted, tintIndex, alphaCutout, shade
            );
        }
        maybeLogSummary();
    }

    public static void fluidTextureResolved(
            int blockStateId,
            int direction,
            int fluidAmount,
            boolean flowingSurface,
            boolean overlaySide,
            String source,
            int textureId,
            boolean tinted,
            boolean alphaCutout
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = fluidResolutions.incrementAndGet();
        if (shouldLog(sequence)) {
            logInfo(
                    "rt material fluid texture resolved: sequence={}, blockStateId={}, direction={}, fluidAmount={}, flowingSurface={}, overlaySide={}, source={}, textureId={}, tinted={}, alphaCutout={}",
                    sequence, blockStateId, direction, fluidAmount, flowingSurface, overlaySide, source, textureId, tinted, alphaCutout
            );
        }
        maybeLogSummary();
    }

    public static void modelQuadsResolved(
            int blockStateId,
            String source,
            int partCount,
            int directionalQuads,
            int unculledQuads,
            boolean simpleCube,
            boolean usesBakedGeometry
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = modelQuadResolutions.incrementAndGet();
        if (shouldLog(sequence)) {
            logInfo(
                    "rt material model quads resolved: sequence={}, blockStateId={}, source={}, parts={}, directionalQuads={}, unculledQuads={}, simpleCube={}, usesBakedGeometry={}",
                    sequence, blockStateId, source, partCount, directionalQuads, unculledQuads, simpleCube, usesBakedGeometry
            );
        }
        maybeLogSummary();
    }

    public static void materialSlotUpdated(
            int slot, boolean newSlot, boolean changed, String rangeDecision, int requiredFaces,
            int previousFirstFace, int previousCapacity, int currentFirstFace, int currentCapacity,
            int activeSlots, int slotCount, int freeSlots, int faceCapacity, int freeRanges
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = materialSlotUpdates.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material slot updated: sequence={}, slot={}, newSlot={}, changed={}, rangeDecision={}, requiredFaces={}, previousRange={first={}, capacity={}}, currentRange={first={}, capacity={}}, slots={active={}, total={}, free={}}, faces={capacity={}, freeRanges={}}",
                    sequence, slot, newSlot, changed, rangeDecision, requiredFaces, previousFirstFace, previousCapacity,
                    currentFirstFace, currentCapacity, activeSlots, slotCount, freeSlots, faceCapacity, freeRanges
            );
        }
        maybeLogSummary();
    }

    public static void materialSlotAllocated(
            int slot, boolean reusedSlot, boolean restoredRetiredCapacity, int requiredFaces,
            int firstFace, int capacity, int activeSlots, int slotCount, int freeSlots,
            int faceCapacity, int freeRanges
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = materialSlotAllocations.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material slot allocated: sequence={}, slot={}, reusedSlot={}, restoredRetiredCapacity={}, requiredFaces={}, range={first={}, capacity={}}, slots={active={}, total={}, free={}}, faces={capacity={}, freeRanges={}}",
                    sequence, slot, reusedSlot, restoredRetiredCapacity, requiredFaces, firstFace, capacity,
                    activeSlots, slotCount, freeSlots, faceCapacity, freeRanges
            );
        }
        maybeLogSummary();
    }

    public static void materialSlotReleased(
            Integer slot, int firstFace, int capacity, int activeSlots, int slotCount,
            int freeSlots, int faceCapacity, int freeRanges
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = materialSlotReleases.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material slot released: sequence={}, slot={}, range={first={}, capacity={}}, slots={active={}, total={}, free={}}, faces={capacity={}, freeRanges={}}",
                    sequence, slot, firstFace, capacity, activeSlots, slotCount, freeSlots, faceCapacity, freeRanges
            );
        }
        maybeLogSummary();
    }

    public static void materialSlotsCleared(
            int activeSlots,
            int slotCount,
            int faceCapacity,
            int freeRanges
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = materialSlotClears.incrementAndGet();
        logInfo(
                "rt material slots cleared: sequence={}, activeSlots={}, slotCount={}, faceCapacity={}, freeRanges={}",
                sequence, activeSlots, slotCount, faceCapacity, freeRanges
        );
        maybeLogSummary();
    }

    public static void materialDirtySlotsConsumed(int dirtySlots, int activeSlots, int slotCount) {
        if (!enabled()) {
            return;
        }
        long sequence = materialDirtySlotBatches.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material dirty slots consumed: sequence={}, dirtySlots={}, activeSlots={}, slotCount={}",
                    sequence, dirtySlots, activeSlots, slotCount
            );
        }
        maybeLogSummary();
    }

    public static void materialTrailingSlotsTrimmed(
            int trimmedSlots, int retainedPreferredCapacity, int activeSlots, int slotCount,
            int faceCapacity, int freeRanges
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = materialTrailingSlotTrims.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material trailing slots trimmed: sequence={}, trimmedSlots={}, retainedPreferredCapacity={}, activeSlots={}, slotCount={}, faceCapacity={}, freeRanges={}",
                    sequence, trimmedSlots, retainedPreferredCapacity, activeSlots, slotCount, faceCapacity, freeRanges
            );
        }
        maybeLogSummary();
    }

    public static void dynamicMeshBuilt(
            String meshKind,
            long assetId,
            long revision,
            int primitiveCount,
            int vertexCount,
            int triangleCount,
            int materialFaces,
            long estimatedBytes
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = dynamicMeshBuilds.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material dynamic mesh built: sequence={}, meshKind={}, assetId={}, revision={}, primitives={}, vertices={}, triangles={}, materialFaces={}, estimatedBytes={}",
                    sequence, meshKind, assetId, revision, primitiveCount, vertexCount, triangleCount, materialFaces, estimatedBytes
            );
        }
        maybeLogSummary();
    }

    public static void dynamicMeshMaterialPacked(
            String meshKind,
            long assetId,
            long revision,
            long primitiveId,
            int primitiveCount,
            int faceCount,
            int texturedFaces,
            int tintedFaces,
            int alphaCutoutFaces,
            int translucentFaces,
            int emissiveFaces,
            int foilFaces,
            int minimumTextureId,
            int maximumTextureId,
            int textureSignature,
            int materialSignature
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = dynamicMeshMaterialPacks.incrementAndGet();
        long fingerprint = dynamicMaterialFingerprint(
                faceCount,
                texturedFaces,
                tintedFaces,
                alphaCutoutFaces,
                translucentFaces,
                emissiveFaces,
                foilFaces,
                minimumTextureId,
                maximumTextureId,
                textureSignature,
                materialSignature
        );
        if (!rememberFingerprint(
                dynamicMaterialFingerprints,
                dynamicMeshMaterialFingerprintCollisions,
                fingerprint
        )) {
            maybeLogSummary();
            return;
        }
        dynamicMeshMaterialUniquePacks.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material dynamic mesh packed: sequence={}, meshKind={}, assetId={}, revision={}, primitiveId={}, primitives={}, faces={}, textured={}, tinted={}, alphaCutout={}, translucent={}, emissive={}, foil={}, textureRange={}..{}, textureSignature=0x{}, materialSignature=0x{}",
                    sequence, meshKind, assetId, revision, primitiveId, primitiveCount, faceCount, texturedFaces,
                    tintedFaces, alphaCutoutFaces, translucentFaces, emissiveFaces, foilFaces, minimumTextureId,
                    maximumTextureId, Integer.toUnsignedString(textureSignature, 16),
                    Integer.toUnsignedString(materialSignature, 16)
            );
        }
        maybeLogSummary();
    }

    public static void vanillaModelMaterialResolved(
            String renderTypeName,
            String textureSourceKind,
            String textureSource,
            int textureId,
            int tintRgba8,
            boolean tinted,
            boolean alphaCutout,
            DynamicMeshInstance.BlendMode blendMode,
            int lightEmission,
            int foilMode,
            int outlineRgba8,
            boolean outlineOnly,
            boolean alwaysOnTop,
            boolean overlayEnabled,
            int overlayCoords,
            boolean uvTransformWrapped
    ) {
        if (!enabled()) {
            return;
        }
        vanillaModelMaterialPasses.incrementAndGet();
        long fingerprint = modelMaterialFingerprint(
                renderTypeName,
                textureSourceKind,
                textureId,
                tintRgba8,
                tinted,
                alphaCutout,
                blendMode,
                lightEmission,
                foilMode,
                outlineRgba8,
                outlineOnly,
                alwaysOnTop,
                overlayEnabled,
                overlayCoords,
                uvTransformWrapped
        );
        if (!rememberModelMaterialFingerprint(fingerprint)) {
            return;
        }
        long sequence = vanillaModelMaterialUniquePasses.incrementAndGet();
        if (shouldLog(sequence)) {
            logInfo(
                    "rt material vanilla model pass resolved: sequence={}, renderType={}, textureSourceKind={}, textureSource={}, textureId={}, tintRgba8=0x{}, tinted={}, alphaCutout={}, blendMode={}, lightEmission={}, foilMode={}, outlineRgba8=0x{}, outlineOnly={}, alwaysOnTop={}, overlayEnabled={}, overlayCoords=0x{}, uvTransformWrapped={}",
                    sequence,
                    renderTypeName,
                    textureSourceKind,
                    textureSource,
                    textureId,
                    Integer.toUnsignedString(tintRgba8, 16),
                    tinted,
                    alphaCutout,
                    blendMode,
                    lightEmission,
                    foilMode,
                    Integer.toUnsignedString(outlineRgba8, 16),
                    outlineOnly,
                    alwaysOnTop,
                    overlayEnabled,
                    Integer.toUnsignedString(overlayCoords, 16),
                    uvTransformWrapped
            );
        }
        maybeLogSummary();
    }

    public static void vanillaModelMaterialSkipped(String renderTypeName, String reason) {
        if (!enabled()) {
            return;
        }
        long sequence = vanillaModelMaterialSkips.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material vanilla model pass skipped: sequence={}, renderType={}, reason={}",
                    sequence,
                    renderTypeName,
                    reason
            );
        }
        maybeLogSummary();
    }

    public static void materialSnapshotChanged(
            String stage,
            long materialRevision,
            int sectionCount,
            int faceCount,
            int fallbackColorFaces,
            int fluidFaces,
            int emissiveFaces,
            int textureRecords,
            int texturePixels,
            long textureRevision,
            int instanceLayoutHash,
            int sectionRecordHash,
            int faceRecordHash
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = materialSnapshotChanges.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material snapshot changed: sequence={}, stage={}, materialRevision={}, sections={}, faces={}, fallbackColorFaces={}, fluidFaces={}, emissiveFaces={}, textureRecords={}, texturePixels={}, textureRevision={}, instanceLayoutHash=0x{}, sectionRecordHash=0x{}, faceRecordHash=0x{}",
                    sequence,
                    stage,
                    materialRevision,
                    sectionCount,
                    faceCount,
                    fallbackColorFaces,
                    fluidFaces,
                    emissiveFaces,
                    textureRecords,
                    texturePixels,
                    textureRevision,
                    Integer.toUnsignedString(instanceLayoutHash, 16),
                    Integer.toUnsignedString(sectionRecordHash, 16),
                    Integer.toUnsignedString(faceRecordHash, 16)
            );
        }
        maybeLogSummary();
    }

    public static void materialUploadDeduplicated(
            long materialRevision,
            long textureRevision,
            int sectionCount,
            int faceCount
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = materialUploadDeduplications.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material upload deduplicated: sequence={}, materialRevision={}, textureRevision={}, sections={}, faces={}",
                    sequence,
                    materialRevision,
                    textureRevision,
                    sectionCount,
                    faceCount
            );
        }
        maybeLogSummary();
    }

    public static void materialUploadSubmitted(
            long materialRevision,
            long textureRevision,
            int sectionCount,
            int faceCount,
            int textureRecords,
            int texturePixels,
            boolean materialBuffersChanged,
            boolean fullUpload,
            boolean copiedPreviousBuffers,
            int allocatedBufferCount,
            long dirtySectionRecords,
            long dirtyFaceRecords,
            long dirtyTextureRecords,
            long dirtyTexturePixels,
            long stagedBytes,
            long requiredSectionBytes,
            long requiredFaceBytes,
            long requiredTextureRecordBytes,
            long requiredTexturePixelBytes,
            double cpuPrepareMillis,
            double recordAndSubmitMillis
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = materialUploadSubmissions.incrementAndGet();
        materialUploadStagedBytes.addAndGet(stagedBytes);
        if (fullUpload) {
            materialUploadFull.incrementAndGet();
        }
        if (!materialBuffersChanged) {
            materialUploadInPlace.incrementAndGet();
        }
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material upload submitted: sequence={}, materialRevision={}, textureRevision={}, sections={}, faces={}, textureRecords={}, texturePixels={}, materialBuffersChanged={}, fullUpload={}, copiedPreviousBuffers={}, allocatedBufferCount={}, dirtySectionRecords={}, dirtyFaceRecords={}, dirtyTextureRecords={}, dirtyTexturePixels={}, stagedBytes={}, requiredBytes={section={}, face={}, textureRecord={}, texturePixel={}}, timingMs={cpuPrepare={}, recordAndSubmit={}}",
                    sequence,
                    materialRevision,
                    textureRevision,
                    sectionCount,
                    faceCount,
                    textureRecords,
                    texturePixels,
                    materialBuffersChanged,
                    fullUpload,
                    copiedPreviousBuffers,
                    allocatedBufferCount,
                    dirtySectionRecords,
                    dirtyFaceRecords,
                    dirtyTextureRecords,
                    dirtyTexturePixels,
                    stagedBytes,
                    requiredSectionBytes,
                    requiredFaceBytes,
                    requiredTextureRecordBytes,
                    requiredTexturePixelBytes,
                    String.format(java.util.Locale.ROOT, "%.3f", cpuPrepareMillis),
                    String.format(java.util.Locale.ROOT, "%.3f", recordAndSubmitMillis)
            );
        }
        maybeLogSummary();
    }

    public static void materialUploadCompleted(
            long materialRevision,
            long textureRevision,
            long elapsedMillis,
            boolean materialBuffersChanged,
            boolean fullUpload,
            long stagedBytes,
            double cpuPrepareMillis,
            double recordAndSubmitMillis,
            double queueLockWaitMillis,
            double vkQueueSubmitMillis,
            double fenceResidencyUpperBoundMillis,
            double lastNotReadyToObservationMillis,
            long notReadyPolls
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = materialUploadCompletions.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material upload completed: sequence={}, materialRevision={}, textureRevision={}, elapsedMillis={}, materialBuffersChanged={}, fullUpload={}, stagedBytes={}, timingMs={cpuPrepare={}, recordAndSubmit={}, queueLockWait={}, vkQueueSubmit={}, fenceResidencyUpperBound={}, lastNotReadyToObservation={}}, notReadyPolls={}",
                    sequence,
                    materialRevision,
                    textureRevision,
                    elapsedMillis,
                    materialBuffersChanged,
                    fullUpload,
                    stagedBytes,
                    String.format(java.util.Locale.ROOT, "%.3f", cpuPrepareMillis),
                    String.format(java.util.Locale.ROOT, "%.3f", recordAndSubmitMillis),
                    String.format(java.util.Locale.ROOT, "%.3f", queueLockWaitMillis),
                    String.format(java.util.Locale.ROOT, "%.3f", vkQueueSubmitMillis),
                    String.format(java.util.Locale.ROOT, "%.3f", fenceResidencyUpperBoundMillis),
                    String.format(java.util.Locale.ROOT, "%.3f", lastNotReadyToObservationMillis),
                    notReadyPolls
            );
        }
        maybeLogSummary();
    }

    public static void materialUploadActivated(
            long materialRevision,
            long textureRevision,
            boolean materialBuffersChanged,
            boolean fullUpload,
            long stagedBytes
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = materialUploadActivations.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material upload activated: sequence={}, materialRevision={}, textureRevision={}, materialBuffersChanged={}, fullUpload={}, stagedBytes={}",
                    sequence,
                    materialRevision,
                    textureRevision,
                    materialBuffersChanged,
                    fullUpload,
                    stagedBytes
            );
        }
        maybeLogSummary();
    }

    public static void materialUploadCommitted(
            long materialRevision,
            long textureRevision,
            long retiredDescriptorGeneration,
            boolean materialBuffersChanged,
            boolean fullUpload,
            long stagedBytes
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = materialUploadCommits.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material upload committed: sequence={}, materialRevision={}, textureRevision={}, retiredDescriptorGeneration={}, materialBuffersChanged={}, fullUpload={}, stagedBytes={}",
                    sequence,
                    materialRevision,
                    textureRevision,
                    retiredDescriptorGeneration,
                    materialBuffersChanged,
                    fullUpload,
                    stagedBytes
            );
        }
        maybeLogSummary();
    }

    public static void materialUploadRolledBack(
            long materialRevision,
            long textureRevision,
            boolean materialBuffersChanged,
            String reason
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = materialUploadRollbacks.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logWarn(
                    "rt material upload rolled back: sequence={}, materialRevision={}, textureRevision={}, materialBuffersChanged={}, reason={}",
                    sequence,
                    materialRevision,
                    textureRevision,
                    materialBuffersChanged,
                    reason
            );
        }
        maybeLogSummary();
    }

    public static void materialFailure(
            String stage,
            long materialRevision,
            long textureRevision,
            String failureType
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = materialFailures.incrementAndGet();
        if (shouldLog(sequence)) {
            logWarn(
                    "rt material lifecycle failure: sequence={}, stage={}, materialRevision={}, textureRevision={}, failureType={}",
                    sequence,
                    stage,
                    materialRevision,
                    textureRevision,
                    failureType
            );
        }
        maybeLogSummary();
    }

    public static void materialBuffersRetired(long descriptorGeneration, int pendingRetirements) {
        if (!enabled()) {
            return;
        }
        long sequence = materialBufferRetirements.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material buffer batch retired: sequence={}, descriptorGeneration={}, pendingRetirements={}",
                    sequence,
                    descriptorGeneration,
                    pendingRetirements
            );
        }
        maybeLogSummary();
    }

    /** Records the complete allocation decision without formatting on the render thread. */
    public static void materialBufferDecision(
            boolean allowInPlaceUpdate,
            boolean currentBuffersPresent,
            long requiredSectionBytes,
            long requiredFaceBytes,
            long requiredTextureRecordBytes,
            long requiredTexturePixelBytes,
            long currentSectionBytes,
            long currentFaceBytes,
            long currentTextureRecordBytes,
            long currentTexturePixelBytes,
            int reusablePoolSize,
            boolean reusedBatch,
            boolean allocatedBatch
    ) {
        if (!enabled()) {
            return;
        }
        materialBufferDecisions.incrementAndGet();
        if (!allowInPlaceUpdate) {
            materialBufferInPlaceDisallowed.incrementAndGet();
        }
        materialBufferLatestRequiredSectionBytes.set(requiredSectionBytes);
        materialBufferLatestRequiredFaceBytes.set(requiredFaceBytes);
        materialBufferLatestRequiredTextureRecordBytes.set(requiredTextureRecordBytes);
        materialBufferLatestRequiredTexturePixelBytes.set(requiredTexturePixelBytes);
        materialBufferLatestCurrentSectionBytes.set(currentSectionBytes);
        materialBufferLatestCurrentFaceBytes.set(currentFaceBytes);
        materialBufferLatestCurrentTextureRecordBytes.set(currentTextureRecordBytes);
        materialBufferLatestCurrentTexturePixelBytes.set(currentTexturePixelBytes);
        if (!currentBuffersPresent) {
            materialBufferCurrentAbsent.incrementAndGet();
        } else {
            boolean sufficient = true;
            if (currentSectionBytes < requiredSectionBytes) {
                materialBufferSectionCapacityMisses.incrementAndGet();
                sufficient = false;
            }
            if (currentFaceBytes < requiredFaceBytes) {
                materialBufferFaceCapacityMisses.incrementAndGet();
                sufficient = false;
            }
            if (currentTextureRecordBytes < requiredTextureRecordBytes) {
                materialBufferTextureRecordCapacityMisses.incrementAndGet();
                sufficient = false;
            }
            if (currentTexturePixelBytes < requiredTexturePixelBytes) {
                materialBufferTexturePixelCapacityMisses.incrementAndGet();
                sufficient = false;
            }
            if (sufficient) {
                materialBufferCurrentCapacitySufficient.incrementAndGet();
            }
        }
        if (reusedBatch) {
            materialBufferReusableHits.incrementAndGet();
        } else if (allocatedBatch) {
            materialBufferAllocations.incrementAndGet();
            if (reusablePoolSize == 0) {
                materialBufferReusablePoolEmptyMisses.incrementAndGet();
            } else {
                materialBufferReusablePoolIncompatibleMisses.incrementAndGet();
            }
        }
        maybeLogSummary();
    }

    /** Captures only pool-overflow destruction; shutdown cleanup is intentionally excluded. */
    public static void materialBufferOverflowClosed(
            long sectionBytes,
            long faceBytes,
            long textureRecordBytes,
            long texturePixelBytes
    ) {
        if (!enabled()) {
            return;
        }
        long batchBytes = sectionBytes + faceBytes + textureRecordBytes + texturePixelBytes;
        materialBufferOverflowCloses.incrementAndGet();
        materialBufferOverflowClosedBytes.addAndGet(batchBytes);
        materialBufferOverflowMaxBatchBytes.accumulateAndGet(batchBytes, Math::max);
        maybeLogSummary();
    }

    public static void materialBuffersReleased(
            long completedDescriptorGeneration,
            int releasedBatches,
            int reusableBatches,
            int pendingRetirements
    ) {
        if (!enabled() || releasedBatches <= 0) {
            return;
        }
        long sequence = materialBufferReleases.addAndGet(releasedBatches);
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material buffer batches released: releaseSequence={}, completedDescriptorGeneration={}, releasedBatches={}, reusableBatches={}, pendingRetirements={}",
                    sequence,
                    completedDescriptorGeneration,
                    releasedBatches,
                    reusableBatches,
                    pendingRetirements
            );
        }
        maybeLogSummary();
    }

    public static void materialOnlyDecision(
            String decision,
            long boundMaterialRevision,
            long candidateMaterialRevision,
            long boundTextureRevision,
            long candidateTextureRevision
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = materialOnlyDecisions.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material-only decision: sequence={}, decision={}, boundMaterialRevision={}, candidateMaterialRevision={}, boundTextureRevision={}, candidateTextureRevision={}",
                    sequence,
                    decision,
                    boundMaterialRevision,
                    candidateMaterialRevision,
                    boundTextureRevision,
                    candidateTextureRevision
            );
        }
        maybeLogSummary();
    }

    public static void materialBindDeferred(
            String bindKind,
            String reason,
            long materialRevision,
            long textureRevision
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = materialBindDeferrals.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material bind deferred: sequence={}, bindKind={}, reason={}, materialRevision={}, textureRevision={}",
                    sequence,
                    bindKind,
                    reason,
                    materialRevision,
                    textureRevision
            );
        }
        maybeLogSummary();
    }

    public static void materialUploadAwaiting(
            String bindKind,
            long materialRevision,
            long textureRevision
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = materialUploadAwaiting.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material upload awaiting GPU completion: sequence={}, bindKind={}, materialRevision={}, textureRevision={}",
                    sequence,
                    bindKind,
                    materialRevision,
                    textureRevision
            );
        }
        maybeLogSummary();
    }

    public static void descriptorGenerationBound(
            String bindKind,
            long previousGeneration,
            long nextGeneration,
            long topLevelAccelerationStructure,
            boolean materialBuffersChanged,
            long sectionBufferBytes,
            long faceBufferBytes,
            long textureRecordBufferBytes,
            long texturePixelBufferBytes
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = descriptorGenerationBinds.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material descriptor generation bound: sequence={}, bindKind={}, previousGeneration={}, nextGeneration={}, tlas=0x{}, materialBuffersChanged={}, bufferBytes={section={}, face={}, textureRecord={}, texturePixel={}}",
                    sequence,
                    bindKind,
                    previousGeneration,
                    nextGeneration,
                    Long.toUnsignedString(topLevelAccelerationStructure, 16),
                    materialBuffersChanged,
                    sectionBufferBytes,
                    faceBufferBytes,
                    textureRecordBufferBytes,
                    texturePixelBufferBytes
            );
        }
        maybeLogSummary();
    }

    public static void descriptorSetWritten(
            long descriptorGeneration,
            int descriptorIndex,
            long descriptorSet,
            long topLevelAccelerationStructure,
            long sectionBuffer,
            long sectionBufferBytes,
            long faceBuffer,
            long faceBufferBytes,
            long textureRecordBuffer,
            long textureRecordBufferBytes,
            long texturePixelBuffer,
            long texturePixelBufferBytes
    ) {
        if (!enabled()) {
            return;
        }
        long sequence = descriptorSetWrites.incrementAndGet();
        if (shouldLogHot(sequence)) {
            logInfo(
                    "rt material descriptor set written: sequence={}, descriptorGeneration={}, descriptorIndex={}, descriptorSet=0x{}, tlas=0x{}, buffers={section={handle=0x{}, bytes={}}, face={handle=0x{}, bytes={}}, textureRecord={handle=0x{}, bytes={}}, texturePixel={handle=0x{}, bytes={}}}",
                    sequence,
                    descriptorGeneration,
                    descriptorIndex,
                    Long.toUnsignedString(descriptorSet, 16),
                    Long.toUnsignedString(topLevelAccelerationStructure, 16),
                    Long.toUnsignedString(sectionBuffer, 16),
                    sectionBufferBytes,
                    Long.toUnsignedString(faceBuffer, 16),
                    faceBufferBytes,
                    Long.toUnsignedString(textureRecordBuffer, 16),
                    textureRecordBufferBytes,
                    Long.toUnsignedString(texturePixelBuffer, 16),
                    texturePixelBufferBytes
            );
        }
        maybeLogSummary();
    }

    private static boolean enabled() {
        /*
         * Material extraction runs on section workers and is part of normal
         * gameplay throughput.  Retain its forensic counters only during an
         * explicitly requested smoke evidence window; production must not pay
         * atomic traffic or host I/O for renderer diagnostics.
         */
        try {
            return RtTakeoverTimeline.edgeLoggingEnabled() && MCVulkanRT.LOGGER.isInfoEnabled();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /** Lets hot material packing skip all diagnostic-only aggregation when disabled. */
    public static boolean dynamicMaterialDiagnosticsEnabled() {
        return enabled();
    }

    /** Diagnostics are strictly observational and must never interrupt renderer ownership. */
    private static void logInfo(String message, Object... arguments) {
        try {
            MCVulkanRT.LOGGER.info(message, arguments);
        } catch (RuntimeException ignored) {
            // Logging is intentionally isolated from the render path.
        }
    }

    /** Diagnostics are strictly observational and must never interrupt renderer ownership. */
    private static void logWarn(String message, Object... arguments) {
        try {
            MCVulkanRT.LOGGER.warn(message, arguments);
        } catch (RuntimeException ignored) {
            // Logging is intentionally isolated from the render path.
        }
    }

    private static boolean shouldLog(long sequence) {
        return RtTakeoverTimeline.verboseIoEnabled()
                && (sequence <= INITIAL_DETAIL_EVENTS || sequence % PERIODIC_DETAIL_EVENTS == 0L);
    }

    private static boolean shouldLogHot(long sequence) {
        return RtTakeoverTimeline.verboseIoEnabled()
                && (sequence <= 8L || sequence % PERIODIC_HOT_DETAIL_EVENTS == 0L);
    }

    private static boolean rememberModelMaterialFingerprint(long fingerprint) {
        return rememberFingerprint(
                modelMaterialFingerprints,
                vanillaModelMaterialFingerprintCollisions,
                fingerprint
        );
    }

    private static boolean rememberFingerprint(
            AtomicLongArray fingerprints,
            AtomicLong collisionCounter,
            long fingerprint
    ) {
        int start = Long.hashCode(fingerprint) & (fingerprints.length() - 1);
        for (int probe = 0; probe < 4; probe++) {
            int slot = (start + probe) & (fingerprints.length() - 1);
            long observed = fingerprints.get(slot);
            if (observed == fingerprint) {
                return false;
            }
            if (observed == 0L && fingerprints.compareAndSet(slot, 0L, fingerprint)) {
                return true;
            }
        }
        collisionCounter.incrementAndGet();
        return false;
    }

    private static long modelMaterialFingerprint(
            String renderTypeName,
            String textureSourceKind,
            int textureId,
            int tintRgba8,
            boolean tinted,
            boolean alphaCutout,
            DynamicMeshInstance.BlendMode blendMode,
            int lightEmission,
            int foilMode,
            int outlineRgba8,
            boolean outlineOnly,
            boolean alwaysOnTop,
            boolean overlayEnabled,
            int overlayCoords,
            boolean uvTransformWrapped
    ) {
        long fingerprint = 0x9E3779B97F4A7C15L;
        fingerprint = mixFingerprint(fingerprint, stableStringHash(renderTypeName));
        fingerprint = mixFingerprint(fingerprint, stableStringHash(textureSourceKind));
        fingerprint = mixFingerprint(fingerprint, textureId);
        fingerprint = mixFingerprint(fingerprint, tintRgba8);
        fingerprint = mixFingerprint(fingerprint, tinted ? 1L : 0L);
        fingerprint = mixFingerprint(fingerprint, alphaCutout ? 1L : 0L);
        fingerprint = mixFingerprint(
                fingerprint,
                Objects.requireNonNull(blendMode, "blendMode").faceCode()
        );
        fingerprint = mixFingerprint(fingerprint, lightEmission);
        fingerprint = mixFingerprint(fingerprint, foilMode);
        fingerprint = mixFingerprint(fingerprint, outlineRgba8);
        fingerprint = mixFingerprint(fingerprint, outlineOnly ? 1L : 0L);
        fingerprint = mixFingerprint(fingerprint, alwaysOnTop ? 1L : 0L);
        fingerprint = mixFingerprint(fingerprint, overlayEnabled ? 1L : 0L);
        fingerprint = mixFingerprint(fingerprint, overlayCoords);
        fingerprint = mixFingerprint(fingerprint, uvTransformWrapped ? 1L : 0L);
        return fingerprint == 0L ? 1L : fingerprint;
    }

    private static long dynamicMaterialFingerprint(
            int faceCount,
            int texturedFaces,
            int tintedFaces,
            int alphaCutoutFaces,
            int translucentFaces,
            int emissiveFaces,
            int foilFaces,
            int minimumTextureId,
            int maximumTextureId,
            int textureSignature,
            int materialSignature
    ) {
        long fingerprint = 0xD1B5_4A32_D192_ED03L;
        fingerprint = mixFingerprint(fingerprint, faceCount);
        fingerprint = mixFingerprint(fingerprint, texturedFaces);
        fingerprint = mixFingerprint(fingerprint, tintedFaces);
        fingerprint = mixFingerprint(fingerprint, alphaCutoutFaces);
        fingerprint = mixFingerprint(fingerprint, translucentFaces);
        fingerprint = mixFingerprint(fingerprint, emissiveFaces);
        fingerprint = mixFingerprint(fingerprint, foilFaces);
        fingerprint = mixFingerprint(fingerprint, minimumTextureId);
        fingerprint = mixFingerprint(fingerprint, maximumTextureId);
        fingerprint = mixFingerprint(fingerprint, textureSignature);
        fingerprint = mixFingerprint(fingerprint, materialSignature);
        return fingerprint == 0L ? 1L : fingerprint;
    }

    private static long mixFingerprint(long current, long value) {
        long mixed = current ^ (value + 0x9E3779B97F4A7C15L + (current << 6) + (current >>> 2));
        return mixed ^ (mixed >>> 30);
    }

    private static long stableStringHash(String value) {
        return value == null ? 0L : value.hashCode();
    }

    private static void maybeLogSummary() {
        long now = System.nanoTime();
        long scheduled = nextSummaryNanos.get();
        if (now < scheduled || !nextSummaryNanos.compareAndSet(scheduled, now + SUMMARY_INTERVAL_NANOS)) {
            return;
        }
        logInfo(
                "rt material diagnostics summary: textures={requested={}, decoded={}, fallbacks={}, registered={}, snapshots={}, animationBatches={}, animationChangedTextures={}, animationChangedPixels={}, cacheAccesses={}, cacheHits={}, cacheStores={}, cacheClears={}, blockFaces={}, fluids={}, modelQuads={}}, vanillaModel={passes={}, uniqueSignatures={}, skipped={}, fingerprintCollisions={}}, slots={allocated={}, updated={}, released={}, cleared={}, dirtyBatches={}, trailingTrims={}}, dynamic={meshBuilds={}, materialPacks={}, uniqueMaterialSignatures={}, fingerprintCollisions={}}, snapshots={changed={}}, uploads={deduplicated={}, submitted={}, completed={}, activated={}, committed={}, rolledBack={}, failures={}, stagedBytes={}, full={}, inPlace={}}, buffers={retired={}, released={}, decisions={}, inPlaceDisallowed={}, currentAbsent={}, currentCapacitySufficient={}, capacityMisses={section={}, face={}, textureRecord={}, texturePixel={}}, reuse={hits={}, emptyMisses={}, incompatibleMisses={}}, allocations={}, overflowCloses={}, overflowClosedBytes={}, overflowMaxBatchBytes={}, latestRequiredBytes={section={}, face={}, textureRecord={}, texturePixel={}}, latestCurrentBytes={section={}, face={}, textureRecord={}, texturePixel={}}}, control={materialOnlyDecisions={}, bindDeferrals={}, awaitingGpu={}}, descriptors={generationBinds={}, setWrites={}}",
                textureLoadRequests.get(),
                textureLoadDecoded.get(),
                textureLoadFallbacks.get(),
                textureRegistrations.get(),
                textureCatalogSnapshots.get(),
                textureAnimationBatches.get(),
                textureAnimationChanges.get(),
                textureAnimationPixels.get(),
                textureCacheAccesses.get(),
                textureCacheHits.get(),
                textureCacheStores.get(),
                textureCacheClears.get(),
                blockFaceResolutions.get(),
                fluidResolutions.get(),
                modelQuadResolutions.get(),
                vanillaModelMaterialPasses.get(),
                vanillaModelMaterialUniquePasses.get(),
                vanillaModelMaterialSkips.get(),
                vanillaModelMaterialFingerprintCollisions.get(),
                materialSlotAllocations.get(),
                materialSlotUpdates.get(),
                materialSlotReleases.get(),
                materialSlotClears.get(),
                materialDirtySlotBatches.get(),
                materialTrailingSlotTrims.get(),
                dynamicMeshBuilds.get(),
                dynamicMeshMaterialPacks.get(),
                dynamicMeshMaterialUniquePacks.get(),
                dynamicMeshMaterialFingerprintCollisions.get(),
                materialSnapshotChanges.get(),
                materialUploadDeduplications.get(),
                materialUploadSubmissions.get(),
                materialUploadCompletions.get(),
                materialUploadActivations.get(),
                materialUploadCommits.get(),
                materialUploadRollbacks.get(),
                materialFailures.get(),
                materialUploadStagedBytes.get(),
                materialUploadFull.get(),
                materialUploadInPlace.get(),
                materialBufferRetirements.get(),
                materialBufferReleases.get(),
                materialBufferDecisions.get(),
                materialBufferInPlaceDisallowed.get(),
                materialBufferCurrentAbsent.get(),
                materialBufferCurrentCapacitySufficient.get(),
                materialBufferSectionCapacityMisses.get(),
                materialBufferFaceCapacityMisses.get(),
                materialBufferTextureRecordCapacityMisses.get(),
                materialBufferTexturePixelCapacityMisses.get(),
                materialBufferReusableHits.get(),
                materialBufferReusablePoolEmptyMisses.get(),
                materialBufferReusablePoolIncompatibleMisses.get(),
                materialBufferAllocations.get(),
                materialBufferOverflowCloses.get(),
                materialBufferOverflowClosedBytes.get(),
                materialBufferOverflowMaxBatchBytes.get(),
                materialBufferLatestRequiredSectionBytes.get(),
                materialBufferLatestRequiredFaceBytes.get(),
                materialBufferLatestRequiredTextureRecordBytes.get(),
                materialBufferLatestRequiredTexturePixelBytes.get(),
                materialBufferLatestCurrentSectionBytes.get(),
                materialBufferLatestCurrentFaceBytes.get(),
                materialBufferLatestCurrentTextureRecordBytes.get(),
                materialBufferLatestCurrentTexturePixelBytes.get(),
                materialOnlyDecisions.get(),
                materialBindDeferrals.get(),
                materialUploadAwaiting.get(),
                descriptorGenerationBinds.get(),
                descriptorSetWrites.get()
        );
    }
}

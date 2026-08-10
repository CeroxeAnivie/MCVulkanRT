package top.ceroxe.mcvulkanrt.integration.transientstate;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
import org.joml.Matrix4fc;
import org.joml.Matrix3fc;
import org.joml.Quaternionfc;

/** Single-writer, bounded G11 transient lifetime and budget owner. */
public final class RtTransientFrameOwner implements RtTransientCaptureSink {
    private static final org.slf4j.Logger LOGGER =
            org.slf4j.LoggerFactory.getLogger("MCVulkanRT/G11Transient");
    private static final org.joml.Matrix4f IDENTITY_TRANSFORM = new org.joml.Matrix4f();
    private static final RtTransientFailureCode[] FAILURE_CODES = RtTransientFailureCode.values();
    private static final RtTransientFailureSite[] FAILURE_SITES = RtTransientFailureSite.values();
    private static final long UNBOUND_THREAD = -1L;

    private final long[] currentCounts = new long[RtTransientKind.values().length];
    private final long[] totalCounts = new long[RtTransientKind.values().length];
    private final long[] overflowCounts = new long[RtTransientKind.values().length];
    private final RtParticleQuadBuffer particleQuads = new RtParticleQuadBuffer();
    private final RtWeatherColumnBuffer weatherColumns = new RtWeatherColumnBuffer();
    private final RtFirePayloadBuffer fires = new RtFirePayloadBuffer();
    private final RtLeashPayloadBuffer leashes = new RtLeashPayloadBuffer();
    private final RtShadowPayloadBuffer shadows = new RtShadowPayloadBuffer();
    private final RtMovingBlockPayloadBuffer movingBlocks = new RtMovingBlockPayloadBuffer();
    private final RtBlockBreakingPayloadBuffer breakingBlocks = new RtBlockBreakingPayloadBuffer();
    private final RtOutlineEdgeBuffer blockOutlineEdges = new RtOutlineEdgeBuffer();
    private final RtEntityOutlinePayloadBuffer entityOutlines = new RtEntityOutlinePayloadBuffer();
    private final RtNameTagPayloadBuffer nameTags = new RtNameTagPayloadBuffer();
    private final RtDebugGizmoPayloadBuffer debugGizmos = new RtDebugGizmoPayloadBuffer();
    private boolean worldBorderPresent;
    private double worldBorderMinX;
    private double worldBorderMaxX;
    private double worldBorderMinZ;
    private double worldBorderMaxZ;
    private int worldBorderTint;
    private double worldBorderAlpha;
    private double worldBorderRenderDistance;
    private float worldBorderDepthFar;
    private float worldBorderTextureOffset;

    private final AtomicLong ownerThreadId = new AtomicLong(UNBOUND_THREAD);
    private final AtomicLong wrongThreadAccesses = new AtomicLong();
    /** Code and site are published atomically so cold diagnostics can never observe a torn pair. */
    private final AtomicLong firstFailure = new AtomicLong();
    private boolean particleInvalidReported;
    private volatile long observedTransitionToken;
    private volatile long appliedTransitionToken;
    private volatile long levelEpoch;
    private volatile boolean levelActive;
    private volatile boolean frameOpen;
    private volatile boolean closed;
    private volatile boolean gateFailed;

    private long framesStarted;
    private long framesPublished;
    private long framesAborted;
    private long transitionPendingSkips;
    private long inactiveLevelSkips;
    private long frameSequence;
    private long currentPayloadKindMask;
    private long publishedPayloadKindMask;
    private long totalPayloadBytes;
    private long environmentRevision;
    private long environmentLevelEpoch;
    private long resourceGeneration;
    private double frameCameraX;
    private double frameCameraY;
    private double frameCameraZ;
    private boolean frameCameraBound;

    public void observeLevelTransition(long token) {
        if (!enterOwnerThread()) return;
        if (closed) {
            fail(RtTransientFailureCode.CLOSED_OWNER_ACCESS);
            return;
        }
        if (token <= 0L || token <= observedTransitionToken) {
            fail(RtTransientFailureCode.INVALID_TRANSITION);
            return;
        }
        observedTransitionToken = token;
        abortOpenFrame();
    }

    public void applyLevelTransition(long token, long epoch, boolean active) {
        if (!enterOwnerThread()) return;
        if (closed) {
            fail(RtTransientFailureCode.CLOSED_OWNER_ACCESS);
            return;
        }
        if (token <= appliedTransitionToken || token > observedTransitionToken || epoch <= levelEpoch) {
            fail(RtTransientFailureCode.INVALID_TRANSITION);
            return;
        }
        Arrays.fill(currentCounts, 0L);
        appliedTransitionToken = token;
        levelEpoch = epoch;
        levelActive = active;
    }

    @Override
    public boolean beginFrame() {
        if (!enterOwnerThread()) return false;
        framesStarted = incrementSaturated(framesStarted);
        if (closed) {
            fail(RtTransientFailureCode.CLOSED_OWNER_ACCESS);
            return false;
        }
        if (frameOpen) {
            fail(RtTransientFailureCode.REENTRANT_FRAME);
            return false;
        }
        if (!currentTransition()) {
            transitionPendingSkips = incrementSaturated(transitionPendingSkips);
            return false;
        }
        if (!levelActive || levelEpoch <= 0L) {
            inactiveLevelSkips = incrementSaturated(inactiveLevelSkips);
            return false;
        }
        long next = frameSequence + 1L;
        if (next <= 0L) {
            fail(RtTransientFailureCode.REVISION_EXHAUSTED);
            return false;
        }
        Arrays.fill(currentCounts, 0L);
        currentPayloadKindMask = 0L;
        particleQuads.clear();
        weatherColumns.begin();
        fires.clear();
        leashes.clear();
        shadows.clear();
        movingBlocks.clear();
        breakingBlocks.clear();
        blockOutlineEdges.clear();
        entityOutlines.clear();
        nameTags.clear();
        debugGizmos.clear();
        worldBorderPresent = false;
        environmentRevision = 0L;
        environmentLevelEpoch = 0L;
        resourceGeneration = 0L;
        frameCameraBound = false;
        frameSequence = next;
        frameOpen = true;
        return true;
    }

    @Override
    public void beginFramePayload(double cameraX, double cameraY, double cameraZ) {
        if (!enterOwnerThread() || !frameOpen) return;
        try {
            particleQuads.begin(cameraX, cameraY, cameraZ);
            frameCameraX = cameraX;
            frameCameraY = cameraY;
            frameCameraZ = cameraZ;
            frameCameraBound = true;
        } catch (IllegalArgumentException failure) {
            fail(RtTransientFailureCode.INVALID_AMOUNT, RtTransientFailureSite.FRAME_CAMERA);
        }
    }

    /** Binds transient payloads to the exact environment publication that supplied their camera. */
    public boolean bindFrameEnvironment(
            long revision,
            long environmentEpoch,
            double cameraX,
            double cameraY,
            double cameraZ
    ) {
        if (!enterOwnerThread() || !frameOpen) return false;
        if (revision <= 0L || environmentEpoch != levelEpoch || environmentRevision != 0L
                || !frameCameraBound
                || Double.doubleToLongBits(cameraX) != Double.doubleToLongBits(frameCameraX)
                || Double.doubleToLongBits(cameraY) != Double.doubleToLongBits(frameCameraY)
                || Double.doubleToLongBits(cameraZ) != Double.doubleToLongBits(frameCameraZ)) {
            fail(RtTransientFailureCode.ENVIRONMENT_CAUSALITY, RtTransientFailureSite.FRAME_ENVIRONMENT);
            return false;
        }
        environmentRevision = revision;
        environmentLevelEpoch = environmentEpoch;
        return true;
    }

    /** Binds every transient asset lookup to the exact reload generation active at extraction. */
    public boolean bindFrameResourceGeneration(long generation) {
        if (!enterOwnerThread() || !frameOpen) return false;
        if (generation <= 0L || resourceGeneration != 0L) {
            fail(
                    RtTransientFailureCode.ENVIRONMENT_CAUSALITY,
                    RtTransientFailureSite.FRAME_RESOURCE_GENERATION
            );
            return false;
        }
        resourceGeneration = generation;
        return true;
    }

    @Override
    public void record(RtTransientKind kind, int amount) {
        // Thread ownership is the first gate. A bad caller must not mutate even diagnostic
        // state that belongs to the render-thread writer before it has been rejected.
        if (!enterOwnerThread()) return;
        if (kind == null || amount < 0) {
            fail(RtTransientFailureCode.INVALID_AMOUNT, RtTransientFailureSite.AGGREGATE_COUNT);
            return;
        }
        if (amount == 0) return;
        if (!frameOpen) return; // Other SubmitNodeStorage instances are outside the world scope.
        int index = kind.ordinal();
        long next = currentCounts[index] + amount;
        int maximum = kind.maximumPerFrame();
        if (next > maximum) {
            addSaturated(overflowCounts, index, next - maximum);
            currentCounts[index] = maximum;
            fail(RtTransientFailureCode.BUDGET_OVERFLOW);
            return;
        }
        currentCounts[index] = next;
    }

    @Override
    public void recordParticle(
            boolean translucent,
            int spriteId,
            float x,
            float y,
            float z,
            float rotationX,
            float rotationY,
            float rotationZ,
            float rotationW,
            float scale,
            float u0,
            float u1,
            float v0,
            float v1,
            int argb,
            int packedLight
    ) {
        if (!enterOwnerThread() || !frameOpen) return;
        try {
            if (!particleQuads.add(
                    translucent, spriteId, x, y, z,
                    rotationX, rotationY, rotationZ, rotationW,
                    scale, u0, u1, v0, v1, argb, packedLight
            )) {
                addSaturated(overflowCounts, RtTransientKind.PARTICLE_QUAD.ordinal(), 1L);
                fail(RtTransientFailureCode.BUDGET_OVERFLOW);
                return;
            }
            currentCounts[RtTransientKind.PARTICLE_QUAD.ordinal()] = particleQuads.size();
            currentPayloadKindMask |= 1L << RtTransientKind.PARTICLE_QUAD.ordinal();
        } catch (IllegalArgumentException failure) {
            if (!particleInvalidReported) {
                particleInvalidReported = true;
                LOGGER.warn(
                        "MCVulkanRT G11 transient particle payload rejected: mask=0x{}, spriteId={}, packedLight=0x{}",
                        Integer.toHexString(particleQuads.lastInvalidMask()),
                        particleQuads.lastInvalidSpriteId(),
                        Integer.toHexString(particleQuads.lastInvalidPackedLight())
                );
            }
            fail(RtTransientFailureCode.INVALID_AMOUNT, RtTransientFailureSite.PARTICLE_QUAD);
        }
    }

    public RtParticleQuadSnapshot particleSnapshot(int index) {
        return particleQuads.snapshot(index);
    }

    RtParticleQuadBuffer particleBuffer() {
        return particleQuads;
    }

    @Override
    public void recordWeatherColumn(
            boolean snow, int x, int z, int bottomY, int topY,
            float uOffset, float vOffset, int packedLight, float intensity, int radius
    ) {
        if (!enterOwnerThread() || !frameOpen) return;
        try {
            if (!weatherColumns.add(
                    snow, x, z, bottomY, topY, uOffset, vOffset, packedLight, intensity, radius
            )) {
                addSaturated(overflowCounts, RtTransientKind.WEATHER_COLUMN.ordinal(), 1L);
                fail(RtTransientFailureCode.BUDGET_OVERFLOW);
                return;
            }
            currentCounts[RtTransientKind.WEATHER_COLUMN.ordinal()] = weatherColumns.size();
            currentPayloadKindMask |= 1L << RtTransientKind.WEATHER_COLUMN.ordinal();
        } catch (IllegalArgumentException failure) {
            fail(RtTransientFailureCode.INVALID_AMOUNT, RtTransientFailureSite.WEATHER_COLUMN);
        }
    }

    @Override
    public void recordWorldBorder(
            double minX, double maxX, double minZ, double maxZ,
            int tint, double alpha, double renderDistance, float depthFar, float textureOffset
    ) {
        if (!enterOwnerThread() || !frameOpen) return;
        if (worldBorderPresent) {
            addSaturated(overflowCounts, RtTransientKind.WORLD_BORDER.ordinal(), 1L);
            fail(RtTransientFailureCode.BUDGET_OVERFLOW);
            return;
        }
        try {
            // Constructor validation is factored into the cold record type as well, but the hot
            // owner stores primitives directly so a visible border does not allocate every frame.
            if (!Double.isFinite(minX) || !Double.isFinite(maxX)
                    || !Double.isFinite(minZ) || !Double.isFinite(maxZ)
                    || !Double.isFinite(alpha) || minX > maxX || minZ > maxZ
                    || !Double.isFinite(renderDistance) || renderDistance <= 0.0D
                    || !Float.isFinite(depthFar) || depthFar <= 0.0F
                    || !Float.isFinite(textureOffset)
                    || alpha <= 0.0D || alpha > 1.0D) {
                throw new IllegalArgumentException("invalid world-border payload");
            }
            worldBorderMinX = minX;
            worldBorderMaxX = maxX;
            worldBorderMinZ = minZ;
            worldBorderMaxZ = maxZ;
            worldBorderTint = tint;
            worldBorderAlpha = alpha;
            worldBorderRenderDistance = renderDistance;
            worldBorderDepthFar = depthFar;
            worldBorderTextureOffset = textureOffset;
            worldBorderPresent = true;
            currentCounts[RtTransientKind.WORLD_BORDER.ordinal()] = 1L;
            currentPayloadKindMask |= 1L << RtTransientKind.WORLD_BORDER.ordinal();
        } catch (IllegalArgumentException failure) {
            fail(RtTransientFailureCode.INVALID_AMOUNT, RtTransientFailureSite.WORLD_BORDER);
        }
    }

    public RtWeatherColumnSnapshot weatherSnapshot(int index) {
        return weatherColumns.snapshot(index);
    }

    RtWeatherColumnBuffer weatherBuffer() { return weatherColumns; }
    double frameCameraX() { return frameCameraX; }
    double frameCameraY() { return frameCameraY; }
    double frameCameraZ() { return frameCameraZ; }

    public RtWorldBorderSnapshot worldBorderSnapshot() {
        return worldBorderPresent ? new RtWorldBorderSnapshot(
                worldBorderMinX, worldBorderMaxX, worldBorderMinZ, worldBorderMaxZ,
                worldBorderTint, worldBorderAlpha, worldBorderRenderDistance,
                worldBorderDepthFar, worldBorderTextureOffset
        ) : null;
    }

    public RtFirePayloadSnapshot fireSnapshot(int index) { return fires.snapshot(index); }
    RtFirePayloadBuffer fireBuffer() { return fires; }
    public RtLeashPayloadSnapshot leashSnapshot(int index) { return leashes.snapshot(index); }
    RtLeashPayloadBuffer leashBuffer() { return leashes; }
    RtShadowPayloadBuffer shadowBuffer() { return shadows; }
    RtMovingBlockPayloadBuffer movingBlockBuffer() { return movingBlocks; }
    RtBlockBreakingPayloadBuffer blockBreakingBuffer() { return breakingBlocks; }
    public RtShadowPayloadSnapshot shadowSnapshot(int index) { return shadows.snapshot(index); }

    @Override
    public void recordFire(
            Matrix4fc transform, Matrix3fc normalTransform, Quaternionfc rotation,
            float width, float height, int packedLight
    ) {
        if (!enterOwnerThread() || !frameOpen) return;
        try {
            if (!fires.add(transform, normalTransform, rotation, width, height, packedLight)) {
                overflow(RtTransientKind.ENTITY_FIRE);
                return;
            }
            mappedCount(RtTransientKind.ENTITY_FIRE, fires.size());
        } catch (IllegalArgumentException failure) {
            fail(RtTransientFailureCode.INVALID_AMOUNT, RtTransientFailureSite.ENTITY_FIRE);
        }
    }

    @Override
    public void recordLeash(
            Matrix4fc transform,
            double offsetX, double offsetY, double offsetZ,
            double startX, double startY, double startZ,
            double endX, double endY, double endZ,
            int startBlockLight, int endBlockLight, int startSkyLight, int endSkyLight,
            boolean slack
    ) {
        if (!enterOwnerThread() || !frameOpen) return;
        try {
            if (!leashes.add(
                    transform, offsetX, offsetY, offsetZ, startX, startY, startZ,
                    endX, endY, endZ, startBlockLight, endBlockLight,
                    startSkyLight, endSkyLight, slack
            )) {
                overflow(RtTransientKind.ENTITY_LEASH);
                return;
            }
            mappedCount(RtTransientKind.ENTITY_LEASH, leashes.size());
        } catch (IllegalArgumentException failure) {
            fail(RtTransientFailureCode.INVALID_AMOUNT, RtTransientFailureSite.ENTITY_LEASH);
        }
    }

    @Override
    public void recordShadowPiece(
            Matrix4fc transform, float radius,
            float relativeX, float relativeY, float relativeZ,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ,
            float alpha
    ) {
        if (!enterOwnerThread() || !frameOpen) return;
        try {
            if (!shadows.add(
                    transform, radius, relativeX, relativeY, relativeZ,
                    minX, minY, minZ, maxX, maxY, maxZ, alpha
            )) {
                overflow(RtTransientKind.ENTITY_SHADOW);
                return;
            }
            mappedCount(RtTransientKind.ENTITY_SHADOW, shadows.size());
        } catch (IllegalArgumentException failure) {
            fail(RtTransientFailureCode.INVALID_AMOUNT, RtTransientFailureSite.ENTITY_SHADOW);
        }
    }

    @Override
    public boolean beginMovingBlock(
            RtMovingBlockOwnerKind ownerKind,
            long ownerKey,
            long blockPos,
            long seedPos,
            int blockStateId,
            Matrix4fc transform
    ) {
        if (!enterOwnerThread() || !frameOpen) return false;
        try {
            if (movingBlocks.begin(
                    ownerKind, ownerKey, blockPos, seedPos, blockStateId, transform
            )) return true;
            overflow(RtTransientKind.MOVING_BLOCK);
        } catch (IllegalArgumentException | IllegalStateException failure) {
            fail(RtTransientFailureCode.INVALID_AMOUNT, RtTransientFailureSite.MOVING_BLOCK);
        }
        return false;
    }

    /** Test/diagnostic convenience for an explicitly identity-transformed moving block. */
    public boolean beginMovingBlock(long blockPos, long seedPos, int blockStateId) {
        return beginMovingBlock(
                RtMovingBlockOwnerKind.BLOCK_ENTITY, blockPos,
                blockPos, seedPos, blockStateId, IDENTITY_TRANSFORM
        );
    }

    /** Test/diagnostic convenience for an explicitly transformed block-position owner. */
    public boolean beginMovingBlock(
            long blockPos, long seedPos, int blockStateId, Matrix4fc transform
    ) {
        return beginMovingBlock(
                RtMovingBlockOwnerKind.BLOCK_ENTITY, blockPos,
                blockPos, seedPos, blockStateId, transform
        );
    }

    @Override
    public boolean recordMovingBlockQuad(RtMovingBlockQuadScratch quad) {
        if (!enterOwnerThread() || !frameOpen) return false;
        try {
            boolean overflowedBefore = movingBlocks.openOverflowed();
            if (movingBlocks.addQuad(quad)) return true;
            if (!overflowedBefore) overflow(RtTransientKind.MOVING_BLOCK);
        } catch (IllegalArgumentException | IllegalStateException failure) {
            fail(RtTransientFailureCode.INVALID_AMOUNT, RtTransientFailureSite.MOVING_BLOCK);
        }
        return false;
    }

    @Override
    public void endMovingBlock(boolean commit) {
        if (!enterOwnerThread() || !frameOpen || !movingBlocks.open()) return;
        try {
            int countBefore = movingBlocks.size();
            if (movingBlocks.end(commit && !gateFailed)) {
                if (movingBlocks.size() != countBefore) {
                    mappedCount(RtTransientKind.MOVING_BLOCK, movingBlocks.size());
                }
            }
        } catch (IllegalStateException failure) {
            fail(RtTransientFailureCode.INVALID_AMOUNT, RtTransientFailureSite.MOVING_BLOCK);
        }
    }

    @Override
    public void recordBlockBreaking(
            long blockPos, long modelSeed, int blockStateId, int progress,
            float offsetX, float offsetY, float offsetZ
    ) {
        if (!enterOwnerThread() || !frameOpen) return;
        try {
            if (!breakingBlocks.add(
                    blockPos, modelSeed, blockStateId, progress, offsetX, offsetY, offsetZ
            )) {
                overflow(RtTransientKind.BLOCK_BREAKING);
                return;
            }
            mappedCount(RtTransientKind.BLOCK_BREAKING, breakingBlocks.size());
        } catch (IllegalArgumentException failure) {
            fail(RtTransientFailureCode.INVALID_AMOUNT, RtTransientFailureSite.BLOCK_BREAKING);
        }
    }

    /** Test/diagnostic convenience for a zero-offset model using the position as its seed. */
    public void recordBlockBreaking(long blockPos, int blockStateId, int progress) {
        recordBlockBreaking(blockPos, blockPos, blockStateId, progress, 0.0F, 0.0F, 0.0F);
    }

    @Override
    public void recordBlockOutlineEdge(
            Matrix4fc transform,
            double x0, double y0, double z0,
            double x1, double y1, double z1,
            int color, float width, RtOutlineRenderStyle style, boolean afterTerrain
    ) {
        if (!enterOwnerThread() || !frameOpen) return;
        try {
            if (!blockOutlineEdges.add(
                    transform, x0, y0, z0, x1, y1, z1, color, width, style, afterTerrain
            )) {
                overflow(RtTransientKind.BLOCK_OUTLINE);
                return;
            }
            mappedCount(RtTransientKind.BLOCK_OUTLINE, blockOutlineEdges.size());
        } catch (IllegalArgumentException failure) {
            fail(RtTransientFailureCode.INVALID_AMOUNT, RtTransientFailureSite.BLOCK_OUTLINE);
        }
    }

    @Override
    public void recordEntityOutline(int entityId, int color) {
        if (!enterOwnerThread() || !frameOpen) return;
        try {
            if (!entityOutlines.add(entityId, color)) {
                overflow(RtTransientKind.ENTITY_OUTLINE);
                return;
            }
            mappedCount(RtTransientKind.ENTITY_OUTLINE, entityOutlines.size());
        } catch (IllegalArgumentException failure) {
            fail(RtTransientFailureCode.INVALID_AMOUNT, RtTransientFailureSite.ENTITY_OUTLINE);
        }
    }

    @Override
    public boolean beginNameTag(
            Matrix4fc transform, Quaternionfc cameraOrientation,
            int entityId, double attachmentX, double attachmentY, double attachmentZ,
            int offset, boolean seeThrough, int packedLight, int backgroundColor
    ) {
        if (!enterOwnerThread() || !frameOpen) return false;
        try {
            if (!nameTags.beginTag(
                    transform, cameraOrientation, entityId,
                    attachmentX, attachmentY, attachmentZ,
                    offset, seeThrough, packedLight, backgroundColor
            )) {
                overflow(RtTransientKind.ENTITY_NAME_TAG);
                return false;
            }
            return true;
        } catch (IllegalArgumentException | IllegalStateException failure) {
            fail(RtTransientFailureCode.INVALID_AMOUNT, RtTransientFailureSite.ENTITY_NAME_TAG);
            return false;
        }
    }

    @Override
    public boolean recordNameTagGlyph(
            int codepoint, int textColor, int shadowColor, int fontHash, int styleFlags
    ) {
        if (!enterOwnerThread() || !frameOpen) return false;
        try {
            if (nameTags.addGlyph(codepoint, textColor, shadowColor, fontHash, styleFlags)) {
                return true;
            }
            overflow(RtTransientKind.ENTITY_NAME_TAG);
        } catch (IllegalArgumentException | IllegalStateException failure) {
            fail(RtTransientFailureCode.INVALID_AMOUNT, RtTransientFailureSite.ENTITY_NAME_TAG);
        }
        return false;
    }

    @Override
    public void endNameTag(boolean commit) {
        if (!enterOwnerThread() || !frameOpen || !nameTags.tagOpen()) return;
        if (commit && !gateFailed) {
            nameTags.endTag();
            mappedCount(RtTransientKind.ENTITY_NAME_TAG, nameTags.size());
        } else {
            nameTags.abortTag();
        }
    }

    @Override
    public boolean beginDebugGizmo(
            RtDebugGizmoPrimitiveKind kind,
            boolean opaque,
            boolean onTop,
            int color,
            float scalar,
            boolean leftAdjustmentPresent,
            double leftAdjustment,
            int vertexCount,
            int glyphCount
    ) {
        if (!enterOwnerThread() || !frameOpen) return false;
        try {
            if (debugGizmos.begin(
                    kind, opaque, onTop, color, scalar,
                    leftAdjustmentPresent, leftAdjustment, vertexCount, glyphCount
            )) return true;
            overflow(RtTransientKind.DEBUG_GIZMO);
        } catch (IllegalArgumentException | IllegalStateException failure) {
            fail(RtTransientFailureCode.INVALID_AMOUNT, RtTransientFailureSite.DEBUG_GIZMO);
        }
        return false;
    }

    @Override
    public boolean recordDebugGizmoVertex(double x, double y, double z) {
        if (!enterOwnerThread() || !frameOpen) return false;
        try {
            if (debugGizmos.addVertex(x, y, z)) return true;
            overflow(RtTransientKind.DEBUG_GIZMO);
        } catch (IllegalArgumentException | IllegalStateException failure) {
            fail(RtTransientFailureCode.INVALID_AMOUNT, RtTransientFailureSite.DEBUG_GIZMO);
        }
        return false;
    }

    @Override
    public boolean recordDebugGizmoCodepoint(int codepoint) {
        if (!enterOwnerThread() || !frameOpen) return false;
        try {
            if (debugGizmos.addCodepoint(codepoint)) return true;
            overflow(RtTransientKind.DEBUG_GIZMO);
        } catch (IllegalArgumentException | IllegalStateException failure) {
            fail(RtTransientFailureCode.INVALID_AMOUNT, RtTransientFailureSite.DEBUG_GIZMO);
        }
        return false;
    }

    @Override
    public void endDebugGizmo(boolean commit) {
        if (!enterOwnerThread() || !frameOpen || !debugGizmos.commandOpen()) return;
        if (debugGizmos.end(commit && !gateFailed)) {
            mappedCount(RtTransientKind.DEBUG_GIZMO, debugGizmos.size());
        } else if (commit && !gateFailed) {
            fail(RtTransientFailureCode.INVALID_AMOUNT, RtTransientFailureSite.DEBUG_GIZMO);
        }
    }

    public RtDebugGizmoSnapshot debugGizmoSnapshot(int index) {
        return debugGizmos.snapshot(index);
    }

    public RtMovingBlockPayloadSnapshot movingBlockSnapshot(int index) {
        return movingBlocks.snapshot(index);
    }

    public RtMovingBlockQuadSnapshot movingBlockQuadSnapshot(int index) {
        return movingBlocks.quadSnapshot(index);
    }

    public RtBlockBreakingPayloadSnapshot blockBreakingSnapshot(int index) {
        return breakingBlocks.snapshot(index);
    }

    public RtOutlineEdgeSnapshot blockOutlineSnapshot(int index) {
        return blockOutlineEdges.snapshot(index);
    }

    public RtEntityOutlineSnapshot entityOutlineSnapshot(int index) {
        return entityOutlines.snapshot(index);
    }

    public RtNameTagSnapshot nameTagSnapshot(int index) {
        return nameTags.snapshot(index);
    }

    public long currentPayloadBytes() {
        return particleQuads.payloadBytes() + weatherColumns.payloadBytes()
                + fires.payloadBytes() + leashes.payloadBytes() + shadows.payloadBytes()
                + movingBlocks.payloadBytes()
                + breakingBlocks.payloadBytes() + blockOutlineEdges.payloadBytes()
                + entityOutlines.payloadBytes()
                + nameTags.payloadBytes()
                + debugGizmos.payloadBytes()
                + (worldBorderPresent
                ? 6L * Double.BYTES + 2L * Float.BYTES + Integer.BYTES : 0L);
    }

    private void mappedCount(RtTransientKind kind, int count) {
        currentCounts[kind.ordinal()] = count;
        currentPayloadKindMask |= 1L << kind.ordinal();
    }

    private void overflow(RtTransientKind kind) {
        addSaturated(overflowCounts, kind.ordinal(), 1L);
        fail(RtTransientFailureCode.BUDGET_OVERFLOW);
    }

    @Override
    public void endFrame() {
        if (!enterOwnerThread() || !frameOpen) return;
        if (nameTags.tagOpen()) {
            nameTags.abortTag();
            fail(RtTransientFailureCode.REENTRANT_FRAME);
        }
        if (debugGizmos.commandOpen()) {
            debugGizmos.end(false);
            fail(RtTransientFailureCode.REENTRANT_FRAME);
        }
        if (movingBlocks.open()) {
            movingBlocks.end(false);
            fail(RtTransientFailureCode.REENTRANT_FRAME, RtTransientFailureSite.MOVING_BLOCK);
        }
        if (!currentTransition() || !levelActive) {
            abortOpenFrame();
            return;
        }
        if (environmentRevision <= 0L || environmentLevelEpoch != levelEpoch) {
            fail(RtTransientFailureCode.ENVIRONMENT_CAUSALITY, RtTransientFailureSite.FRAME_ENVIRONMENT);
            abortOpenFrame();
            return;
        }
        if (resourceGeneration <= 0L) {
            fail(
                    RtTransientFailureCode.ENVIRONMENT_CAUSALITY,
                    RtTransientFailureSite.FRAME_RESOURCE_GENERATION
            );
            abortOpenFrame();
            return;
        }
        for (int index = 0; index < currentCounts.length; index++) {
            addSaturated(totalCounts, index, currentCounts[index]);
        }
        publishedPayloadKindMask = currentPayloadKindMask;
        totalPayloadBytes = addSaturated(totalPayloadBytes, currentPayloadBytes());
        frameOpen = false;
        framesPublished = incrementSaturated(framesPublished);
    }

    public void abortFrame() {
        if (!enterOwnerThread() || !frameOpen) return;
        abortOpenFrame();
    }

    public RtTransientGateSnapshot snapshot() {
        long encodedFailure = firstFailure.get();
        return new RtTransientGateSnapshot(
                currentCounts, totalCounts, overflowCounts,
                framesStarted, framesPublished, framesAborted,
                transitionPendingSkips, inactiveLevelSkips, wrongThreadAccesses.get(),
                frameSequence, observedTransitionToken, appliedTransitionToken, levelEpoch,
                environmentRevision, environmentLevelEpoch, resourceGeneration,
                publishedPayloadKindMask, currentPayloadBytes(), totalPayloadBytes,
                decodeFailureCode(encodedFailure), decodeFailureSite(encodedFailure),
                levelActive, frameOpen, closed, gateFailed
        );
    }

    public void markExternalFailure() {
        fail(RtTransientFailureCode.EXTERNAL_FAILURE, RtTransientFailureSite.EXTERNAL_ADAPTER);
    }

    public void close() {
        if (!enterOwnerThread()) return;
        if (closed) return;
        abortOpenFrame();
        levelActive = false;
        closed = true;
    }

    /** Restricted cleanup for the JVM hook after Minecraft callbacks have stopped. */
    public void closeFromShutdownHook() {
        if (closed) return;
        abortOpenFrame();
        levelActive = false;
        closed = true;
    }

    private boolean currentTransition() {
        return observedTransitionToken != 0L && observedTransitionToken == appliedTransitionToken;
    }

    private boolean enterOwnerThread() {
        long current = Thread.currentThread().threadId();
        long owner = ownerThreadId.get();
        if (owner == UNBOUND_THREAD && ownerThreadId.compareAndSet(UNBOUND_THREAD, current)) return true;
        if (ownerThreadId.get() == current) return true;
        fail(RtTransientFailureCode.WRONG_THREAD, RtTransientFailureSite.OWNER_THREAD);
        incrementSaturated(wrongThreadAccesses);
        return false;
    }

    private void abortOpenFrame() {
        if (!frameOpen) return;
        nameTags.abortTag();
        if (debugGizmos.commandOpen()) debugGizmos.end(false);
        if (movingBlocks.open()) movingBlocks.end(false);
        frameOpen = false;
        framesAborted = incrementSaturated(framesAborted);
    }

    private void fail(RtTransientFailureCode code) {
        fail(code, RtTransientFailureSite.OWNER_CONTROL);
    }

    private void fail(RtTransientFailureCode code, RtTransientFailureSite site) {
        firstFailure.compareAndSet(0L, encodeFailure(code, site));
        // Publish the verdict after the atomic pair. A concurrent cold snapshot that observes
        // gateFailed=true can therefore never see NONE/NONE or a code/site pair from two failures.
        gateFailed = true;
    }

    private static RtTransientFailureCode decodeFailureCode(long encoded) {
        return FAILURE_CODES[(int) encoded];
    }

    private static RtTransientFailureSite decodeFailureSite(long encoded) {
        return FAILURE_SITES[(int) (encoded >>> Integer.SIZE)];
    }

    private static long encodeFailure(RtTransientFailureCode code, RtTransientFailureSite site) {
        return Integer.toUnsignedLong(code.ordinal())
                | Integer.toUnsignedLong(site.ordinal()) << Integer.SIZE;
    }

    private void addSaturated(long[] counters, int index, long amount) {
        long current = counters[index];
        if (amount > Long.MAX_VALUE - current) {
            counters[index] = Long.MAX_VALUE;
            fail(RtTransientFailureCode.COUNTER_EXHAUSTED);
            return;
        }
        counters[index] = current + amount;
    }

    private long addSaturated(long current, long amount) {
        if (amount > Long.MAX_VALUE - current) {
            fail(RtTransientFailureCode.COUNTER_EXHAUSTED);
            return Long.MAX_VALUE;
        }
        return current + amount;
    }

    private long incrementSaturated(long value) {
        if (value == Long.MAX_VALUE) {
            fail(RtTransientFailureCode.COUNTER_EXHAUSTED);
            return Long.MAX_VALUE;
        }
        return value + 1L;
    }

    private void incrementSaturated(AtomicLong counter) {
        while (true) {
            long value = counter.get();
            if (value == Long.MAX_VALUE) {
                fail(RtTransientFailureCode.COUNTER_EXHAUSTED);
                return;
            }
            if (counter.compareAndSet(value, value + 1L)) return;
        }
    }
}

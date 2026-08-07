package top.ceroxe.mcvulkanrt.integration.transientstate;

import java.util.function.IntFunction;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSpriteDefinition;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;

/** Atomic host preflight for the three kinds emitted through the frame-primitive API. */
final class RtTransientHostPreparation {
    private static final long BREAKING_BIT = 1L << RtTransientKind.BLOCK_BREAKING.ordinal();
    private static final long SHADOW_BIT = 1L << RtTransientKind.ENTITY_SHADOW.ordinal();
    private static final long MOVING_BLOCK_BIT = 1L << RtTransientKind.MOVING_BLOCK.ordinal();
    private static final long FRAME_PRIMITIVE_KIND_MASK =
            BREAKING_BIT | SHADOW_BIT | MOVING_BLOCK_BIT;

    private final RtTransientHostPreparationScratch scratch =
            new RtTransientHostPreparationScratch();
    private final RtTransientSpriteValidationCache spriteValidation =
            new RtTransientSpriteValidationCache();
    private RtTransientHostPreparationResult lastResult =
            RtTransientHostPreparationResult.READY;
    private long hostPreparedKindMask;
    private long framePrimitiveKindMask;
    private long failureKindMask;
    private RtTransientFailureSite failureSite = RtTransientFailureSite.NONE;
    private int preparedPayloads;
    private int preparedQuads;
    private int preparedVertices;
    private long preparedBytes;
    private long oracleFingerprint;
    private long attempts;
    private long successes;
    private long failures;

    RtTransientHostPreparationResult prepare(
            RtTransientFrameOwner owner,
            RtTransientGateSnapshot frame,
            RtAssetResourceGeneration resources,
            IntFunction<RtActorSpriteDefinition> spriteSource,
            long kindMask
    ) {
        attempts++;
        clearLastEvidence();
        if (owner == null || frame == null || spriteSource == null
                || kindMask == 0L || (kindMask & ~FRAME_PRIMITIVE_KIND_MASK) != 0L) {
            return fail(RtTransientHostPreparationResult.INVALID_FRAME,
                    kindMask, RtTransientFailureSite.AGGREGATE_COUNT);
        }
        if (resources == null || !resources.available()
                || resources.generation() != frame.resourceGeneration()) {
            return fail(RtTransientHostPreparationResult.STALE_GENERATION,
                    kindMask, RtTransientFailureSite.FRAME_RESOURCE_GENERATION);
        }
        scratch.reset(frame.resourceGeneration(), kindMask);
        spriteValidation.beginFrame();
        RtTransientHostPreparationResult result;
        if ((kindMask & BREAKING_BIT) != 0L) {
            result = RtBreakingHostValidator.validate(
                    owner.blockBreakingBuffer(), frame.currentCount(RtTransientKind.BLOCK_BREAKING),
                    resources, scratch
            );
            if (result != RtTransientHostPreparationResult.READY) {
                return fail(result, BREAKING_BIT, RtTransientFailureSite.BLOCK_BREAKING);
            }
        }
        if ((kindMask & SHADOW_BIT) != 0L) {
            result = RtShadowCpuOracle.validate(
                    owner.shadowBuffer(), frame.currentCount(RtTransientKind.ENTITY_SHADOW),
                    resources, scratch
            );
            if (result != RtTransientHostPreparationResult.READY) {
                return fail(result, SHADOW_BIT, RtTransientFailureSite.ENTITY_SHADOW);
            }
        }
        if ((kindMask & MOVING_BLOCK_BIT) != 0L) {
            result = RtMovingBlockHostValidator.validate(
                    owner.movingBlockBuffer(), frame.currentCount(RtTransientKind.MOVING_BLOCK),
                    frame.resourceGeneration(), resources, spriteSource, spriteValidation, scratch
            );
            if (result != RtTransientHostPreparationResult.READY) {
                return fail(result, MOVING_BLOCK_BIT, RtTransientFailureSite.MOVING_BLOCK);
            }
        }
        lastResult = RtTransientHostPreparationResult.READY;
        hostPreparedKindMask = kindMask;
        framePrimitiveKindMask = kindMask;
        preparedPayloads = scratch.payloads;
        preparedQuads = scratch.quads;
        preparedVertices = scratch.vertices;
        preparedBytes = scratch.bytes;
        oracleFingerprint = scratch.fingerprint;
        successes++;
        return lastResult;
    }

    RtTransientHostPreparationSnapshot snapshot() {
        return new RtTransientHostPreparationSnapshot(
                lastResult, hostPreparedKindMask, framePrimitiveKindMask, failureKindMask,
                failureSite, preparedPayloads, preparedQuads, preparedVertices,
                preparedBytes, retainedBytes(), oracleFingerprint, attempts, successes, failures
        );
    }

    static long framePrimitiveKindMask() {
        return FRAME_PRIMITIVE_KIND_MASK;
    }

    long failureKindMask() {
        return failureKindMask;
    }

    void beginFrameObservation() {
        lastResult = RtTransientHostPreparationResult.READY;
        clearLastEvidence();
    }

    long retainedBytes() {
        return spriteValidation.retainedBytes();
    }

    private RtTransientHostPreparationResult fail(
            RtTransientHostPreparationResult result,
            long kindMask,
            RtTransientFailureSite site
    ) {
        lastResult = result;
        failureKindMask = kindMask;
        failureSite = site;
        failures++;
        return result;
    }

    private void clearLastEvidence() {
        hostPreparedKindMask = 0L;
        framePrimitiveKindMask = 0L;
        failureKindMask = 0L;
        failureSite = RtTransientFailureSite.NONE;
        preparedPayloads = 0;
        preparedQuads = 0;
        preparedVertices = 0;
        preparedBytes = 0L;
        oracleFingerprint = 0L;
    }
}

package top.ceroxe.mcvulkanrt.integration.transientstate;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.util.function.IntFunction;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.joml.Matrix4f;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSpriteDefinition;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetTestResources;

/** Fault and CPU Oracle coverage for the complete API-neutral 0x31 transient boundary. */
public final class RtTransientHostPreparationSelfTest {
    private static final long GENERATION = 71L;
    private static final int SPRITE_ID = 7;
    private static final String ATLAS = "minecraft:textures/atlas/blocks.png";
    private static final String CONTENTS = "minecraft:block/oracle";
    private static final String SPRITE_KEY = ATLAS + '\0' + CONTENTS;
    private static final String SHADOW_KEY = "minecraft:textures/misc/shadow.png";
    private static final String BREAKING_0 = "minecraft:textures/block/destroy_stage_0.png";
    private static final String BREAKING_9 = "minecraft:textures/block/destroy_stage_9.png";
    private static final long FRAME_PRIMITIVE_MASK =
            1L << RtTransientKind.BLOCK_BREAKING.ordinal()
                    | 1L << RtTransientKind.ENTITY_SHADOW.ordinal()
                    | 1L << RtTransientKind.MOVING_BLOCK.ordinal();

    private RtTransientHostPreparationSelfTest() {
    }

    public static void main(String[] args) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        allKindsPrepareAtomicallyAndReconstructVanillaShadow();
        missingTextureFailsBeforeApiBlocker();
        staleGenerationFailsBeforeApiBlocker();
        invalidMovingBlockAndResolverFailureRollBackEvidence();
        emptyMovingBlockDoesNotManufactureAnOwner();
        spriteUvNormalizationOracle();
        hostPreparationHotPath();
        System.out.println("G12_TRANSIENT_HOST_PREPARATION_PASS");
    }

    private static void allKindsPrepareAtomicallyAndReconstructVanillaShadow() {
        RtAssetResourceGeneration resources = completeResources(GENERATION);
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = compiler(resources, id -> sprite(GENERATION, id))) {
            beginFrame(owner, GENERATION, 101L);
            owner.recordParticle(false, SPRITE_ID, 0.0F, 0.0F, 0.0F,
                    0.0F, 0.0F, 0.0F, 1.0F, 1.0F,
                    0.0F, 1.0F, 0.0F, 1.0F, 0xffff_ffff, 0x00f000f0);
            owner.recordBlockBreaking(BlockPos.asLong(1, 2, 3), stoneStateId(), 0);
            owner.recordBlockBreaking(BlockPos.asLong(4, 5, 6), stoneStateId(), 9);
            Matrix4f transform = new Matrix4f().translation(10.0F, 20.0F, 30.0F);
            owner.recordShadowPiece(
                    transform, 2.0F, 1.0F, 2.0F, 3.0F,
                    -1.0D, 0.25D, -2.0D, 2.0D, 1.0D, 4.0D, 0.5F
            );
            addMovingBlock(owner, validQuad(0x00f000f0), true);
            owner.recordBlockOutlineEdge(
                    new Matrix4f(), 0.0D, 0.0D, 0.0D,
                    1.0D, 0.0D, 0.0D, 0xff00ffff, 1.0F,
                    RtOutlineRenderStyle.STANDARD, false
            );
            owner.endFrame();

            check(compiler.publish(owner, owner.snapshot()),
                    "0.5.2 frame primitive mixed frame did not publish atomically");
            RtTransientSceneCompilerSnapshot compilerSnapshot = compiler.snapshot();
            RtTransientHostPreparationSnapshot host = compilerSnapshot.hostPreparation();
            check(compiler.lastStatus() == RtTransientSceneCompilerStatus.READY
                            && compiler.blockerKindMask() == 0L
                            && compiler.preparedDelta() != null
                            && compiler.preparedDelta().mappedKindMask()
                            == (FRAME_PRIMITIVE_MASK
                            | 1L << RtTransientKind.PARTICLE_QUAD.ordinal()),
                    "0.5.1 residency transaction did not remain atomic");
            check(host.lastResult() == RtTransientHostPreparationResult.READY
                            && host.hostPreparedKindMask() == FRAME_PRIMITIVE_MASK
                            && host.framePrimitiveKindMask() == FRAME_PRIMITIVE_MASK
                            && host.failureKindMask() == 0L
                            && host.preparedPayloads() == 4
                            && host.preparedQuads() == 2
                            && host.preparedVertices() == 8
                            && host.preparedBytes() == owner.blockBreakingBuffer().payloadBytes()
                            + owner.shadowBuffer().payloadBytes()
                            + owner.movingBlockBuffer().payloadBytes()
                            && host.retainedBytes() == 1L << 18
                            && host.oracleFingerprint() != 0L
                            && host.attempts() == 1L && host.successes() == 1L
                            && host.failures() == 0L,
                    "host preparation evidence diverged: " + host);
            check(compiler.acceptPrepared(101L),
                    "0.5.2 frame primitive residency was not accepted");
            RtFramePrimitivePublication publication = compiler.framePrimitivePublication(101L);
            check(publication != null && publication.batch().size() == 4,
                    "accepted frame primitive publication lost breaking/shadow/moving coverage");

            RtShadowPayloadBuffer shadow = owner.shadowBuffer();
            float localX = shadow.relativeX(0) + shadow.minX(0);
            float localY = shadow.relativeY(0) + shadow.minY(0);
            float localZ = shadow.relativeZ(0) + shadow.minZ(0);
            near(RtShadowCpuOracle.transformedX(shadow, 0, localX, localY, localZ),
                    10.0F, "shadow vertex x");
            near(RtShadowCpuOracle.transformedY(shadow, 0, localX, localY, localZ),
                    22.25F, "shadow vertex y");
            near(RtShadowCpuOracle.transformedZ(shadow, 0, localX, localY, localZ),
                    31.0F, "shadow vertex z");
            check(RtShadowCpuOracle.color(shadow, 0) == ARGB.white(0.5F),
                    "shadow alpha-to-color Oracle diverged");

            beginFrame(owner, GENERATION, 102L);
            owner.endFrame();
            check(compiler.publish(owner, owner.snapshot())
                            && compiler.lastStatus() == RtTransientSceneCompilerStatus.READY
                            && compiler.snapshot().hostPreparation().hostPreparedKindMask() == 0L
                            && compiler.acceptPrepared(102L)
                            && compiler.framePrimitivePublication(102L).batch().isEmpty(),
                    "empty frame retained stale host-preparation evidence");
        } finally {
            owner.close();
        }
    }

    private static void missingTextureFailsBeforeApiBlocker() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cubeWithTextureLogicalKeys(
                GENERATION, SPRITE_KEY, BREAKING_0, BREAKING_9
        );
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = compiler(resources, id -> sprite(GENERATION, id))) {
            beginFrame(owner, GENERATION, 201L);
            owner.recordShadowPiece(new Matrix4f(), 1.0F, 0.0F, 0.0F, 0.0F,
                    0.0D, 0.0D, 0.0D, 1.0D, 1.0D, 1.0D, 1.0F);
            owner.endFrame();
            check(!compiler.publish(owner, owner.snapshot())
                            && compiler.lastStatus() == RtTransientSceneCompilerStatus.BLOCKED_TEXTURE
                            && compiler.preparedDelta() == null,
                    "missing shadow texture was mislabeled as API capability");
            RtTransientHostPreparationSnapshot host = compiler.snapshot().hostPreparation();
            check(host.hostPreparedKindMask() == 0L && host.framePrimitiveKindMask() == 0L
                            && host.failureKindMask()
                            == 1L << RtTransientKind.ENTITY_SHADOW.ordinal()
                            && host.failureSite() == RtTransientFailureSite.ENTITY_SHADOW,
                    "missing texture retained partial host evidence: " + host);
        } finally {
            owner.close();
        }
    }

    private static void staleGenerationFailsBeforeApiBlocker() {
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = compiler(
                completeResources(GENERATION + 1L), id -> sprite(GENERATION, id)
        )) {
            beginFrame(owner, GENERATION, 301L);
            owner.recordBlockBreaking(BlockPos.asLong(1, 2, 3), stoneStateId(), 0);
            owner.endFrame();
            check(!compiler.publish(owner, owner.snapshot())
                            && compiler.lastStatus() == RtTransientSceneCompilerStatus.STALE_GENERATION
                            && compiler.preparedDelta() == null,
                    "stale resource generation was mislabeled as API capability");
            RtTransientHostPreparationSnapshot host = compiler.snapshot().hostPreparation();
            check(host.failureKindMask()
                            == 1L << RtTransientKind.BLOCK_BREAKING.ordinal()
                            && host.failureSite() == RtTransientFailureSite.FRAME_RESOURCE_GENERATION,
                    "stale generation failure lacked exact provenance: " + host);
        } finally {
            owner.close();
        }
    }

    private static void invalidMovingBlockAndResolverFailureRollBackEvidence() {
        RtAssetResourceGeneration resources = completeResources(GENERATION);
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = compiler(resources, id -> sprite(GENERATION, id))) {
            beginFrame(owner, GENERATION, 401L);
            addMovingBlock(owner, validQuad(1), true);
            owner.endFrame();
            check(!compiler.publish(owner, owner.snapshot())
                            && compiler.lastStatus() == RtTransientSceneCompilerStatus.INVALID_FRAME
                            && compiler.preparedDelta() == null,
                    "invalid packed light crossed the host boundary");
            RtTransientHostPreparationSnapshot invalid = compiler.snapshot().hostPreparation();
            check(invalid.hostPreparedKindMask() == 0L && invalid.framePrimitiveKindMask() == 0L
                            && invalid.failureKindMask()
                            == 1L << RtTransientKind.MOVING_BLOCK.ordinal(),
                    "invalid moving block retained partial evidence: " + invalid);
        } finally {
            owner.close();
        }

        RtTransientFrameOwner resolverOwner = activeOwner();
        try (RtTransientSceneCompiler compiler = compiler(resources, id -> {
            throw new IllegalStateException("injected sprite resolver failure");
        })) {
            beginFrame(resolverOwner, GENERATION, 402L);
            addMovingBlock(resolverOwner, validQuad(0x00f000f0), true);
            resolverOwner.endFrame();
            check(!compiler.publish(resolverOwner, resolverOwner.snapshot())
                            && compiler.lastStatus() == RtTransientSceneCompilerStatus.INVALID_FRAME
                            && compiler.preparedDelta() == null,
                    "sprite resolver exception escaped or published a partial transaction");
        } finally {
            resolverOwner.close();
        }
    }

    private static void emptyMovingBlockDoesNotManufactureAnOwner() {
        RtTransientFrameOwner owner = activeOwner();
        beginFrame(owner, GENERATION, 501L);
        check(owner.beginMovingBlock(
                BlockPos.asLong(1, 2, 3), BlockPos.asLong(4, 5, 6), stoneStateId()
        ), "empty moving-block transaction did not open");
        owner.endMovingBlock(true);
        owner.endFrame();
        check(owner.snapshot().currentCount(RtTransientKind.MOVING_BLOCK) == 0L
                        && (owner.snapshot().payloadKindMask()
                        & 1L << RtTransientKind.MOVING_BLOCK.ordinal()) == 0L,
                "zero-quad moving block manufactured visible ownership");
        owner.close();
    }

    private static void spriteUvNormalizationOracle() {
        near(MinecraftTransientRenderStateAdapter.localCoordinate(0.25F, 0.125F, 0.625F),
                0.25F, "sprite local u");
        near(MinecraftTransientRenderStateAdapter.localCoordinate(0.75F, 0.5F, 1.0F),
                0.5F, "sprite local v");
        boolean rejected = false;
        try {
            MinecraftTransientRenderStateAdapter.localCoordinate(0.0F, 1.0F, 1.0F);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "zero-area sprite UV domain was accepted");
    }

    private static void hostPreparationHotPath() {
        RtAssetResourceGeneration resources = completeResources(GENERATION);
        RtActorSpriteDefinition frozenSprite = sprite(GENERATION, SPRITE_ID);
        IntFunction<RtActorSpriteDefinition> sprites =
                id -> id == SPRITE_ID ? frozenSprite : null;
        RtTransientFrameOwner owner = activeOwner();
        beginFrame(owner, GENERATION, 601L);
        owner.recordBlockBreaking(BlockPos.asLong(1, 2, 3), stoneStateId(), 0);
        owner.recordShadowPiece(
                new Matrix4f(), 1.0F, 0.0F, 1.0F, 1.0F,
                0.0D, 0.0D, 0.0D, 1.0D, 1.0D, 1.0D, 0.5F
        );
        addMovingBlock(owner, validQuad(0x00f000f0), true);
        owner.endFrame();
        RtTransientGateSnapshot frame = owner.snapshot();
        RtTransientHostPreparation preparation = new RtTransientHostPreparation();
        for (int attempt = 0; attempt < 20_000; attempt++) {
            check(preparation.prepare(owner, frame, resources, sprites, FRAME_PRIMITIVE_MASK)
                            == RtTransientHostPreparationResult.READY,
                    "host preparation warmup failed");
        }

        ThreadMXBean allocation = allocationBean();
        long threadId = Thread.currentThread().threadId();
        long before = allocation == null ? 0L : allocation.getThreadAllocatedBytes(threadId);
        long started = System.nanoTime();
        int attempts = 200_000;
        for (int attempt = 0; attempt < attempts; attempt++) {
            check(preparation.prepare(owner, frame, resources, sprites, FRAME_PRIMITIVE_MASK)
                            == RtTransientHostPreparationResult.READY,
                    "host preparation performance attempt failed");
        }
        long elapsed = System.nanoTime() - started;
        long allocated = allocation == null ? 0L
                : allocation.getThreadAllocatedBytes(threadId) - before;
        long attemptsPerSecond = attempts * 1_000_000_000L / Math.max(1L, elapsed);
        check(attemptsPerSecond >= 250_000L,
                "host preparation throughput below gate: " + attemptsPerSecond);
        check(allocation == null || allocated / attempts == 0L,
                "host preparation allocated per attempt: " + allocated / attempts);
        RtTransientHostPreparationSnapshot snapshot = preparation.snapshot();
        check(snapshot.hostPreparedKindMask() == FRAME_PRIMITIVE_MASK
                        && snapshot.framePrimitiveKindMask() == FRAME_PRIMITIVE_MASK
                        && snapshot.failures() == 0L,
                "host preparation performance run lost evidence: " + snapshot);
        System.out.printf(
                "G12_TRANSIENT_HOST_PREPARATION_PERFORMANCE attemptsPerSecond=%d "
                        + "allocatedBytesPerAttempt=%d retainedBytes=%d%n",
                attemptsPerSecond, allocation == null ? -1L : allocated / attempts,
                snapshot.retainedBytes()
        );
        owner.close();
    }

    private static ThreadMXBean allocationBean() {
        java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        if (!(bean instanceof ThreadMXBean allocation)
                || !allocation.isThreadAllocatedMemorySupported()) return null;
        if (!allocation.isThreadAllocatedMemoryEnabled()) {
            allocation.setThreadAllocatedMemoryEnabled(true);
        }
        return allocation;
    }

    private static RtAssetResourceGeneration completeResources(long generation) {
        return RtAssetTestResources.cubeWithTextureLogicalKeys(
                generation, SPRITE_KEY, SHADOW_KEY, BREAKING_0, BREAKING_9
        );
    }

    private static RtTransientSceneCompiler compiler(
            RtAssetResourceGeneration resources,
            IntFunction<RtActorSpriteDefinition> sprites
    ) {
        return new RtTransientSceneCompiler(() -> resources, sprites);
    }

    private static RtActorSpriteDefinition sprite(long generation, int id) {
        return new RtActorSpriteDefinition(
                generation, id, ATLAS, CONTENTS, 16, 16, 1, false, 0
        );
    }

    private static RtTransientFrameOwner activeOwner() {
        RtTransientFrameOwner owner = new RtTransientFrameOwner();
        owner.observeLevelTransition(1L);
        owner.applyLevelTransition(1L, 1L, true);
        return owner;
    }

    private static void beginFrame(
            RtTransientFrameOwner owner,
            long generation,
            long revision
    ) {
        check(owner.beginFrame(), "transient frame did not open");
        owner.beginFramePayload(0.0D, 0.0D, 0.0D);
        check(owner.bindFrameResourceGeneration(generation)
                        && owner.bindFrameEnvironment(revision, 1L, 0.0D, 0.0D, 0.0D),
                "transient frame causality did not bind");
    }

    private static void addMovingBlock(
            RtTransientFrameOwner owner,
            RtMovingBlockQuadScratch quad,
            boolean commit
    ) {
        check(owner.beginMovingBlock(
                BlockPos.asLong(8, 9, 10), BlockPos.asLong(11, 12, 13), stoneStateId()
        ), "moving-block transaction did not open");
        check(owner.recordMovingBlockQuad(quad), "moving-block quad was rejected at capture");
        owner.endMovingBlock(commit);
    }

    private static RtMovingBlockQuadScratch validQuad(int packedLight) {
        RtMovingBlockQuadScratch quad = new RtMovingBlockQuadScratch();
        float[] positions = {
                0.0F, 0.0F, 0.0F, 0.0F, 1.0F, 0.0F,
                1.0F, 1.0F, 0.0F, 1.0F, 0.0F, 0.0F
        };
        float[] uvs = {0.0F, 0.0F, 0.0F, 1.0F, 1.0F, 1.0F, 1.0F, 0.0F};
        System.arraycopy(positions, 0, quad.positions, 0, positions.length);
        System.arraycopy(uvs, 0, quad.uvs, 0, uvs.length);
        quad.normal[2] = 1.0F;
        java.util.Arrays.fill(quad.colors, 0xffff_ffff);
        java.util.Arrays.fill(quad.lights, packedLight);
        quad.spriteId = SPRITE_ID;
        quad.layer = 0;
        quad.direction = 2;
        quad.overlay = 10 << 16;
        return quad;
    }

    private static int stoneStateId() {
        return Block.getId(Blocks.STONE.defaultBlockState());
    }

    private static void near(float actual, float expected, String field) {
        if (Math.abs(actual - expected) > 1.0E-5F) {
            throw new AssertionError(field + " expected=" + expected + " actual=" + actual);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

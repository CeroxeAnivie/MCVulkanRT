package top.ceroxe.mcvulkanrt.integration.transientstate;

import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.joml.Matrix4fc;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSpriteDefinition;

/** Shared deterministic inputs for the frame-primitive Oracle and transaction gates. */
final class RtFramePrimitiveTestFixtures {
    static final long GENERATION = 83L;
    static final int SPRITE_A = 7;
    static final int SPRITE_B = 8;
    static final String ATLAS = "minecraft:textures/atlas/blocks.png";
    static final String CONTENTS_A = "minecraft:block/frame_primitive_a";
    static final String CONTENTS_B = "minecraft:block/frame_primitive_b";
    static final String SPRITE_KEY_A = ATLAS + '\0' + CONTENTS_A;
    static final String SPRITE_KEY_B = ATLAS + '\0' + CONTENTS_B;
    static final String SHADOW_KEY = "minecraft:textures/misc/shadow.png";
    static final String BREAKING_0 = "minecraft:textures/block/destroy_stage_0.png";
    static final String BREAKING_9 = "minecraft:textures/block/destroy_stage_9.png";

    private RtFramePrimitiveTestFixtures() {
    }

    static RtTransientFrameOwner activeOwner() {
        RtTransientFrameOwner owner = new RtTransientFrameOwner();
        owner.observeLevelTransition(1L);
        owner.applyLevelTransition(1L, 1L, true);
        return owner;
    }

    static void beginFrame(RtTransientFrameOwner owner, long generation, long revision) {
        beginFrame(owner, generation, revision, 0.0D, 0.0D, 0.0D);
    }

    static void beginFrame(
            RtTransientFrameOwner owner,
            long generation,
            long revision,
            double cameraX,
            double cameraY,
            double cameraZ
    ) {
        check(owner.beginFrame(), "transient frame did not open");
        owner.beginFramePayload(cameraX, cameraY, cameraZ);
        check(owner.bindFrameResourceGeneration(generation)
                        && owner.bindFrameEnvironment(
                        revision, 1L, cameraX, cameraY, cameraZ
                ), "transient frame causality did not bind");
    }

    static void addMovingBlock(
            RtTransientFrameOwner owner,
            long blockPosition,
            long seedPosition,
            Matrix4fc transform,
            int spriteId
    ) {
        addMovingBlock(
                owner, RtMovingBlockOwnerKind.BLOCK_ENTITY, blockPosition,
                blockPosition, seedPosition, transform, spriteId
        );
    }

    static void addMovingBlock(
            RtTransientFrameOwner owner,
            RtMovingBlockOwnerKind ownerKind,
            long ownerKey,
            long blockPosition,
            long seedPosition,
            Matrix4fc transform,
            int spriteId
    ) {
        check(owner.beginMovingBlock(
                        ownerKind, ownerKey, blockPosition, seedPosition,
                        stoneStateId(), transform
                ),
                "moving-block transaction did not open");
        check(owner.recordMovingBlockQuad(quad(spriteId)),
                "moving-block quad was rejected");
        owner.endMovingBlock(true);
    }

    static RtMovingBlockQuadScratch quad(int spriteId) {
        RtMovingBlockQuadScratch quad = new RtMovingBlockQuadScratch();
        float[] positions = {
                0.0F, 0.0F, 0.0F,
                0.0F, 1.0F, 0.0F,
                1.0F, 1.0F, 0.0F,
                1.0F, 0.0F, 0.0F
        };
        float[] uvs = {0.0F, 0.0F, 0.0F, 1.0F, 1.0F, 1.0F, 1.0F, 0.0F};
        System.arraycopy(positions, 0, quad.positions, 0, positions.length);
        System.arraycopy(uvs, 0, quad.uvs, 0, uvs.length);
        quad.normal[2] = 1.0F;
        Arrays.fill(quad.colors, 0x80402010);
        Arrays.fill(quad.lights, 0x00e00070);
        quad.spriteId = spriteId;
        quad.layer = 0;
        quad.direction = 2;
        quad.overlay = 10 << 16;
        return quad;
    }

    static RtActorSpriteDefinition sprite(long generation, int spriteId) {
        String contents = spriteId == SPRITE_A ? CONTENTS_A : CONTENTS_B;
        return new RtActorSpriteDefinition(
                generation, spriteId, ATLAS, contents, 16, 16, 1, false, 0
        );
    }

    static int stoneStateId() {
        return Block.getId(Blocks.STONE.defaultBlockState());
    }

    static long position(int x, int y, int z) {
        return BlockPos.asLong(x, y, z);
    }

    static void near(float actual, float expected, String field) {
        if (Math.abs(actual - expected) > 1.0E-5F) {
            throw new AssertionError(field + " expected=" + expected + " actual=" + actual);
        }
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

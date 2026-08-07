package top.ceroxe.mcvulkanrt.integration.transientstate;

import java.util.function.IntFunction;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSpriteDefinition;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;

/** Validates contiguous final-quad ownership without allocating per-quad snapshots. */
final class RtMovingBlockHostValidator {
    private static final int LAYER_COUNT = ChunkSectionLayer.values().length;

    private RtMovingBlockHostValidator() {
    }

    static RtTransientHostPreparationResult validate(
            RtMovingBlockPayloadBuffer source,
            long expectedCount,
            long resourceGeneration,
            RtAssetResourceGeneration resources,
            IntFunction<RtActorSpriteDefinition> spriteSource,
            RtTransientSpriteValidationCache spriteValidation,
            RtTransientHostPreparationScratch scratch
    ) {
        int blockCount = source.size();
        int quadCount = source.quadSize();
        if (blockCount <= 0 || quadCount <= 0 || expectedCount != blockCount || source.open()) {
            return RtTransientHostPreparationResult.INVALID_FRAME;
        }
        int expectedFirstQuad = 0;
        for (int block = 0; block < blockCount; block++) {
            int firstQuad = source.firstQuad(block);
            int count = source.quadCount(block);
            int stateId = source.blockStateId(block);
            if (firstQuad != expectedFirstQuad || count <= 0
                    || !resources.containsBlockState(stateId)
                    || count > quadCount - firstQuad) {
                return RtTransientHostPreparationResult.INVALID_FRAME;
            }
            scratch.mix(source.ownerKind(block).ordinal());
            scratch.mix(source.ownerKey(block));
            scratch.mix(source.blockPosition(block));
            scratch.mix(source.seedPosition(block));
            scratch.mix(stateId);
            scratch.mix(firstQuad);
            scratch.mix(count);
            expectedFirstQuad += count;
        }
        if (expectedFirstQuad != quadCount) {
            return RtTransientHostPreparationResult.INVALID_FRAME;
        }
        for (int quad = 0; quad < quadCount; quad++) {
            int spriteId = source.spriteId(quad);
            if (!spriteValidation.contains(spriteId)) {
                RtActorSpriteDefinition sprite;
                try {
                    sprite = spriteSource.apply(spriteId);
                } catch (RuntimeException sourceFailure) {
                    return RtTransientHostPreparationResult.INVALID_FRAME;
                }
                if (sprite == null || sprite.spriteId() != spriteId
                        || sprite.resourceGeneration() != resourceGeneration) {
                    return RtTransientHostPreparationResult.STALE_GENERATION;
                }
                var texture = resources.textureByLogicalKey(sprite.logicalTextureKey());
                if (texture == null) return RtTransientHostPreparationResult.BLOCKED_TEXTURE;
                if (!spriteValidation.add(spriteId)) {
                    return RtTransientHostPreparationResult.INVALID_FRAME;
                }
                scratch.mix(sprite.logicalTextureKey().hashCode());
                scratch.mix(texture.id());
            }
            if (!validIdentityAndPackedState(source, quad)) {
                return RtTransientHostPreparationResult.INVALID_FRAME;
            }
            for (int component = 0; component < 12; component++) {
                float value = source.position(quad, component);
                if (!Float.isFinite(value)) return RtTransientHostPreparationResult.INVALID_FRAME;
                scratch.mix(value);
            }
            float normalLengthSquared = 0.0F;
            for (int component = 0; component < 3; component++) {
                float value = source.normal(quad, component);
                if (!Float.isFinite(value)) return RtTransientHostPreparationResult.INVALID_FRAME;
                normalLengthSquared += value * value;
                scratch.mix(value);
            }
            if (!Float.isFinite(normalLengthSquared) || normalLengthSquared < 1.0E-12F) {
                return RtTransientHostPreparationResult.INVALID_FRAME;
            }
            for (int component = 0; component < 8; component++) {
                float value = source.uv(quad, component);
                if (!Float.isFinite(value)) return RtTransientHostPreparationResult.INVALID_FRAME;
                scratch.mix(value);
            }
            scratch.mix(spriteId);
            scratch.mix(source.layer(quad));
            scratch.mix(source.direction(quad));
            scratch.mix(source.overlay(quad));
            for (int vertex = 0; vertex < 4; vertex++) {
                scratch.mix(source.color(quad, vertex));
                scratch.mix(source.light(quad, vertex));
            }
        }
        scratch.addPayloads(blockCount);
        scratch.addQuads(quadCount);
        scratch.addVertices(Math.multiplyExact(quadCount, 4));
        scratch.addBytes(source.payloadBytes());
        return RtTransientHostPreparationResult.READY;
    }

    private static boolean validIdentityAndPackedState(RtMovingBlockPayloadBuffer source, int quad) {
        if (source.spriteId(quad) < 0 || source.layer(quad) < 0
                || source.layer(quad) >= LAYER_COUNT || source.direction(quad) < 0
                || source.direction(quad) >= 6 || !validOverlay(source.overlay(quad))) {
            return false;
        }
        for (int vertex = 0; vertex < 4; vertex++) {
            if (!validPackedLight(source.light(quad, vertex))) return false;
        }
        return true;
    }

    private static boolean validPackedLight(int value) {
        int block = value >>> 4 & 0x0f;
        int sky = value >>> 20 & 0x0f;
        return value == (block << 4 | sky << 20);
    }

    private static boolean validOverlay(int value) {
        int u = value & 0xffff;
        int v = value >>> 16;
        return u <= 15 && v <= 15 && value == (u | v << 16);
    }
}

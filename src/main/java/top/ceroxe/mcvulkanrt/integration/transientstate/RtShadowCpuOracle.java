package top.ceroxe.mcvulkanrt.integration.transientstate;

import net.minecraft.util.ARGB;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;
import top.ceroxe.rt.renderer.api.TextureAsset;

/** Reconstructs the four exact vertices emitted by vanilla's ShadowFeatureRenderer. */
final class RtShadowCpuOracle {
    private static final int NO_OVERLAY = 10 << 16;
    private static final int FULL_BRIGHT = 0x00f000f0;

    private RtShadowCpuOracle() {
    }

    static RtTransientHostPreparationResult validate(
            RtShadowPayloadBuffer source,
            long expectedCount,
            RtAssetResourceGeneration resources,
            RtTransientHostPreparationScratch scratch
    ) {
        int count = source.size();
        if (count <= 0 || expectedCount != count) {
            return RtTransientHostPreparationResult.INVALID_FRAME;
        }
        TextureAsset texture = resources.entityShadowTexture();
        if (texture == null) {
            return RtTransientHostPreparationResult.BLOCKED_TEXTURE;
        }
        scratch.mix(texture.id());
        for (int shadow = 0; shadow < count; shadow++) {
            float x0 = source.relativeX(shadow) + source.minX(shadow);
            float x1 = source.relativeX(shadow) + source.maxX(shadow);
            float y = source.relativeY(shadow) + source.minY(shadow);
            float z0 = source.relativeZ(shadow) + source.minZ(shadow);
            float z1 = source.relativeZ(shadow) + source.maxZ(shadow);
            float radius = source.radius(shadow);
            float u0 = -x0 / (2.0F * radius) + 0.5F;
            float u1 = -x1 / (2.0F * radius) + 0.5F;
            float v0 = -z0 / (2.0F * radius) + 0.5F;
            float v1 = -z1 / (2.0F * radius) + 0.5F;
            int color = ARGB.white(source.alpha(shadow));
            if (!Float.isFinite(x0) || !Float.isFinite(x1) || !Float.isFinite(y)
                    || !Float.isFinite(z0) || !Float.isFinite(z1)
                    || !Float.isFinite(u0) || !Float.isFinite(u1)
                    || !Float.isFinite(v0) || !Float.isFinite(v1)) {
                return RtTransientHostPreparationResult.INVALID_FRAME;
            }
            if (!appendVertex(source, shadow, x0, y, z0, u0, v0, color, scratch)
                    || !appendVertex(source, shadow, x0, y, z1, u0, v1, color, scratch)
                    || !appendVertex(source, shadow, x1, y, z1, u1, v1, color, scratch)
                    || !appendVertex(source, shadow, x1, y, z0, u1, v0, color, scratch)) {
                return RtTransientHostPreparationResult.INVALID_FRAME;
            }
        }
        scratch.addPayloads(count);
        scratch.addQuads(count);
        scratch.addVertices(Math.multiplyExact(count, 4));
        scratch.addBytes(source.payloadBytes());
        return RtTransientHostPreparationResult.READY;
    }

    static float transformedX(RtShadowPayloadBuffer source, int index, float x, float y, float z) {
        return source.transform(index, 0) * x + source.transform(index, 4) * y
                + source.transform(index, 8) * z + source.transform(index, 12);
    }

    static float transformedY(RtShadowPayloadBuffer source, int index, float x, float y, float z) {
        return source.transform(index, 1) * x + source.transform(index, 5) * y
                + source.transform(index, 9) * z + source.transform(index, 13);
    }

    static float transformedZ(RtShadowPayloadBuffer source, int index, float x, float y, float z) {
        return source.transform(index, 2) * x + source.transform(index, 6) * y
                + source.transform(index, 10) * z + source.transform(index, 14);
    }

    static int color(RtShadowPayloadBuffer source, int index) {
        return ARGB.white(source.alpha(index));
    }

    private static boolean appendVertex(
            RtShadowPayloadBuffer source,
            int shadow,
            float x,
            float y,
            float z,
            float u,
            float v,
            int color,
            RtTransientHostPreparationScratch scratch
    ) {
        float worldX = transformedX(source, shadow, x, y, z);
        float worldY = transformedY(source, shadow, x, y, z);
        float worldZ = transformedZ(source, shadow, x, y, z);
        if (!Float.isFinite(worldX) || !Float.isFinite(worldY) || !Float.isFinite(worldZ)) {
            return false;
        }
        scratch.mix(worldX);
        scratch.mix(worldY);
        scratch.mix(worldZ);
        scratch.mix(u);
        scratch.mix(v);
        scratch.mix(color);
        scratch.mix(NO_OVERLAY);
        scratch.mix(FULL_BRIGHT);
        scratch.mix(0.0F);
        scratch.mix(1.0F);
        scratch.mix(0.0F);
        return true;
    }
}

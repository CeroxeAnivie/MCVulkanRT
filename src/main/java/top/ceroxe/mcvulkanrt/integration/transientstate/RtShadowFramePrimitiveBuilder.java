package top.ceroxe.mcvulkanrt.integration.transientstate;

import top.ceroxe.rt.renderer.api.AffineTransform;
import top.ceroxe.rt.renderer.api.InstanceRenderState;
import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.PrimitiveInstance;
import top.ceroxe.rt.renderer.api.UvTransform;

/** Canonical quad mapping for vanilla entity-shadow pieces; geometry never changes per frame. */
final class RtShadowFramePrimitiveBuilder {
    MeshAsset mesh(long meshId, long materialId) {
        return new RtFramePrimitiveGeometry(
                new float[]{0, 0, 0, 0, 0, 1, 1, 0, 1, 1, 0, 0},
                new float[]{0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0},
                new float[]{0, 0, 0, 1, 1, 1, 1, 0},
                new float[]{240, 240, 240, 240, 240, 240, 240, 240},
                new int[]{-1, -1, -1, -1},
                new int[]{0, 1, 2, 2, 3, 0},
                new long[]{materialId, materialId}
        ).build(meshId);
    }

    PrimitiveInstance primitive(
            RtShadowPayloadBuffer source,
            int index,
            long meshId,
            double cameraX,
            double cameraY,
            double cameraZ
    ) {
        float x0 = source.relativeX(index) + source.minX(index);
        float x1 = source.relativeX(index) + source.maxX(index);
        float y = source.relativeY(index) + source.minY(index);
        float z0 = source.relativeZ(index) + source.minZ(index);
        float z1 = source.relativeZ(index) + source.maxZ(index);
        float width = x1 - x0;
        float depth = z1 - z0;
        if (!(width > 0.0F) || !(depth > 0.0F)) return null;

        float radius = source.radius(index);
        float u0 = -x0 / (2.0F * radius) + 0.5F;
        float u1 = -x1 / (2.0F * radius) + 0.5F;
        float v0 = -z0 / (2.0F * radius) + 0.5F;
        float v1 = -z1 / (2.0F * radius) + 0.5F;
        InstanceRenderState renderState = InstanceRenderState.builder()
                .uvTransform(UvTransform.scaleAndOffset(u1 - u0, v1 - v0, u0, v0))
                .surfaceMask(0)
                .overlayReceiverMask(-1)
                .build();
        return PrimitiveInstance.builder(meshId)
                .transform(instanceTransform(
                        source, index, x0, y, z0, width, depth, cameraX, cameraY, cameraZ
                ))
                .castsShadow(false)
                .surfaceVisibility(source.alpha(index))
                .renderState(renderState)
                .build();
    }

    private static AffineTransform instanceTransform(
            RtShadowPayloadBuffer source,
            int index,
            float x,
            float y,
            float z,
            float width,
            float depth,
            double cameraX,
            double cameraY,
            double cameraZ
    ) {
        float tx = RtShadowCpuOracle.transformedX(source, index, x, y, z)
                + checkedFloat(cameraX);
        float ty = RtShadowCpuOracle.transformedY(source, index, x, y, z)
                + checkedFloat(cameraY);
        float tz = RtShadowCpuOracle.transformedZ(source, index, x, y, z)
                + checkedFloat(cameraZ);
        return new AffineTransform(new float[]{
                source.transform(index, 0) * width, source.transform(index, 4),
                source.transform(index, 8) * depth, tx,
                source.transform(index, 1) * width, source.transform(index, 5),
                source.transform(index, 9) * depth, ty,
                source.transform(index, 2) * width, source.transform(index, 6),
                source.transform(index, 10) * depth, tz
        });
    }

    private static float checkedFloat(double value) {
        float result = (float) value;
        if (!Float.isFinite(result)) throw new IllegalArgumentException("camera position overflow");
        return result;
    }
}

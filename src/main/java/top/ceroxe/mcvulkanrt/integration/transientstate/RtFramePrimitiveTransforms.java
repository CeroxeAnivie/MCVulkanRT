package top.ceroxe.mcvulkanrt.integration.transientstate;

import top.ceroxe.rt.renderer.api.AffineTransform;

/** Exact JOML-column-major to API-row-major affine conversion with camera-origin recovery. */
final class RtFramePrimitiveTransforms {
    private RtFramePrimitiveTransforms() {
    }

    static AffineTransform movingBlock(
            RtMovingBlockPayloadBuffer source,
            int index,
            double cameraX,
            double cameraY,
            double cameraZ
    ) {
        return new AffineTransform(new float[]{
                source.transform(index, 0), source.transform(index, 4),
                source.transform(index, 8), addCamera(source.transform(index, 12), cameraX),
                source.transform(index, 1), source.transform(index, 5),
                source.transform(index, 9), addCamera(source.transform(index, 13), cameraY),
                source.transform(index, 2), source.transform(index, 6),
                source.transform(index, 10), addCamera(source.transform(index, 14), cameraZ)
        });
    }

    static AffineTransform translation(float x, float y, float z) {
        return new AffineTransform(new float[]{
                1, 0, 0, x,
                0, 1, 0, y,
                0, 0, 1, z
        });
    }

    private static float addCamera(float value, double camera) {
        float result = (float) (value + camera);
        if (!Float.isFinite(result)) throw new IllegalArgumentException("world transform overflow");
        return result;
    }
}

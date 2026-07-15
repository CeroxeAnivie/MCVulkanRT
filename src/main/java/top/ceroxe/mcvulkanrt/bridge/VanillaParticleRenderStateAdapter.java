package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.Camera;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.world.phys.Vec3;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;

import java.util.Objects;

/** Converts vanilla's culled quad-particle stream into bounded RT billboard facts. */
public final class VanillaParticleRenderStateAdapter {
    private static final long PARTICLE_ID_NAMESPACE = 0x4000_0000_0000_0000L;
    private static final ThreadLocal<CaptureContext> CAPTURE = new ThreadLocal<>();

    private VanillaParticleRenderStateAdapter() {
    }

    public static void begin(Camera camera) {
        Objects.requireNonNull(camera, "camera");
        Vec3 position = camera.position();
        begin(position.x(), position.y(), position.z());
    }

    static void begin(double cameraX, double cameraY, double cameraZ) {
        if (!Double.isFinite(cameraX) || !Double.isFinite(cameraY) || !Double.isFinite(cameraZ)) {
            throw new IllegalArgumentException("particle camera position must be finite");
        }
        CAPTURE.set(new CaptureContext(cameraX, cameraY, cameraZ));
    }

    public static DynamicRenderScene.BillboardParticle particle(
            SingleQuadParticle.Layer layer,
            float relativeX,
            float relativeY,
            float relativeZ,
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
            int lightCoords
    ) {
        CaptureContext context = CAPTURE.get();
        if (context == null || layer == null
                || !finite(relativeX, relativeY, relativeZ, scale, rotationX, rotationY, rotationZ, rotationW)) {
            return null;
        }
        if (scale <= 0.0F || ((argb >>> 24) & 0xFF) == 0) {
            return null;
        }
        long id = PARTICLE_ID_NAMESPACE | context.nextParticleIndex++;
        return new DynamicRenderScene.BillboardParticle(
                id,
                layer.translucent()
                        ? DynamicRenderScene.ParticleKind.TRANSLUCENT_BILLBOARD
                        : DynamicRenderScene.ParticleKind.OPAQUE_BILLBOARD,
                context.cameraX + relativeX,
                context.cameraY + relativeY,
                context.cameraZ + relativeZ,
                scale * 2.0F,
                argbToRgba8(argb),
                textureKey(layer, u0, u1, v0, v1),
                lightCoords,
                0.0F,
                rotationX,
                rotationY,
                rotationZ,
                rotationW,
                u0,
                u1,
                v0,
                v1,
                ((argb >>> 24) & 0xFF) / 255.0F
        );
    }

    /** Retains the test-facing legacy call shape while supplying vanilla's identity billboard rotation. */
    public static DynamicRenderScene.BillboardParticle particle(
            SingleQuadParticle.Layer layer,
            float relativeX,
            float relativeY,
            float relativeZ,
            float scale,
            float u0,
            float u1,
            float v0,
            float v1,
            int argb,
            int lightCoords
    ) {
        return particle(
                layer,
                relativeX,
                relativeY,
                relativeZ,
                0.0F,
                0.0F,
                0.0F,
                1.0F,
                scale,
                u0,
                u1,
                v0,
                v1,
                argb,
                lightCoords
        );
    }

    public static void end() {
        CAPTURE.remove();
    }

    private static int textureKey(SingleQuadParticle.Layer layer, float u0, float u1, float v0, float v1) {
        int hash = layer.textureAtlasLocation().hashCode();
        hash = 31 * hash + Float.floatToRawIntBits(u0);
        hash = 31 * hash + Float.floatToRawIntBits(u1);
        hash = 31 * hash + Float.floatToRawIntBits(v0);
        return 31 * hash + Float.floatToRawIntBits(v1);
    }

    private static int argbToRgba8(int argb) {
        int alpha = (argb >>> 24) & 0xFF;
        int red = (argb >>> 16) & 0xFF;
        int green = (argb >>> 8) & 0xFF;
        int blue = argb & 0xFF;
        return red | (green << 8) | (blue << 16) | (alpha << 24);
    }

    private static boolean finite(float... values) {
        for (float value : values) {
            if (!Float.isFinite(value)) {
                return false;
            }
        }
        return true;
    }

    private static final class CaptureContext {
        private final double cameraX;
        private final double cameraY;
        private final double cameraZ;
        private long nextParticleIndex;

        private CaptureContext(double cameraX, double cameraY, double cameraZ) {
            this.cameraX = cameraX;
            this.cameraY = cameraY;
            this.cameraZ = cameraZ;
        }
    }
}

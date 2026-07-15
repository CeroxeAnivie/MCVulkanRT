package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.Camera;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.world.phys.Vec3;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;

import java.util.Objects;

/** Converts vanilla's culled quad-particle stream into bounded RT billboard facts. */
public final class VanillaParticleRenderStateAdapter {
    private static final long PARTICLE_ID_NAMESPACE = 0x4000_0000_0000_0000L;
    private static final ThreadLocal<CaptureContext> CAPTURE = new ThreadLocal<>();
    private static final ThreadLocal<ParticleMetadata> PARTICLE = new ThreadLocal<>();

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

    public static void beginParticle(TextureAtlasSprite sprite, float ageFraction, float lifecycleAlpha) {
        PARTICLE.set(new ParticleMetadata(sprite, clamp01(ageFraction), clamp01(lifecycleAlpha)));
    }

    public static void endParticle() {
        PARTICLE.remove();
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
        ParticleMetadata metadata = PARTICLE.get();
        PARTICLE.remove();
        int textureId;
        float resolvedU0 = u0;
        float resolvedU1 = u1;
        float resolvedV0 = v0;
        float resolvedV1 = v1;
        float ageFraction = 0.0F;
        float lifecycleAlpha = ((argb >>> 24) & 0xFF) / 255.0F;
        if (metadata != null && metadata.sprite() != null) {
            TextureAtlasSprite sprite = metadata.sprite();
            textureId = VanillaMaterialExtractor.registerDynamicTexture(sprite).textureId();
            resolvedU0 = normalize(u0, sprite.getU0(), sprite.getU1());
            resolvedU1 = normalize(u1, sprite.getU0(), sprite.getU1());
            resolvedV0 = normalize(v0, sprite.getV0(), sprite.getV1());
            resolvedV1 = normalize(v1, sprite.getV0(), sprite.getV1());
            ageFraction = metadata.ageFraction();
            lifecycleAlpha = metadata.lifecycleAlpha();
        } else {
            textureId = RtTextureCatalog.MISSING_TEXTURE_ID;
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
                textureId,
                lightCoords,
                ageFraction,
                rotationX,
                rotationY,
                rotationZ,
                rotationW,
                resolvedU0,
                resolvedU1,
                resolvedV0,
                resolvedV1,
                lifecycleAlpha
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

    private static float normalize(float value, float minimum, float maximum) {
        float span = maximum - minimum;
        return span == 0.0F ? 0.0F : clamp01((value - minimum) / span);
    }

    private static float clamp01(float value) {
        return Math.max(0.0F, Math.min(1.0F, value));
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

    private record ParticleMetadata(TextureAtlasSprite sprite, float ageFraction, float lifecycleAlpha) { }
}

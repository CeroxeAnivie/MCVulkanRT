package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.particle.SingleQuadParticle;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;

public final class VanillaParticleRenderStateAdapterSelfTest {
    private VanillaParticleRenderStateAdapterSelfTest() {
    }

    public static void main(String[] args) {
        restoresWorldCoordinatesAndVanillaPacking();
        preservesVanillaAtlasAndQuaternionPayload();
        preservesMirroredVanillaAtlasCoordinates();
        filtersInvalidAndInvisibleParticles();
        sustainsMcLikeParticleExtractionAboveThousandFps();
        System.out.println("VanillaParticleRenderStateAdapterSelfTest passed");
    }

    private static void restoresWorldCoordinatesAndVanillaPacking() {
        VanillaParticleRenderStateAdapter.begin(100.0D, 64.0D, -20.0D);
        try {
            DynamicRenderScene.BillboardParticle particle = VanillaParticleRenderStateAdapter.particle(
                    SingleQuadParticle.Layer.TRANSLUCENT,
                    1.5F,
                    -2.0F,
                    3.25F,
                    0.4F,
                    0.1F,
                    0.2F,
                    0.3F,
                    0.4F,
                    0x80402010,
                    0x00C00090
            );
            require(particle != null, "visible extracted particle must produce an RT billboard");
            requireNear((float) particle.x(), 101.5F, "particle world x mismatch");
            requireNear((float) particle.y(), 62.0F, "particle world y mismatch");
            requireNear((float) particle.z(), -16.75F, "particle world z mismatch");
            requireNear(particle.size(), 0.8F, "vanilla quad half-size must become full RT billboard size");
            require(particle.rgba8() == 0x80102040, "particle ARGB to RGBA packing mismatch");
            require(particle.packedLight() == 0x00C00090, "particle packed light mismatch");
            require(particle.textureId() == RtTextureCatalog.MISSING_TEXTURE_ID,
                    "particle capture without source sprite metadata must use the no-I/O missing texture");
            require(particle.kind() == DynamicRenderScene.ParticleKind.TRANSLUCENT_BILLBOARD,
                    "translucent vanilla layer kind mismatch");
        } finally {
            VanillaParticleRenderStateAdapter.end();
        }
    }

    private static void filtersInvalidAndInvisibleParticles() {
        VanillaParticleRenderStateAdapter.begin(0.0D, 0.0D, 0.0D);
        try {
            require(VanillaParticleRenderStateAdapter.particle(
                    SingleQuadParticle.Layer.OPAQUE,
                    0.0F,
                    0.0F,
                    0.0F,
                    1.0F,
                    0.0F,
                    1.0F,
                    0.0F,
                    1.0F,
                    0x00FFFFFF,
                    0
            ) == null, "zero-alpha vanilla particles must not enter RT output");
            require(VanillaParticleRenderStateAdapter.particle(
                    SingleQuadParticle.Layer.OPAQUE,
                    0.0F,
                    0.0F,
                    0.0F,
                    Float.NaN,
                    0.0F,
                    1.0F,
                    0.0F,
                    1.0F,
                    0xFFFFFFFF,
                    0
            ) == null, "non-finite particle sizes must be rejected");
        } finally {
            VanillaParticleRenderStateAdapter.end();
        }
    }

    private static void preservesVanillaAtlasAndQuaternionPayload() {
        VanillaParticleRenderStateAdapter.begin(0.0D, 0.0D, 0.0D);
        try {
            float halfSqrtTwo = 0.70710677F;
            DynamicRenderScene.BillboardParticle particle = VanillaParticleRenderStateAdapter.particle(
                    SingleQuadParticle.Layer.OPAQUE,
                    0.0F, 0.0F, 0.0F,
                    0.0F, halfSqrtTwo, 0.0F, halfSqrtTwo,
                    0.5F,
                    0.125F, 0.375F, 0.25F, 0.75F,
                    0x80402010,
                    0x00C00090
            );
            require(particle != null, "valid vanilla particle payload must be captured");
            requireNear(particle.rotationY(), halfSqrtTwo, "particle quaternion Y mismatch");
            requireNear(particle.rotationW(), halfSqrtTwo, "particle quaternion W mismatch");
            requireNear(particle.u0(), 0.125F, "particle atlas U0 mismatch");
            requireNear(particle.u1(), 0.375F, "particle atlas U1 mismatch");
            requireNear(particle.v0(), 0.25F, "particle atlas V0 mismatch");
            requireNear(particle.v1(), 0.75F, "particle atlas V1 mismatch");
            requireNear(particle.lifecycleAlpha(), 128.0F / 255.0F, "particle lifecycle alpha mismatch");
        } finally {
            VanillaParticleRenderStateAdapter.end();
        }
    }

    private static void preservesMirroredVanillaAtlasCoordinates() {
        VanillaParticleRenderStateAdapter.begin(0.0D, 0.0D, 0.0D);
        try {
            DynamicRenderScene.BillboardParticle particle = VanillaParticleRenderStateAdapter.particle(
                    SingleQuadParticle.Layer.TRANSLUCENT,
                    0.0F, 0.0F, 0.0F,
                    0.0F, 0.0F, 0.0F, 1.0F,
                    0.5F,
                    0.75F, 0.25F, 0.875F, 0.125F,
                    0xFFFFFFFF,
                    0x00F000F0
            );
            require(particle != null, "mirrored vanilla UVs must remain valid RT particle input");
            requireNear(particle.u0(), 0.75F, "mirrored U0 must be preserved");
            requireNear(particle.u1(), 0.25F, "mirrored U1 must be preserved");
            requireNear(particle.v0(), 0.875F, "mirrored V0 must be preserved");
            requireNear(particle.v1(), 0.125F, "mirrored V1 must be preserved");
        } finally {
            VanillaParticleRenderStateAdapter.end();
        }
    }

    private static void sustainsMcLikeParticleExtractionAboveThousandFps() {
        final int frames = 4096;
        final int particlesPerFrame = 384;
        long extractionNanos = 0L;
        long checksum = 0L;

        for (int frame = 0; frame < frames; frame++) {
            VanillaParticleRenderStateAdapter.begin(frame * 0.03125D, 70.0D, -frame * 0.015625D);
            long frameStart = System.nanoTime();
            try {
                for (int particleIndex = 0; particleIndex < particlesPerFrame; particleIndex++) {
                    float phase = (frame * 17 + particleIndex * 31) * 0.00390625F;
                    DynamicRenderScene.BillboardParticle particle = VanillaParticleRenderStateAdapter.particle(
                            (particleIndex & 1) == 0
                                    ? SingleQuadParticle.Layer.OPAQUE_TERRAIN
                                    : SingleQuadParticle.Layer.TRANSLUCENT,
                            (particleIndex & 31) - 15.5F,
                            (float) Math.sin(phase) * 4.0F,
                            ((particleIndex >>> 5) & 15) - 7.5F,
                            0.05F + (particleIndex & 7) * 0.0125F,
                            0.0F,
                            1.0F,
                            0.0F,
                            1.0F,
                            0xC0A06020 | ((particleIndex & 0x3F) << 16),
                            0x00F000F0
                    );
                    require(particle != null, "stress particle unexpectedly filtered");
                    checksum = checksum * 31L + particle.id();
                    checksum = checksum * 31L + Double.doubleToRawLongBits(particle.x());
                }
            } finally {
                extractionNanos += Math.max(1L, System.nanoTime() - frameStart);
                VanillaParticleRenderStateAdapter.end();
            }
        }
        long framesPerSecond = frames * 1_000_000_000L / Math.max(1L, extractionNanos);
        require(checksum != 0L, "particle stress checksum must observe changing frame data");
        require(framesPerSecond >= 1000L,
                "MC-like particle extraction stress gate below 1000 FPS: fps=" + framesPerSecond
                        + ", frames=" + frames
                        + ", particlesPerFrame=" + particlesPerFrame);
    }

    private static void requireNear(float actual, float expected, String message) {
        if (Math.abs(actual - expected) > 1.0E-5F) {
            throw new AssertionError(message + ": expected=" + expected + ", actual=" + actual);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}

package top.ceroxe.mcvulkanrt.integration.actor;

import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.sun.management.ThreadMXBean;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.server.packs.resources.ResourceManager;
import top.ceroxe.mcvulkanrt.integration.asset.RtExternalTextureResourceGeneration;
import top.ceroxe.rt.renderer.api.MaterialAsset;

import java.lang.management.ManagementFactory;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

/** Exact material mapping, blocker, reload, debt and steady-path performance checks. */
final class RtActorMaterialCompilerSelfTest {
    private static final int STEADY_OPERATIONS = 2_000_000;

    private RtActorMaterialCompilerSelfTest() {
    }

    static void assertCompiler() throws Exception {
        exactGenericMappingsAndNormalization();
        unsupportedSemanticsFailClosed();
        asynchronousTextureAndReloadAreAtomic();
        textureBackpressureRetriesWithoutDebtCorruption();
        PerformanceSample performance = steadyLookupPerformance();
        check(performance.allocatedBytesPerOperation() == 0L,
                "actor material steady lookup allocated: " + performance);
        check(performance.operationsPerSecond() >= 5_000_000L,
                "actor material steady lookup throughput regressed: " + performance);
        System.out.printf(
                "G11_ACTOR_MATERIAL_PASS operationsPerSecond=%d allocatedBytesPerOperation=%d%n",
                performance.operationsPerSecond(), performance.allocatedBytesPerOperation()
        );
    }

    private static void exactGenericMappingsAndNormalization() {
        RtActorMaterialCompiler compiler = new RtActorMaterialCompiler();
        try {
            RtActorRenderTypeDefinition opaque = renderType(
                    41L, 0, RtActorBlendMode.OPAQUE, -1.0F,
                    false, true, false, false, 0, true, null,
                    RtActorSamplerDefinition.SOURCE_DEFAULT
            );
            check(compiler.request(opaque, null, 0x80402010, 0x1234)
                            == RtActorMaterialCompiler.Status.READY,
                    "opaque material was not compiled synchronously");
            MaterialAsset opaqueAsset = compiler.material(opaque, null, 0x80402010, 0x4321);
            check(opaqueAsset != null
                            && opaqueAsset.blendMode() == MaterialAsset.BlendMode.OPAQUE
                            && opaqueAsset.baseColorRgba8() == 0x80102040
                            && opaqueAsset.shadingModel()
                            == MaterialAsset.ShadingModel.LIGHTMAP_MODULATED
                            && !opaqueAsset.doubleSided(),
                    "opaque/tint/lightmap material mapping diverged: " + opaqueAsset);
            check(compiler.snapshot().entries() == 1,
                    "an unused overlay generated redundant material variants");

            RtActorRenderTypeDefinition masked = renderType(
                    41L, 1, RtActorBlendMode.OPAQUE, 0.1F,
                    false, true, false, false, 0, false, null,
                    RtActorSamplerDefinition.SOURCE_DEFAULT
            );
            check(compiler.request(masked, null, -1, OverlayTexture.NO_OVERLAY)
                            == RtActorMaterialCompiler.Status.READY,
                    "masked actor material was rejected");
            MaterialAsset maskedAsset = compiler.material(
                    masked, null, -1, OverlayTexture.NO_OVERLAY
            );
            check(maskedAsset != null
                            && maskedAsset.blendMode() == MaterialAsset.BlendMode.MASKED
                            && Float.compare(maskedAsset.alphaCutoff(), 0.1F) == 0
                            && maskedAsset.doubleSided(),
                    "vanilla 0.1 cutout threshold or cull mapping was lost: " + maskedAsset);

            RtActorRenderTypeDefinition translucent = renderType(
                    41L, 2, RtActorBlendMode.TRANSLUCENT, -1.0F,
                    false, true, false, false, 0, true, null,
                    RtActorSamplerDefinition.SOURCE_DEFAULT
            );
            check(compiler.request(translucent, null, -1, OverlayTexture.NO_OVERLAY)
                            == RtActorMaterialCompiler.Status.READY
                            && compiler.material(translucent, null, -1, OverlayTexture.NO_OVERLAY)
                            .blendMode() == MaterialAsset.BlendMode.TRANSLUCENT,
                    "vanilla translucent blend mapping diverged");

            RtActorRenderTypeDefinition emissive = renderType(
                    41L, 3, RtActorBlendMode.OPAQUE, -1.0F,
                    true, false, false, false, 0, true, null,
                    RtActorSamplerDefinition.SOURCE_DEFAULT
            );
            check(compiler.request(emissive, null, 0xff336699, OverlayTexture.NO_OVERLAY)
                            == RtActorMaterialCompiler.Status.READY,
                    "exact emissive-only material was rejected");
            MaterialAsset emissiveAsset = compiler.material(
                    emissive, null, 0xff336699, OverlayTexture.NO_OVERLAY
            );
            check(emissiveAsset.baseColorRgba8() == 0xff000000
                            && emissiveAsset.emissiveColorRgba8() == 0xff996633
                            && emissiveAsset.emissiveStrength() == 1.0F
                            && emissiveAsset.shadingModel()
                            == MaterialAsset.ShadingModel.PHYSICALLY_BASED,
                    "emissive path retained a double-lit base term: " + emissiveAsset);

            RtActorRenderTypeDefinition shaderDisablesOverlay = renderType(
                    41L, 4, RtActorBlendMode.OPAQUE, -1.0F,
                    false, true, true, true, 0, true, null,
                    RtActorSamplerDefinition.SOURCE_DEFAULT
            );
            check(compiler.request(shaderDisablesOverlay, null, -1, 0x0102_0304)
                            == RtActorMaterialCompiler.Status.READY,
                    "NO_OVERLAY shader fact was not honored");
        } finally {
            compiler.close();
        }
        assertClosed(compiler);
    }

    private static void unsupportedSemanticsFailClosed() {
        RtActorMaterialCompiler compiler = new RtActorMaterialCompiler();
        try {
            check(status(compiler, renderType(
                    51L, 0, RtActorBlendMode.ADDITIVE, -1.0F,
                    false, true, false, false, 0, true, null,
                    RtActorSamplerDefinition.SOURCE_DEFAULT
            ), OverlayTexture.NO_OVERLAY) == RtActorMaterialCompiler.Status.UNSUPPORTED_BLEND,
                    "additive blend was silently approximated");
            check(status(compiler, renderType(
                    51L, 1, RtActorBlendMode.GLINT, -1.0F,
                    false, true, false, false, 0, true, null,
                    RtActorSamplerDefinition.SOURCE_DEFAULT
            ), OverlayTexture.NO_OVERLAY) == RtActorMaterialCompiler.Status.UNSUPPORTED_BLEND,
                    "glint blend was silently approximated");
            check(status(compiler, renderType(
                    51L, 2, RtActorBlendMode.TRANSLUCENT, 0.1F,
                    false, true, false, false, 0, true, null,
                    RtActorSamplerDefinition.SOURCE_DEFAULT
            ), OverlayTexture.NO_OVERLAY) == RtActorMaterialCompiler.Status.UNSUPPORTED_BLEND,
                    "combined cutout/translucency was flattened into one API blend mode");
            check(status(compiler, renderType(
                    51L, 3, RtActorBlendMode.OPAQUE, -1.0F,
                    false, true, true, false, 0, true, null,
                    RtActorSamplerDefinition.SOURCE_DEFAULT
            ), 0x0102_0304) == RtActorMaterialCompiler.Status.UNSUPPORTED_OVERLAY,
                    "real vanilla overlay was silently discarded");
            check(status(compiler, renderType(
                    51L, 4, RtActorBlendMode.OPAQUE, -1.0F,
                    false, false, false, false, 0, true, null,
                    RtActorSamplerDefinition.SOURCE_DEFAULT
            ), OverlayTexture.NO_OVERLAY) == RtActorMaterialCompiler.Status.UNSUPPORTED_LIGHTING,
                    "non-emissive unlit pipeline was assigned the lightmap shader");
            check(status(compiler, renderType(
                    51L, 5, RtActorBlendMode.OPAQUE, 0.1F,
                    false, true, false, false, 2, true, "minecraft:test.png",
                    sampler(1)
            ), OverlayTexture.NO_OVERLAY)
                    == RtActorMaterialCompiler.Status.UNSUPPORTED_ADDITIONAL_TEXTURES,
                    "dissolve/multi-texture state lost an additional binding");
            check(compiler.snapshot().failed() == 6 && compiler.snapshot().pending() == 0,
                    "structured material blocker accounting diverged: " + compiler.snapshot());
        } finally {
            compiler.close();
        }
        assertClosed(compiler);
    }

    private static void asynchronousTextureAndReloadAreAtomic() throws Exception {
        byte[] png = RtActorTextureCompilerSelfTest.testPng();
        ResourceManager resources = RtActorTextureCompilerSelfTest.resourceManager(png);
        AtomicReference<RtExternalTextureResourceGeneration> source = new AtomicReference<>(
                RtExternalTextureResourceGeneration.forResources(61L, resources)
        );
        RtActorMaterialCompiler compiler = new RtActorMaterialCompiler(
                new RtActorTextureCompiler(source::get)
        );
        try {
            RtActorRenderTypeDefinition textured = renderType(
                    61L, 0, RtActorBlendMode.OPAQUE, -1.0F,
                    false, true, false, false, 1, true, "minecraft:test.png", sampler(1)
            );
            check(compiler.request(textured, null, -1, OverlayTexture.NO_OVERLAY)
                            == RtActorMaterialCompiler.Status.PENDING_TEXTURE,
                    "textured material did not enter bounded asynchronous state");
            long deadline = System.nanoTime() + 5_000_000_000L;
            RtActorMaterialCompiler.Status status;
            do {
                status = compiler.request(textured, null, -1, OverlayTexture.NO_OVERLAY);
                if (status == RtActorMaterialCompiler.Status.PENDING_TEXTURE) {
                    LockSupport.parkNanos(100_000L);
                }
            } while (status == RtActorMaterialCompiler.Status.PENDING_TEXTURE
                    && System.nanoTime() < deadline);
            check(status == RtActorMaterialCompiler.Status.READY
                            && compiler.material(textured, null, -1, OverlayTexture.NO_OVERLAY)
                            != null,
                    "asynchronous texture never closed its material dependency: " + status);
            RtActorMaterialCompiler.Snapshot ready = compiler.snapshot();
            check(ready.pending() == 0 && ready.pendingTextureTransitions() == 0L
                            && ready.ready() == 1 && ready.textures().retainedPixelBytes() == 16L,
                    "textured material retained dependency debt: " + ready);

            source.set(RtExternalTextureResourceGeneration.forResources(62L, resources));
            RtActorRenderTypeDefinition next = renderType(
                    62L, 0, RtActorBlendMode.OPAQUE, -1.0F,
                    false, true, false, false, 1, true, "minecraft:test.png", sampler(1)
            );
            check(compiler.request(next, null, -1, OverlayTexture.NO_OVERLAY)
                            == RtActorMaterialCompiler.Status.PENDING_TEXTURE,
                    "new resource generation did not replace the material catalog");
            check(compiler.request(textured, null, -1, OverlayTexture.NO_OVERLAY)
                            == RtActorMaterialCompiler.Status.STALE_GENERATION,
                    "old material generation re-entered after reload");

            source.set(RtExternalTextureResourceGeneration.forResources(63L, resources));
            RtActorRenderTypeDefinition blockedGeneration = renderType(
                    63L, 0, RtActorBlendMode.ADDITIVE, -1.0F,
                    false, true, false, false, 0, true, null,
                    RtActorSamplerDefinition.SOURCE_DEFAULT
            );
            check(compiler.request(
                    blockedGeneration, null, -1, OverlayTexture.NO_OVERLAY
            ) == RtActorMaterialCompiler.Status.UNSUPPORTED_BLEND,
                    "blocked reload generation lost its semantic verdict");
            RtActorMaterialCompiler.Snapshot blocked = compiler.snapshot();
            check(blocked.textures().resourceGeneration() == 63L
                            && blocked.textures().entries() == 0
                            && blocked.textures().retainedPixelBytes() == 0L,
                    "all-blocked reload retained prior-generation texture heap: " + blocked);
        } finally {
            compiler.close();
        }
        assertClosed(compiler);
    }

    private static void textureBackpressureRetriesWithoutDebtCorruption() throws Exception {
        byte[] png = RtActorTextureCompilerSelfTest.testPng();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ResourceManager resources = RtActorTextureCompilerSelfTest.blockingResourceManager(
                png, entered, release
        );
        AtomicReference<RtExternalTextureResourceGeneration> source = new AtomicReference<>(
                RtExternalTextureResourceGeneration.forResources(66L, resources)
        );
        RtActorMaterialCompiler compiler = new RtActorMaterialCompiler(
                new RtActorTextureCompiler(source::get, 1)
        );
        try {
            RtActorRenderTypeDefinition first = textured(66L, 0, "minecraft:first.png");
            RtActorRenderTypeDefinition second = textured(66L, 1, "minecraft:second.png");
            RtActorRenderTypeDefinition retry = textured(66L, 2, "minecraft:retry.png");
            check(compiler.request(first, null, -1, OverlayTexture.NO_OVERLAY)
                            == RtActorMaterialCompiler.Status.PENDING_TEXTURE,
                    "material backpressure fixture first job was not admitted");
            check(entered.await(5L, TimeUnit.SECONDS),
                    "material backpressure fixture worker did not block");
            check(compiler.request(second, null, -1, OverlayTexture.NO_OVERLAY)
                            == RtActorMaterialCompiler.Status.PENDING_TEXTURE,
                    "material backpressure fixture queued job was not admitted");
            check(compiler.request(retry, null, -1, OverlayTexture.NO_OVERLAY)
                            == RtActorMaterialCompiler.Status.PENDING_TEXTURE,
                    "texture queue pressure escaped as a terminal material failure");
            RtActorMaterialCompiler.Snapshot pressured = compiler.snapshot();
            check(pressured.pending() == 3 && pressured.pendingTextureTransitions() == 3L
                            && pressured.textures().entries() == 2
                            && pressured.textures().backpressure() == 1L,
                    "material backpressure debt was not conserved: " + pressured);

            release.countDown();
            check(awaitMaterial(compiler, first) == RtActorMaterialCompiler.Status.READY,
                    "first pressured material did not complete");
            check(awaitMaterial(compiler, second) == RtActorMaterialCompiler.Status.READY,
                    "second pressured material did not complete");
            check(awaitMaterial(compiler, retry) == RtActorMaterialCompiler.Status.READY,
                    "backpressured material did not retry to completion");
            RtActorMaterialCompiler.Snapshot converged = compiler.snapshot();
            check(converged.pending() == 0 && converged.pendingTextureTransitions() == 0L
                            && converged.ready() == 3 && converged.failed() == 0
                            && converged.textures().entries() == 3
                            && converged.textures().ready() == 3,
                    "material backpressure left ownership debt: " + converged);
        } finally {
            release.countDown();
            compiler.close();
        }
        assertClosed(compiler);
    }

    private static PerformanceSample steadyLookupPerformance() {
        RtActorMaterialCompiler compiler = new RtActorMaterialCompiler();
        try {
            RtActorRenderTypeDefinition renderType = renderType(
                    71L, 0, RtActorBlendMode.OPAQUE, -1.0F,
                    false, true, false, false, 0, true, null,
                    RtActorSamplerDefinition.SOURCE_DEFAULT
            );
            check(compiler.request(renderType, null, -1, OverlayTexture.NO_OVERLAY)
                            == RtActorMaterialCompiler.Status.READY,
                    "material performance fixture did not initialize");
            for (int i = 0; i < 200_000; i++) {
                compiler.request(renderType, null, -1, OverlayTexture.NO_OVERLAY);
                compiler.material(renderType, null, -1, OverlayTexture.NO_OVERLAY);
            }
            ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
            if (!bean.isThreadAllocatedMemorySupported()) {
                throw new AssertionError("thread allocation accounting is unavailable");
            }
            if (!bean.isThreadAllocatedMemoryEnabled()) bean.setThreadAllocatedMemoryEnabled(true);
            long thread = Thread.currentThread().threadId();
            long bytesBefore = bean.getThreadAllocatedBytes(thread);
            long started = System.nanoTime();
            long checksum = 0L;
            for (int i = 0; i < STEADY_OPERATIONS; i++) {
                if (compiler.request(renderType, null, -1, OverlayTexture.NO_OVERLAY)
                        != RtActorMaterialCompiler.Status.READY) {
                    throw new AssertionError("steady actor material stopped being ready");
                }
                checksum += compiler.material(
                        renderType, null, -1, OverlayTexture.NO_OVERLAY
                ).id();
            }
            long elapsed = System.nanoTime() - started;
            long allocated = bean.getThreadAllocatedBytes(thread) - bytesBefore;
            if (checksum == 0L) throw new AssertionError("material performance loop was eliminated");
            return new PerformanceSample(
                    Math.round(STEADY_OPERATIONS * 1_000_000_000.0 / elapsed),
                    allocated / STEADY_OPERATIONS
            );
        } finally {
            compiler.close();
        }
    }

    private static RtActorMaterialCompiler.Status status(
            RtActorMaterialCompiler compiler,
            RtActorRenderTypeDefinition renderType,
            int overlay
    ) {
        return compiler.request(renderType, null, -1, overlay);
    }

    private static RtActorMaterialCompiler.Status awaitMaterial(
            RtActorMaterialCompiler compiler,
            RtActorRenderTypeDefinition renderType
    ) {
        long deadline = System.nanoTime() + 5_000_000_000L;
        RtActorMaterialCompiler.Status status;
        do {
            status = compiler.request(renderType, null, -1, OverlayTexture.NO_OVERLAY);
            if (status == RtActorMaterialCompiler.Status.PENDING_TEXTURE) {
                LockSupport.parkNanos(100_000L);
            }
        } while (status == RtActorMaterialCompiler.Status.PENDING_TEXTURE
                && System.nanoTime() < deadline);
        return status;
    }

    private static RtActorRenderTypeDefinition textured(long generation, int id, String texture) {
        return renderType(
                generation, id, RtActorBlendMode.OPAQUE, -1.0F,
                false, true, false, false, 1, true, texture, sampler(1)
        );
    }

    private static RtActorRenderTypeDefinition renderType(
            long generation,
            int id,
            RtActorBlendMode blend,
            float alphaCutout,
            boolean emissive,
            boolean useLightmap,
            boolean useOverlay,
            boolean noOverlay,
            int textureBindings,
            boolean cull,
            String texture,
            RtActorSamplerDefinition sampler
    ) {
        return new RtActorRenderTypeDefinition(
                generation, id, "test-" + id, "minecraft:test/" + id, texture,
                blend, sampler, alphaCutout, textureBindings > 1, emissive,
                useLightmap, useOverlay, noOverlay, false, false, false,
                textureBindings, cull, true,
                0, 15, 0.0F, 0.0F,
                1.0F, 0.0F, 0.0F, 0.0F, 1.0F, 0.0F
        );
    }

    private static RtActorSamplerDefinition sampler(int anisotropy) {
        return new RtActorSamplerDefinition(
                true, AddressMode.CLAMP_TO_EDGE.ordinal(), AddressMode.REPEAT.ordinal(),
                FilterMode.NEAREST.ordinal(), FilterMode.NEAREST.ordinal(), anisotropy
        );
    }

    private static void assertClosed(RtActorMaterialCompiler compiler) {
        RtActorMaterialCompiler.Snapshot closed = compiler.snapshot();
        check(closed.closed() && closed.entries() == 0 && closed.pending() == 0
                        && closed.pendingTextureTransitions() == 0L
                        && !closed.textures().workerAlive()
                        && closed.textures().queuedJobs() == 0
                        && closed.textures().queuedCompletions() == 0,
                "actor material compiler retained shutdown debt: " + closed);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private record PerformanceSample(
            long operationsPerSecond,
            long allocatedBytesPerOperation
    ) {
    }
}

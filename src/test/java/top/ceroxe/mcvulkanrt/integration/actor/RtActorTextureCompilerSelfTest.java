package top.ceroxe.mcvulkanrt.integration.actor;

import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import top.ceroxe.mcvulkanrt.integration.asset.RtExternalTextureResourceGeneration;
import top.ceroxe.rt.renderer.api.TextureAsset;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** Bounded-worker decode, generation rejection, sampler and shutdown ownership checks. */
final class RtActorTextureCompilerSelfTest {
    private RtActorTextureCompilerSelfTest() {
    }

    static void assertCompiler() throws Exception {
        byte[] png = testPng();
        ResourceManager resources = resourceManager(png);
        AtomicReference<RtExternalTextureResourceGeneration> source = new AtomicReference<>(
                RtExternalTextureResourceGeneration.forResources(101L, resources)
        );
        RtActorTextureCompiler compiler = new RtActorTextureCompiler(source::get);
        try {
            RtActorRenderTypeDefinition renderType = renderType(101L);
            check(compiler.request(renderType, null) == RtActorTextureCompiler.Status.PENDING,
                    "actor texture was not admitted asynchronously");
            long deadline = System.nanoTime() + 5_000_000_000L;
            TextureAsset texture;
            while ((texture = compiler.texture(renderType, null)) == null
                    && System.nanoTime() < deadline) {
                java.util.concurrent.locks.LockSupport.parkNanos(100_000L);
            }
            check(texture != null && texture.width() == 2 && texture.height() == 2
                            && texture.addressU() == TextureAsset.AddressMode.CLAMP_TO_EDGE
                            && texture.addressV() == TextureAsset.AddressMode.REPEAT
                            && texture.filter() == TextureAsset.Filter.NEAREST,
                    "decoded actor texture lost extent or sampler semantics");
            check(compiler.request(renderType, null) == RtActorTextureCompiler.Status.READY,
                    "ready actor texture was redundantly enqueued");
            RtActorTextureCompiler.Snapshot ready = compiler.snapshot();
            check(ready.entries() == 1 && ready.ready() == 1 && ready.pending() == 0
                            && ready.retainedPixelBytes() == 16L && ready.requested() == 1L
                            && ready.completed() == 1L && ready.failures() == 0L,
                    "actor texture compiler accounting diverged: " + ready);

            RtActorSpriteDefinition animated = new RtActorSpriteDefinition(
                    101L, 0, "minecraft:textures/atlas/items.png",
                    "minecraft:item/clock", 16, 16, 1, true, 3
            );
            check(compiler.request(renderType, animated)
                            == RtActorTextureCompiler.Status.UNSUPPORTED_ANIMATION,
                    "animated sprite was silently flattened into a static texture");

            source.set(RtExternalTextureResourceGeneration.forResources(102L, resources));
            RtActorRenderTypeDefinition next = renderType(102L);
            check(compiler.request(next, null) == RtActorTextureCompiler.Status.PENDING,
                    "new texture generation did not replace the old catalog atomically");
            check(compiler.request(renderType, null)
                            == RtActorTextureCompiler.Status.STALE_GENERATION,
                    "old texture generation re-entered after reload");
        } finally {
            compiler.close();
        }
        RtActorTextureCompiler.Snapshot closed = compiler.snapshot();
        check(closed.closed() && !closed.workerAlive() && closed.entries() == 0
                        && closed.queuedJobs() == 0 && closed.queuedCompletions() == 0,
                "actor texture compiler retained shutdown debt: " + closed);
        unsupportedSamplingFactsFailClosed(resources);
        reloadDiscardsQueuedOldGeneration(png, resources);
        queueBackpressureRecoversWithoutLeaking(png);
    }

    private static void unsupportedSamplingFactsFailClosed(ResourceManager resources) {
        AtomicReference<RtExternalTextureResourceGeneration> source = new AtomicReference<>(
                RtExternalTextureResourceGeneration.forResources(111L, resources)
        );
        RtActorTextureCompiler compiler = new RtActorTextureCompiler(source::get);
        try {
            RtActorRenderTypeDefinition renderType = renderType(111L);
            RtActorSpriteDefinition mipmapped = new RtActorSpriteDefinition(
                    111L, 1, "minecraft:textures/atlas/items.png",
                    "minecraft:item/diamond", 16, 16, 2, false, 0
            );
            check(compiler.request(renderType, mipmapped)
                            == RtActorTextureCompiler.Status.UNSUPPORTED_MIP_CHAIN,
                    "sprite mip chain was silently flattened to level zero");

            RtActorRenderTypeDefinition anisotropic = renderType(
                    111L, 2, "minecraft:anisotropic.png", sampler(4)
            );
            check(compiler.request(anisotropic, null) == RtActorTextureCompiler.Status.PENDING,
                    "anisotropic sampler fault fixture was not admitted");
            RtActorTextureCompiler.Status status = awaitTerminal(compiler, anisotropic);
            check(status == RtActorTextureCompiler.Status.UNSUPPORTED_SAMPLER,
                    "per-binding anisotropy was silently discarded: " + status);
        } finally {
            compiler.close();
        }
        assertClosed(compiler);
    }

    private static void reloadDiscardsQueuedOldGeneration(
            byte[] png,
            ResourceManager readyResources
    ) throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<RtExternalTextureResourceGeneration> source = new AtomicReference<>(
                RtExternalTextureResourceGeneration.forResources(
                        121L, blockingResourceManager(png, entered, release)
                )
        );
        RtActorTextureCompiler compiler = new RtActorTextureCompiler(source::get, 1);
        try {
            RtActorRenderTypeDefinition inFlight = renderType(
                    121L, 0, "minecraft:old-in-flight.png", sampler(1)
            );
            RtActorRenderTypeDefinition queued = renderType(
                    121L, 1, "minecraft:old-queued.png", sampler(1)
            );
            check(compiler.request(inFlight, null) == RtActorTextureCompiler.Status.PENDING,
                    "old-generation in-flight job was not admitted");
            check(entered.await(5L, TimeUnit.SECONDS),
                    "old-generation worker did not enter the blocking resource");
            check(compiler.request(queued, null) == RtActorTextureCompiler.Status.PENDING,
                    "old-generation queued job was not admitted");

            source.set(RtExternalTextureResourceGeneration.forResources(122L, readyResources));
            RtActorRenderTypeDefinition current = renderType(
                    122L, 0, "minecraft:current.png", sampler(1)
            );
            check(compiler.request(current, null) == RtActorTextureCompiler.Status.PENDING,
                    "new generation did not atomically replace queued old work");
            release.countDown();
            check(awaitTerminal(compiler, current) == RtActorTextureCompiler.Status.READY,
                    "current generation was starved behind stale texture work");
            RtActorTextureCompiler.Snapshot snapshot = compiler.snapshot();
            check(snapshot.staleJobs() == 1L && snapshot.staleCompletions() >= 1L
                            && snapshot.entries() == 1 && snapshot.ready() == 1
                            && snapshot.queuedJobs() == 0 && snapshot.queuedCompletions() == 0,
                    "reload did not account exact stale job/completion debt: " + snapshot);
        } finally {
            release.countDown();
            compiler.close();
        }
        assertClosed(compiler);
    }

    private static void queueBackpressureRecoversWithoutLeaking(byte[] png) throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ResourceManager resources = blockingResourceManager(png, entered, release);
        AtomicReference<RtExternalTextureResourceGeneration> source = new AtomicReference<>(
                RtExternalTextureResourceGeneration.forResources(131L, resources)
        );
        RtActorTextureCompiler compiler = new RtActorTextureCompiler(source::get, 1);
        try {
            RtActorRenderTypeDefinition first = renderType(
                    131L, 0, "minecraft:first.png", sampler(1)
            );
            RtActorRenderTypeDefinition second = renderType(
                    131L, 1, "minecraft:second.png", sampler(1)
            );
            RtActorRenderTypeDefinition retry = renderType(
                    131L, 2, "minecraft:retry.png", sampler(1)
            );
            check(compiler.request(first, null) == RtActorTextureCompiler.Status.PENDING,
                    "backpressure fixture first job was not admitted");
            check(entered.await(5L, TimeUnit.SECONDS),
                    "backpressure fixture worker did not block");
            check(compiler.request(second, null) == RtActorTextureCompiler.Status.PENDING,
                    "backpressure fixture queued job was not admitted");
            check(compiler.request(retry, null) == RtActorTextureCompiler.Status.BACKPRESSURE,
                    "full texture queue did not reject without retaining an entry");
            release.countDown();
            check(awaitTerminal(compiler, first) == RtActorTextureCompiler.Status.READY,
                    "first backpressure fixture did not complete");
            check(awaitTerminal(compiler, second) == RtActorTextureCompiler.Status.READY,
                    "second backpressure fixture did not complete");
            RtActorTextureCompiler.Status retryStatus = compiler.request(retry, null);
            if (retryStatus == RtActorTextureCompiler.Status.PENDING) {
                retryStatus = awaitTerminal(compiler, retry);
            }
            check(retryStatus == RtActorTextureCompiler.Status.READY,
                    "backpressured texture could not be retried: " + retryStatus);
            RtActorTextureCompiler.Snapshot snapshot = compiler.snapshot();
            check(snapshot.backpressure() == 1L && snapshot.entries() == 3
                            && snapshot.ready() == 3 && snapshot.pending() == 0
                            && snapshot.failures() == 0L && snapshot.retainedPixelBytes() == 48L,
                    "texture backpressure accounting diverged: " + snapshot);
        } finally {
            release.countDown();
            compiler.close();
        }
        assertClosed(compiler);
    }

    private static RtActorRenderTypeDefinition renderType(long generation) {
        return renderType(generation, 0, "minecraft:test.png", sampler(1));
    }

    private static RtActorRenderTypeDefinition renderType(
            long generation,
            int id,
            String texture,
            RtActorSamplerDefinition sampler
    ) {
        return new RtActorRenderTypeDefinition(
                generation, id, "test-" + id, "minecraft:test/" + id, texture,
                RtActorBlendMode.OPAQUE, sampler, -1.0F, false, false,
                true, false, false, false, false, false,
                1, true, true, 0, 15, 0.0f, 0.0f,
                1.0f, 0.0f, 0.0f, 0.0f, 1.0f, 0.0f
        );
    }

    private static RtActorSamplerDefinition sampler(int anisotropy) {
        return new RtActorSamplerDefinition(
                true, AddressMode.CLAMP_TO_EDGE.ordinal(), AddressMode.REPEAT.ordinal(),
                FilterMode.NEAREST.ordinal(), FilterMode.NEAREST.ordinal(), anisotropy
        );
    }

    private static RtActorTextureCompiler.Status awaitTerminal(
            RtActorTextureCompiler compiler,
            RtActorRenderTypeDefinition renderType
    ) {
        long deadline = System.nanoTime() + 5_000_000_000L;
        RtActorTextureCompiler.Status status;
        do {
            status = compiler.request(renderType, null);
            if (status == RtActorTextureCompiler.Status.PENDING) {
                java.util.concurrent.locks.LockSupport.parkNanos(100_000L);
            }
        } while (status == RtActorTextureCompiler.Status.PENDING
                && System.nanoTime() < deadline);
        return status;
    }

    static byte[] testPng() throws Exception {
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0xffff0000);
        image.setRGB(1, 0, 0xff00ff00);
        image.setRGB(0, 1, 0xff0000ff);
        image.setRGB(1, 1, 0x80ffffff);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", output)) throw new AssertionError("PNG writer unavailable");
        return output.toByteArray();
    }

    static ResourceManager resourceManager(byte[] png) {
        return new ResourceManager() {
            @Override public Set<String> getNamespaces() { return Set.of("minecraft"); }
            @Override public Optional<Resource> getResource(Identifier location) {
                return Optional.of(new Resource(
                        null, () -> new ByteArrayInputStream(png)
                ));
            }
            @Override public List<Resource> getResourceStack(Identifier location) {
                return getResource(location).stream().toList();
            }
            @Override public Map<Identifier, Resource> listResources(
                    String directory, Predicate<Identifier> filter
            ) { return Map.of(); }
            @Override public Map<Identifier, List<Resource>> listResourceStacks(
                    String directory, Predicate<Identifier> filter
            ) { return Map.of(); }
            @Override public Stream<PackResources> listPacks() { return Stream.empty(); }
        };
    }

    static ResourceManager blockingResourceManager(
            byte[] png,
            CountDownLatch entered,
            CountDownLatch release
    ) {
        return new ResourceManager() {
            @Override public Set<String> getNamespaces() { return Set.of("minecraft"); }
            @Override public Optional<Resource> getResource(Identifier location) {
                return Optional.of(new Resource(null, () -> {
                    entered.countDown();
                    try {
                        if (!release.await(5L, TimeUnit.SECONDS)) {
                            throw new java.io.IOException("blocking texture test timed out");
                        }
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new java.io.IOException("blocking texture test interrupted", interrupted);
                    }
                    return new ByteArrayInputStream(png);
                }));
            }
            @Override public List<Resource> getResourceStack(Identifier location) {
                return getResource(location).stream().toList();
            }
            @Override public Map<Identifier, Resource> listResources(
                    String directory, Predicate<Identifier> filter
            ) { return Map.of(); }
            @Override public Map<Identifier, List<Resource>> listResourceStacks(
                    String directory, Predicate<Identifier> filter
            ) { return Map.of(); }
            @Override public Stream<PackResources> listPacks() { return Stream.empty(); }
        };
    }

    private static void assertClosed(RtActorTextureCompiler compiler) {
        RtActorTextureCompiler.Snapshot closed = compiler.snapshot();
        check(closed.closed() && !closed.workerAlive() && closed.entries() == 0
                        && closed.queuedJobs() == 0 && closed.queuedCompletions() == 0
                        && closed.retainedPixelBytes() == 0L,
                "actor texture compiler retained shutdown debt: " + closed);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

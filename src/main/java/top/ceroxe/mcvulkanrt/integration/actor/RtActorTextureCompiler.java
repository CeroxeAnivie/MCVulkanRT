package top.ceroxe.mcvulkanrt.integration.actor;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import net.minecraft.client.renderer.texture.TextureContents;
import net.minecraft.resources.Identifier;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceCatalog;
import top.ceroxe.mcvulkanrt.integration.asset.RtExternalTextureResourceGeneration;
import top.ceroxe.mcvulkanrt.integration.asset.RtStableAssetIdLedger;
import top.ceroxe.rt.renderer.api.TextureAsset;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.function.Supplier;
import java.util.function.IntToLongFunction;

/**
 * Bounded single-worker compiler for standalone actor textures.
 *
 * <p>The render owner freezes only identifiers and sampler facts. PNG I/O, decode and RGBA copy
 * happen on this worker against the exact reload-generation resource handle. Completions are
 * generation-checked before publication, so a reload can never mix old pixels into a new scene.</p>
 */
public final class RtActorTextureCompiler implements AutoCloseable {
    public static final int MAX_TEXTURES = 1 << 12;
    public static final int JOB_CAPACITY = 256;
    public static final long MAX_RETAINED_PIXEL_BYTES = 256L << 20;
    public static final long MAX_SINGLE_TEXTURE_BYTES = 64L << 20;

    private final Map<Key, Entry> entries = new HashMap<>();
    private final ArrayBlockingQueue<Job> jobs;
    private final ArrayBlockingQueue<Result> completions;
    private final Supplier<RtExternalTextureResourceGeneration> externalSource;
    private final IntToLongFunction textureIdAllocator;
    private final Thread worker;

    private long activeGeneration;
    private long retainedPixelBytes;
    private long requested;
    private long completed;
    private long staleJobs;
    private long staleCompletions;
    private long failures;
    private long backpressure;
    private boolean closed;

    public RtActorTextureCompiler() {
        this(
                RtAssetResourceCatalog::externalTextures, JOB_CAPACITY,
                RtStableAssetIdLedger::actorTexture, "MCVulkanRT-G11-ActorTexture"
        );
    }

    /** Creates an isolated texture owner in the disjoint G12 transient asset namespace. */
    public static RtActorTextureCompiler forTransientAssets() {
        return new RtActorTextureCompiler(
                RtAssetResourceCatalog::externalTextures, JOB_CAPACITY,
                RtStableAssetIdLedger::transientTexture,
                "MCVulkanRT-G12-TransientTexture"
        );
    }

    /** Creates the detached texture owner used by final prepared world geometry. */
    public static RtActorTextureCompiler forPreparedGeometry() {
        return new RtActorTextureCompiler(
                RtAssetResourceCatalog::externalTextures, JOB_CAPACITY,
                RtStableAssetIdLedger::preparedTexture,
                "MCVulkanRT-CaptureFirst-PreparedTexture"
        );
    }

    RtActorTextureCompiler(Supplier<RtExternalTextureResourceGeneration> externalSource) {
        this(
                externalSource, JOB_CAPACITY,
                RtStableAssetIdLedger::actorTexture, "MCVulkanRT-G11-ActorTexture"
        );
    }

    RtActorTextureCompiler(
            Supplier<RtExternalTextureResourceGeneration> externalSource,
            int queueCapacity
    ) {
        this(
                externalSource, queueCapacity,
                RtStableAssetIdLedger::actorTexture, "MCVulkanRT-G11-ActorTexture"
        );
    }

    private RtActorTextureCompiler(
            Supplier<RtExternalTextureResourceGeneration> externalSource,
            int queueCapacity,
            IntToLongFunction textureIdAllocator,
            String workerName
    ) {
        this.externalSource = Objects.requireNonNull(externalSource, "externalSource");
        this.textureIdAllocator = Objects.requireNonNull(textureIdAllocator, "textureIdAllocator");
        Objects.requireNonNull(workerName, "workerName");
        if (queueCapacity <= 0 || queueCapacity > JOB_CAPACITY) {
            throw new IllegalArgumentException("actor texture queue capacity is invalid");
        }
        jobs = new ArrayBlockingQueue<>(queueCapacity);
        completions = new ArrayBlockingQueue<>(queueCapacity);
        worker = Thread.ofPlatform()
                .daemon(true)
                .name(workerName)
                .unstarted(this::runWorker);
        worker.start();
    }

    public Status request(
            RtActorRenderTypeDefinition renderType,
            RtActorSpriteDefinition sprite
    ) {
        Objects.requireNonNull(renderType, "renderType");
        if (closed) return Status.CLOSED;
        if (!activate(renderType.resourceGeneration())) return Status.STALE_GENERATION;
        pollCompletions();
        if (sprite != null && sprite.resourceGeneration() != activeGeneration) {
            return Status.STALE_GENERATION;
        }
        if (sprite != null && sprite.animated()) return Status.UNSUPPORTED_ANIMATION;
        if (sprite != null && sprite.mipLevelCount() != 1) return Status.UNSUPPORTED_MIP_CHAIN;
        String sourceKey;
        Identifier location;
        int expectedWidth;
        int expectedHeight;
        if (sprite == null) {
            if (renderType.primaryTextureLocation() == null) return Status.NO_TEXTURE;
            sourceKey = "identifier\0" + renderType.primaryTextureLocation();
            location = Identifier.parse(renderType.primaryTextureLocation());
            expectedWidth = 0;
            expectedHeight = 0;
        } else {
            sourceKey = "sprite\0" + sprite.atlasLocation() + '\0' + sprite.contentsLocation();
            Identifier contents = Identifier.parse(sprite.contentsLocation());
            location = Identifier.fromNamespaceAndPath(
                    contents.getNamespace(), "textures/" + contents.getPath() + ".png"
            );
            expectedWidth = sprite.width();
            expectedHeight = sprite.height();
        }
        RtActorSamplerDefinition sampler = renderType.sampler();
        Key key = new Key(sourceKey, sampler);
        Entry entry = entries.get(key);
        if (entry != null) return entry.status;
        if (entries.size() == MAX_TEXTURES) {
            failures++;
            return Status.CAPACITY_EXHAUSTED;
        }
        RtExternalTextureResourceGeneration source = externalSource.get();
        if (!source.available() || source.generation() != activeGeneration) {
            return Status.RESOURCE_SOURCE_UNAVAILABLE;
        }
        // Actor identities are bounded to this resource generation and may be atomically reused
        // after reload. Keeping their source strings in the process-lifetime Section ledger would
        // turn long-running skin/resource churn into an unrelated permanent heap leak.
        long textureId = textureIdAllocator.applyAsLong(entries.size() + 1);
        Entry pending = new Entry(textureId, Status.PENDING, null, 0L);
        entries.put(key, pending);
        Job job = new Job(
                activeGeneration, key, source, location, textureId,
                expectedWidth, expectedHeight, sampler
        );
        if (!jobs.offer(job)) {
            entries.remove(key);
            backpressure++;
            return Status.BACKPRESSURE;
        }
        requested++;
        return Status.PENDING;
    }

    public TextureAsset texture(
            RtActorRenderTypeDefinition renderType,
            RtActorSpriteDefinition sprite
    ) {
        pollCompletions();
        if (renderType == null || renderType.resourceGeneration() != activeGeneration) return null;
        String sourceKey = sprite == null
                ? renderType.primaryTextureLocation() == null ? null
                : "identifier\0" + renderType.primaryTextureLocation()
                : "sprite\0" + sprite.atlasLocation() + '\0' + sprite.contentsLocation();
        if (sourceKey == null) return null;
        Entry entry = entries.get(new Key(sourceKey, renderType.sampler()));
        return entry == null || entry.status != Status.READY ? null : entry.texture;
    }

    public TextureAsset textureById(long textureId) {
        if (textureId < 0L || closed) return null;
        for (Entry entry : entries.values()) {
            if (entry.textureId == textureId && entry.status == Status.READY) return entry.texture;
        }
        return null;
    }

    /**
     * Advances the complete texture owner even when the first material in a reload is blocked
     * before it needs pixels. Without this explicit boundary, an all-blocked generation could
     * retain the previous generation's decoded texture heap indefinitely.
     */
    boolean activateGeneration(long generation) {
        return !closed && activate(generation);
    }

    public void pollCompletions() {
        Result result;
        while ((result = completions.poll()) != null) {
            if (result.generation != activeGeneration) {
                staleCompletions++;
                continue;
            }
            Entry current = entries.get(result.key);
            if (current == null || current.status != Status.PENDING
                    || current.textureId != result.textureId) {
                staleCompletions++;
                continue;
            }
            if (result.failure != null) {
                current.status = result.failure;
                failures++;
                continue;
            }
            if (result.pixelBytes > MAX_SINGLE_TEXTURE_BYTES
                    || result.pixelBytes > MAX_RETAINED_PIXEL_BYTES - retainedPixelBytes) {
                current.status = Status.MEMORY_LIMIT;
                failures++;
                continue;
            }
            current.status = Status.READY;
            current.texture = result.texture;
            current.pixelBytes = result.pixelBytes;
            retainedPixelBytes += result.pixelBytes;
            completed++;
        }
    }

    public Snapshot snapshot() {
        pollCompletions();
        int pending = 0;
        int ready = 0;
        int failed = 0;
        for (Entry entry : entries.values()) {
            if (entry.status == Status.PENDING) pending++;
            else if (entry.status == Status.READY) ready++;
            else failed++;
        }
        return new Snapshot(
                activeGeneration, entries.size(), pending, ready, failed,
                jobs.size(), completions.size(), retainedPixelBytes,
                requested, completed, staleJobs, staleCompletions, failures, backpressure,
                closed, worker.isAlive()
        );
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        worker.interrupt();
        try {
            worker.join(5_000L);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        jobs.clear();
        completions.clear();
        entries.clear();
        retainedPixelBytes = 0L;
    }

    private boolean activate(long generation) {
        if (generation == activeGeneration) return true;
        if (generation < activeGeneration || generation <= 0L) return false;
        activeGeneration = generation;
        int discardedJobs = jobs.size();
        int discardedCompletions = completions.size();
        jobs.clear();
        completions.clear();
        staleJobs += discardedJobs;
        staleCompletions += discardedCompletions;
        entries.clear();
        retainedPixelBytes = 0L;
        return true;
    }

    private void runWorker() {
        while (!closed) {
            try {
                Job job = jobs.take();
                completions.put(compile(job));
            } catch (InterruptedException interrupted) {
                if (closed) return;
            }
        }
    }

    private static Result compile(Job job) {
        try (TextureContents contents = job.source.loadTexture(job.location)) {
            NativeImage image = contents.image();
            int width = image.getWidth();
            int height = image.getHeight();
            if (job.expectedWidth > 0
                    && (width != job.expectedWidth || height != job.expectedHeight)) {
                return Result.failure(job, Status.INVALID_EXTENT);
            }
            long pixelBytes = Math.multiplyExact(Math.multiplyExact((long) width, height), 4L);
            if (pixelBytes > MAX_SINGLE_TEXTURE_BYTES || pixelBytes > Integer.MAX_VALUE) {
                return Result.failure(job, Status.MEMORY_LIMIT);
            }
            byte[] rgba8 = new byte[(int) pixelBytes];
            int cursor = 0;
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int argb = image.getPixel(x, y);
                    rgba8[cursor++] = (byte) (argb >>> 16);
                    rgba8[cursor++] = (byte) (argb >>> 8);
                    rgba8[cursor++] = (byte) argb;
                    rgba8[cursor++] = (byte) (argb >>> 24);
                }
            }
            Sampler sampler = effectiveSampler(job.sampler, contents);
            if (sampler == null) return Result.failure(job, Status.UNSUPPORTED_SAMPLER);
            TextureAsset texture = TextureAsset.builder(job.textureId, width, height)
                    .addressModes(sampler.addressU, sampler.addressV)
                    .filter(sampler.filter)
                    .pixelsRgba8(rgba8)
                    .build();
            return new Result(job.generation, job.key, job.textureId, texture, pixelBytes, null);
        } catch (Exception failure) {
            return Result.failure(job, Status.DECODE_FAILED);
        }
    }

    private static Sampler effectiveSampler(
            RtActorSamplerDefinition definition,
            TextureContents contents
    ) {
        if (!definition.override()) {
            TextureAsset.AddressMode address = contents.clamp()
                    ? TextureAsset.AddressMode.CLAMP_TO_EDGE : TextureAsset.AddressMode.REPEAT;
            TextureAsset.Filter filter = contents.blur()
                    ? TextureAsset.Filter.LINEAR : TextureAsset.Filter.NEAREST;
            return new Sampler(address, address, filter);
        }
        AddressMode[] addresses = AddressMode.values();
        FilterMode[] filters = FilterMode.values();
        if (definition.addressUOrdinal() >= addresses.length
                || definition.addressVOrdinal() >= addresses.length
                || definition.minFilterOrdinal() >= filters.length
                || definition.magFilterOrdinal() >= filters.length
                || definition.minFilterOrdinal() != definition.magFilterOrdinal()
                // TextureSamplingState is frame-global. Until the dynamic-scene compiler proves
                // that this per-binding value equals the matching frame policy, accepting an
                // anisotropic override here would silently discard a vanilla sampler fact.
                || definition.maximumAnisotropy() != 1) {
            return null;
        }
        return new Sampler(
                switch (addresses[definition.addressUOrdinal()]) {
                    case REPEAT -> TextureAsset.AddressMode.REPEAT;
                    case CLAMP_TO_EDGE -> TextureAsset.AddressMode.CLAMP_TO_EDGE;
                },
                switch (addresses[definition.addressVOrdinal()]) {
                    case REPEAT -> TextureAsset.AddressMode.REPEAT;
                    case CLAMP_TO_EDGE -> TextureAsset.AddressMode.CLAMP_TO_EDGE;
                },
                switch (filters[definition.minFilterOrdinal()]) {
                    case NEAREST -> TextureAsset.Filter.NEAREST;
                    case LINEAR -> TextureAsset.Filter.LINEAR;
                }
        );
    }

    public enum Status {
        NO_TEXTURE,
        PENDING,
        READY,
        BACKPRESSURE,
        RESOURCE_SOURCE_UNAVAILABLE,
        UNSUPPORTED_ANIMATION,
        UNSUPPORTED_MIP_CHAIN,
        UNSUPPORTED_SAMPLER,
        INVALID_EXTENT,
        DECODE_FAILED,
        MEMORY_LIMIT,
        CAPACITY_EXHAUSTED,
        STALE_GENERATION,
        CLOSED
    }

    public record Snapshot(
            long resourceGeneration,
            int entries,
            int pending,
            int ready,
            int failed,
            int queuedJobs,
            int queuedCompletions,
            long retainedPixelBytes,
            long requested,
            long completed,
            long staleJobs,
            long staleCompletions,
            long failures,
            long backpressure,
            boolean closed,
            boolean workerAlive
    ) {
    }

    private record Key(String source, RtActorSamplerDefinition sampler) {
        private Key {
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(sampler, "sampler");
        }
    }

    private static final class Entry {
        final long textureId;
        Status status;
        TextureAsset texture;
        long pixelBytes;

        Entry(long textureId, Status status, TextureAsset texture, long pixelBytes) {
            this.textureId = textureId;
            this.status = status;
            this.texture = texture;
            this.pixelBytes = pixelBytes;
        }
    }

    private record Job(
            long generation,
            Key key,
            RtExternalTextureResourceGeneration source,
            Identifier location,
            long textureId,
            int expectedWidth,
            int expectedHeight,
            RtActorSamplerDefinition sampler
    ) {
    }

    private record Result(
            long generation,
            Key key,
            long textureId,
            TextureAsset texture,
            long pixelBytes,
            Status failure
    ) {
        static Result failure(Job job, Status failure) {
            return new Result(job.generation, job.key, job.textureId, null, 0L, failure);
        }
    }

    private record Sampler(
            TextureAsset.AddressMode addressU,
            TextureAsset.AddressMode addressV,
            TextureAsset.Filter filter
    ) {
    }
}

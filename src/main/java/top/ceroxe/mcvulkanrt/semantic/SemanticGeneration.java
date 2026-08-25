package top.ceroxe.mcvulkanrt.semantic;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Generation-owned semantic provenance.
 *
 * <p>A renderer resource can be closed before the worker seals the generation that used it.
 * Keeping descriptors in {@link OwnedSemanticAssets} therefore makes historical interpretation
 * depend on a live backend lifetime.  This ledger is the generation boundary: registration facts
 * are immutable once observed, survive source close, and are copied once when a generation is
 * detached for sealing.  A descriptor conflict is a hard semantic error instead of silently
 * replacing the fact used by a later checkpoint.</p>
 */
public final class SemanticGeneration {
    private final LinkedHashMap<SemanticResourceId, SemanticResourceDescriptor> descriptors =
            new LinkedHashMap<>();
    private final LinkedHashMap<ContentKey, Long> contentVersions = new LinkedHashMap<>();
    private long commandCount;
    private long drawCount;
    private boolean commandIntervalClosed;
    private boolean submitted;
    private boolean presented;
    private long sequence = -1L;

    public synchronized void begin(long sequence) {
        if (sequence < 0L) throw new IllegalArgumentException("generation sequence must be non-negative");
        this.sequence = sequence;
        commandCount = 0L;
        drawCount = 0L;
        commandIntervalClosed = false;
        submitted = false;
        presented = false;
    }

    public synchronized long sequence() {
        return sequence;
    }

    /** Registers one immutable descriptor, accepting an idempotent duplicate only. */
    public synchronized void register(SemanticResourceId id, SemanticResourceDescriptor descriptor) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(descriptor, "descriptor");
        SemanticResourceDescriptor previous = descriptors.putIfAbsent(id, descriptor);
        if (previous != null && !previous.equals(descriptor)) {
            throw new IllegalStateException("semantic descriptor conflict for resource " + id.value());
        }
    }

    public synchronized SemanticResourceDescriptor descriptor(SemanticResourceId id) {
        return descriptors.get(Objects.requireNonNull(id, "id"));
    }

    /** Records the latest immutable content revision without retaining callback bytes. */
    public synchronized void contentObserved(SemanticContentSlice slice, long version) {
        Objects.requireNonNull(slice, "slice");
        if (version < 0L) throw new IllegalArgumentException("content version must be non-negative");
        contentVersions.put(new ContentKey(slice), version);
    }

    public synchronized void contentObserved(SemanticTextureRegion region,
            SemanticResourceDescriptor.Texture texture, long version) {
        Objects.requireNonNull(region, "region");
        Objects.requireNonNull(texture, "texture");
        if (version < 0L) throw new IllegalArgumentException("content version must be non-negative");
        for (int layer = region.layer(); layer < region.layer() + region.layerCount(); ++layer) {
            int plane = texture.plane(region.mipLevel(), layer);
            contentVersions.put(new ContentKey(region.texture(), plane, 0L,
                    texture.contentPlaneCapacity(plane)), version);
        }
    }

    public synchronized void commandObserved(SemanticFramePackage.Kind kind, long count) {
        Objects.requireNonNull(kind, "kind");
        if (count < 0L) throw new IllegalArgumentException("command count must be non-negative");
        commandCount = Math.addExact(commandCount, count);
        if (kind == SemanticFramePackage.Kind.DRAW || kind == SemanticFramePackage.Kind.MULTI_DRAW
                || kind == SemanticFramePackage.Kind.INDIRECT_DRAW) {
            drawCount = Math.addExact(drawCount, count);
        }
    }

    public synchronized void commandIntervalClosed() {
        commandIntervalClosed = true;
    }

    public synchronized void submitted() {
        submitted = true;
    }

    public synchronized void presented() {
        presented = true;
    }

    /** Copies the provenance map for the immutable worker-owned seal. */
    public synchronized SemanticGeneration detachedCopy() {
        SemanticGeneration copy = new SemanticGeneration();
        copy.sequence = sequence;
        copy.descriptors.putAll(descriptors);
        copy.contentVersions.putAll(contentVersions);
        copy.commandCount = commandCount;
        copy.drawCount = drawCount;
        copy.commandIntervalClosed = commandIntervalClosed;
        copy.submitted = submitted;
        copy.presented = presented;
        return copy;
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(sequence, descriptors, contentVersions, commandCount, drawCount,
                commandIntervalClosed, submitted, presented);
    }

    public record Snapshot(long sequence, Map<SemanticResourceId, SemanticResourceDescriptor> descriptors,
            Map<ContentKey, Long> contentVersions, long commandCount, long drawCount,
            boolean commandIntervalClosed, boolean submitted, boolean presented) {
        public Snapshot {
            if (sequence < -1L) throw new IllegalArgumentException("invalid generation sequence");
            descriptors = Map.copyOf(Objects.requireNonNull(descriptors, "descriptors"));
            contentVersions = Map.copyOf(Objects.requireNonNull(contentVersions, "contentVersions"));
            if (commandCount < 0L || drawCount < 0L || drawCount > commandCount) {
                throw new IllegalArgumentException("invalid generation counters");
            }
        }

        public SemanticResourceDescriptor descriptor(SemanticResourceId id) {
            return descriptors.get(Objects.requireNonNull(id, "id"));
        }
    }

    public record ContentKey(SemanticResourceId resource, int plane, long offset, long length) {
        public ContentKey {
            Objects.requireNonNull(resource, "resource");
            if (plane < 0 || offset < 0L || length < 0L) {
                throw new IllegalArgumentException("invalid generation content key");
            }
            Math.addExact(offset, length);
        }

        private ContentKey(SemanticContentSlice slice) {
            this(slice.resource(), slice.plane(), slice.offset(), slice.length());
        }
    }
}

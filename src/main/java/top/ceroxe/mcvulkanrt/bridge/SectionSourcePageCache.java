package top.ceroxe.mcvulkanrt.bridge;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.renderer.scene.CapturedSectionBlockStates;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * Render-thread owner for persistent immutable block-state source pages.
 *
 * <p>Coordinate is the stable slot, while Minecraft section identity and its
 * mutation revision form the generation. This mirrors GPUScene's persistent
 * slot/dirty-generation split: view admission only assembles references, and
 * content work occurs exactly when the source generation changes.</p>
 */
final class SectionSourcePageCache {
    private final Long2ObjectOpenHashMap<Entry> entries = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<LongOpenHashSet> sectionKeysByChunk = new Long2ObjectOpenHashMap<>();
    private Object worldIdentity;

    public synchronized CapturedSectionBlockStates.SourcePage resolve(
            Object requestedWorldIdentity,
            long packedSection,
            Object sectionIdentity,
            long contentRevision,
            Supplier<CapturedSectionBlockStates.SourcePage> capture
    ) {
        Objects.requireNonNull(requestedWorldIdentity, "requestedWorldIdentity");
        Objects.requireNonNull(sectionIdentity, "sectionIdentity");
        Objects.requireNonNull(capture, "capture");
        selectWorld(requestedWorldIdentity);

        Entry current = entries.get(packedSection);
        if (current != null
                && current.sectionIdentity == sectionIdentity
                && current.contentRevision == contentRevision) {
            return current.page;
        }
        CapturedSectionBlockStates.SourcePage page = Objects.requireNonNull(capture.get(), "captured page");
        Entry previous = entries.put(packedSection, new Entry(sectionIdentity, contentRevision, page));
        if (previous == null) {
            sectionKeysByChunk.computeIfAbsent(
                    ChunkKey.pack(SectionPos.x(packedSection), SectionPos.z(packedSection)),
                    ignored -> new LongOpenHashSet()
            ).add(packedSection);
        }
        return page;
    }

    public synchronized void forgetChunk(int chunkX, int chunkZ) {
        LongOpenHashSet sectionKeys = sectionKeysByChunk.remove(ChunkKey.pack(chunkX, chunkZ));
        if (sectionKeys == null) {
            return;
        }
        LongIterator iterator = sectionKeys.iterator();
        while (iterator.hasNext()) {
            entries.remove(iterator.nextLong());
        }
    }

    public synchronized void clear() {
        entries.clear();
        sectionKeysByChunk.clear();
        worldIdentity = null;
    }

    /** Selects the owning world before any section source is admitted. */
    public synchronized void selectWorld(Object requestedWorldIdentity) {
        Objects.requireNonNull(requestedWorldIdentity, "requestedWorldIdentity");
        if (worldIdentity == requestedWorldIdentity) {
            return;
        }
        entries.clear();
        sectionKeysByChunk.clear();
        worldIdentity = requestedWorldIdentity;
    }

    synchronized int size() {
        return entries.size();
    }

    synchronized int indexedChunkCount() {
        return sectionKeysByChunk.size();
    }

    private static final class Entry {
        private final Object sectionIdentity;
        private final long contentRevision;
        private final CapturedSectionBlockStates.SourcePage page;

        private Entry(
                Object sectionIdentity,
                long contentRevision,
                CapturedSectionBlockStates.SourcePage page
        ) {
            this.sectionIdentity = sectionIdentity;
            this.contentRevision = contentRevision;
            this.page = page;
        }
    }
}

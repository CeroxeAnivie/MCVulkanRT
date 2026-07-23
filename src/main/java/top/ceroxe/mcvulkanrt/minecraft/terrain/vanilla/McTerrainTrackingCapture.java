package top.ceroxe.mcvulkanrt.minecraft.terrain.vanilla;

import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainMembershipDelta;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Converts exact 26.2 ClientChunkCache tracking buffers into host-neutral final-state facts. */
public final class McTerrainTrackingCapture {
    private McTerrainTrackingCapture() {
    }

    public static McTerrainMembershipDelta capture(ClientChunkCache cache) {
        ClientChunkCache checked = Objects.requireNonNull(cache, "cache");
        Set<ChunkKey> retiredChunks = captureChunks(checked.removedLoadedChunks());
        Map<ChunkKey, Set<SectionKey>> enteredChunks = captureEnteredChunks(
                checked,
                checked.addedLoadedChunks()
        );
        Map<SectionKey, Boolean> changedPresence = new LinkedHashMap<>();
        captureCurrentSectionPresence(
                checked,
                checked.addedEmptySections(),
                enteredChunks.keySet(),
                retiredChunks,
                changedPresence
        );
        captureCurrentSectionPresence(
                checked,
                checked.removedEmptySections(),
                enteredChunks.keySet(),
                retiredChunks,
                changedPresence
        );
        return new McTerrainMembershipDelta(enteredChunks, retiredChunks, changedPresence);
    }

    private static Set<ChunkKey> captureChunks(LongSet packedChunks) {
        Set<ChunkKey> result = new LinkedHashSet<>();
        LongIterator iterator = packedChunks.longIterator();
        while (iterator.hasNext()) {
            long packed = iterator.nextLong();
            result.add(new ChunkKey(ChunkPos.getX(packed), ChunkPos.getZ(packed)));
        }
        return result;
    }

    private static Map<ChunkKey, Set<SectionKey>> captureEnteredChunks(
            ClientChunkCache cache,
            LongSet packedChunks
    ) {
        Map<ChunkKey, Set<SectionKey>> result = new LinkedHashMap<>();
        LongIterator iterator = packedChunks.longIterator();
        while (iterator.hasNext()) {
            long packed = iterator.nextLong();
            ChunkKey key = new ChunkKey(ChunkPos.getX(packed), ChunkPos.getZ(packed));
            LevelChunk chunk = cache.getChunk(key.x(), key.z(), ChunkStatus.FULL, false);
            if (chunk == null) {
                throw new IllegalStateException("Vanilla tracked an added chunk that is not resident: " + key);
            }
            Set<SectionKey> geometry = new LinkedHashSet<>();
            LevelChunkSection[] sections = chunk.getSections();
            for (int index = 0; index < sections.length; index++) {
                if (!sections[index].hasOnlyAir()) {
                    geometry.add(new SectionKey(
                            key.x(),
                            chunk.getSectionYFromSectionIndex(index),
                            key.z()
                    ));
                }
            }
            result.put(key, geometry);
        }
        return result;
    }

    private static void captureCurrentSectionPresence(
            ClientChunkCache cache,
            LongSet packedSections,
            Set<ChunkKey> enteredChunks,
            Set<ChunkKey> retiredChunks,
            Map<SectionKey, Boolean> result
    ) {
        LongIterator iterator = packedSections.longIterator();
        while (iterator.hasNext()) {
            long packed = iterator.nextLong();
            SectionKey key = new SectionKey(
                    SectionPos.x(packed),
                    SectionPos.y(packed),
                    SectionPos.z(packed)
            );
            if (enteredChunks.contains(key.chunkKey()) || retiredChunks.contains(key.chunkKey())) {
                continue;
            }
            LevelChunk chunk = cache.getChunk(key.x(), key.z(), ChunkStatus.FULL, false);
            if (chunk == null) {
                throw new IllegalStateException(
                        "Vanilla tracked section emptiness outside a resident chunk: " + key
                );
            }
            int index = chunk.getSectionIndexFromSectionY(key.y());
            LevelChunkSection[] sections = chunk.getSections();
            boolean present = index >= 0 && index < sections.length && !sections[index].hasOnlyAir();
            // A section may appear in both Vanilla sets after multiple same-frame flips. Reading
            // current chunk state makes the final value deterministic instead of trusting set names.
            result.put(key, present);
        }
    }
}

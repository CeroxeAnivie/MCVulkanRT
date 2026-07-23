package top.ceroxe.mcvulkanrt.minecraft.terrain;

import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Immutable final-state membership facts captured before Vanilla flips its tracking buffers. */
public record McTerrainMembershipDelta(
        Map<ChunkKey, Set<SectionKey>> enteredChunks,
        Set<ChunkKey> retiredChunks,
        Map<SectionKey, Boolean> changedSectionPresence
) {
    public McTerrainMembershipDelta {
        Objects.requireNonNull(enteredChunks, "enteredChunks");
        Map<ChunkKey, Set<SectionKey>> copiedChunks = new LinkedHashMap<>();
        for (Map.Entry<ChunkKey, Set<SectionKey>> entry : enteredChunks.entrySet()) {
            ChunkKey chunk = Objects.requireNonNull(entry.getKey(), "entered chunk");
            Set<SectionKey> sections = Set.copyOf(Objects.requireNonNull(
                    entry.getValue(),
                    "entered chunk sections"
            ));
            for (SectionKey section : sections) {
                if (!section.chunkKey().equals(chunk)) {
                    throw new IllegalArgumentException("entered section belongs to another chunk: " + section);
                }
            }
            copiedChunks.put(chunk, sections);
        }
        enteredChunks = Map.copyOf(copiedChunks);
        retiredChunks = Set.copyOf(Objects.requireNonNull(retiredChunks, "retiredChunks"));
        for (ChunkKey chunk : retiredChunks) {
            if (enteredChunks.containsKey(chunk)) {
                throw new IllegalArgumentException("chunk cannot enter and retire in one tracking fact: " + chunk);
            }
        }
        changedSectionPresence = Map.copyOf(Objects.requireNonNull(
                changedSectionPresence,
                "changedSectionPresence"
        ));
        for (Map.Entry<SectionKey, Boolean> entry : changedSectionPresence.entrySet()) {
            SectionKey section = Objects.requireNonNull(entry.getKey(), "changed section");
            Objects.requireNonNull(entry.getValue(), "changed section presence");
            if (enteredChunks.containsKey(section.chunkKey()) || retiredChunks.contains(section.chunkKey())) {
                throw new IllegalArgumentException(
                        "section presence is redundant with its chunk transition: " + section
                );
            }
        }
    }

    public boolean isEmpty() {
        return enteredChunks.isEmpty() && retiredChunks.isEmpty() && changedSectionPresence.isEmpty();
    }
}

package top.ceroxe.mcvulkanrt.minecraft.world;

import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** One immutable lease of authoritative world changes and complete membership. */
public record McWorldChangeSet(
        long leaseId,
        McWorldVersion worldVersion,
        long firstEventSequence,
        long lastEventSequence,
        boolean worldReset,
        boolean resourceReloaded,
        Set<ChunkKey> residentChunks,
        Set<SectionKey> residentSections,
        Set<ChunkKey> enteredChunks,
        Set<ChunkKey> retiredChunks,
        Set<Long> discardedCompileRequests,
        List<SectionDelta> sectionDeltas
) {
    public McWorldChangeSet {
        if (leaseId <= 0L) {
            throw new IllegalArgumentException("change-set lease must be positive");
        }
        worldVersion = Objects.requireNonNull(worldVersion, "worldVersion");
        if (firstEventSequence <= 0L || lastEventSequence < firstEventSequence) {
            throw new IllegalArgumentException("invalid change-set event range");
        }
        residentChunks = Set.copyOf(Objects.requireNonNull(residentChunks, "residentChunks"));
        residentSections = Set.copyOf(Objects.requireNonNull(residentSections, "residentSections"));
        enteredChunks = Set.copyOf(Objects.requireNonNull(enteredChunks, "enteredChunks"));
        retiredChunks = Set.copyOf(Objects.requireNonNull(retiredChunks, "retiredChunks"));
        discardedCompileRequests = Set.copyOf(Objects.requireNonNull(
                discardedCompileRequests,
                "discardedCompileRequests"
        ));
        for (long request : discardedCompileRequests) {
            if (request <= 0L) {
                throw new IllegalArgumentException("discarded compile request must be positive");
            }
        }
        sectionDeltas = List.copyOf(Objects.requireNonNull(sectionDeltas, "sectionDeltas"));
        for (SectionKey section : residentSections) {
            if (!residentChunks.contains(section.chunkKey())) {
                throw new IllegalArgumentException("resident section is outside resident chunks: " + section);
            }
        }
    }

    public record SectionDelta(
            SectionKey sectionKey,
            McSectionRevision before,
            McSectionRevision after,
            int dirtyReasonMask,
            boolean entered,
            boolean retired,
            Map<McCompileLane, Long> acceptedCompileRequests
    ) {
        public SectionDelta {
            sectionKey = Objects.requireNonNull(sectionKey, "sectionKey");
            if (before == null && after == null) {
                throw new IllegalArgumentException("section delta has no state");
            }
            if (entered && retired) {
                throw new IllegalArgumentException("section cannot enter and retire in one delta");
            }
            if (entered && (before != null || after == null)) {
                throw new IllegalArgumentException("entered section delta has invalid endpoints");
            }
            if (retired && (before == null || after != null)) {
                throw new IllegalArgumentException("retired section delta has invalid endpoints");
            }
            if (dirtyReasonMask < 0) {
                throw new IllegalArgumentException("dirty-reason mask must not be negative");
            }
            acceptedCompileRequests = Map.copyOf(Objects.requireNonNull(
                    acceptedCompileRequests,
                    "acceptedCompileRequests"
            ));
            for (Map.Entry<McCompileLane, Long> entry : acceptedCompileRequests.entrySet()) {
                Objects.requireNonNull(entry.getKey(), "accepted compile lane");
                if (Objects.requireNonNull(entry.getValue(), "accepted compile request") <= 0L) {
                    throw new IllegalArgumentException("accepted compile request must be positive");
                }
            }
        }
    }
}

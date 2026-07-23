package top.ceroxe.mcvulkanrt.minecraft.world;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.EnumMap;

/** Package-private mutable state for exactly one live section incarnation. */
final class McMutableSection {
    private final SectionKey key;
    private final long incarnation;
    private final EnumMap<McCompileLane, Long> latestRequested = new EnumMap<>(McCompileLane.class);
    private final EnumMap<McCompileLane, Long> latestAccepted = new EnumMap<>(McCompileLane.class);
    private long sourceRevision = 1L;
    private long materialRevision = 1L;
    private long lightRevision = 1L;

    McMutableSection(SectionKey key, long incarnation) {
        this.key = key;
        this.incarnation = incarnation;
    }

    void increment(int dependencyMask) {
        if (McSectionDependency.contains(dependencyMask, McSectionDependency.SOURCE)) {
            sourceRevision = incrementExact(sourceRevision, "section source revision");
        }
        if (McSectionDependency.contains(dependencyMask, McSectionDependency.MATERIAL)) {
            materialRevision = incrementExact(materialRevision, "section material revision");
        }
        if (McSectionDependency.contains(dependencyMask, McSectionDependency.LIGHTING)) {
            lightRevision = incrementExact(lightRevision, "section light revision");
        }
    }

    void markRequested(McCompileLane lane, long requestSequence) {
        latestRequested.put(lane, requestSequence);
    }

    long latestRequested(McCompileLane lane) {
        return latestRequested.getOrDefault(lane, 0L);
    }

    void markAccepted(McCompileLane lane, long requestSequence) {
        latestAccepted.put(lane, requestSequence);
    }

    long latestAccepted(McCompileLane lane) {
        return latestAccepted.getOrDefault(lane, 0L);
    }

    McSectionRevision snapshot(long worldEpoch) {
        return new McSectionRevision(
                worldEpoch,
                key,
                incarnation,
                sourceRevision,
                materialRevision,
                lightRevision
        );
    }

    private static long incrementExact(long value, String name) {
        try {
            return Math.incrementExact(value);
        } catch (ArithmeticException overflow) {
            throw new IllegalStateException(name + " exhausted", overflow);
        }
    }
}

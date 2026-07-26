package top.ceroxe.mcvulkanrt.bridge.section;

import java.util.HashMap;
import java.util.Map;

/** Assigns non-negative RT identifiers without truncating Minecraft's packed section key. */
public final class SectionResourceIds {
    private final Map<Long, Ids> bySection = new HashMap<>();
    private long nextId = 2L;

    public Ids getOrCreate(long sectionNode) {
        return bySection.computeIfAbsent(sectionNode, ignored -> {
            long meshId = nextId;
            long instanceId = Math.addExact(meshId, 1L);
            nextId = Math.addExact(instanceId, 1L);
            return new Ids(meshId, instanceId);
        });
    }

    public Ids get(long sectionNode) {
        return bySection.get(sectionNode);
    }

    public Ids remove(long sectionNode) {
        return bySection.remove(sectionNode);
    }

    public void clear() {
        bySection.clear();
    }

    public record Ids(long meshId, long instanceId) {
    }
}

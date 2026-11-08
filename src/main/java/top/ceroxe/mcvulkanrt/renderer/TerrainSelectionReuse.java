package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;

/** Exact immutable selection, ownership reset, cache budget and retirement deadline. */
final class TerrainSelectionReuse {
    private List<?> sections;
    private long budget, deadline;
    boolean matches(List<?> current, long currentBudget, long now) {
        return sections != null && budget == currentBudget && now < deadline && sections.equals(current);
    }
    void capture(List<?> current, long currentBudget, long nextRetirement) {
        sections = current; budget = currentBudget; deadline = nextRetirement;
    }
    void reset() { sections = null; deadline = 0; }
}

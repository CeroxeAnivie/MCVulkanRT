package top.ceroxe.mcvulkanrt;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GraphicsFeedbackTest {
    @Test void allModSettingsHaveOneOfThreeImpactLevels() {
        for (var setting : RenderSettings.values()) {
            for (int value = setting.min(); value <= setting.max(); value++) {
                int level = GraphicsFeedback.impact(setting.key(), value).level;
                assertTrue(level >= 1 && level <= 3, setting.key());
            }
        }
        assertEquals(3, GraphicsFeedback.impact("rt", 0).level);
        assertEquals(2, GraphicsFeedback.impact("cloudStatus", 2).level);
        assertEquals(1, GraphicsFeedback.impact("statusHud", 1).level);
    }

    @Test void shadowGridRemainsAHighImpactGpuControlAtEveryTier() {
        var grid = RenderSettings.SHADOW_SCALE;
        for (int value = grid.min(); value <= grid.max(); value++) {
            assertEquals(GraphicsFeedback.Impact.HIGH_GPU, GraphicsFeedback.impact(grid.key(), value));
        }
    }
}

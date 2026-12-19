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

    @Test void shadowCostFallsAsSamplingIsReduced() {
        assertArrayEquals(new int[]{3,2,2,1,1}, java.util.stream.IntStream.rangeClosed(1,5)
                .map(value -> GraphicsFeedback.impact("shadowScale", value).level).toArray());
    }
}

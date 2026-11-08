package top.ceroxe.mcvulkanrt.renderer;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SurfaceVisibilityTest {
    @Test void immutablePublicationSurvivesGrowthReuseAndSelectionChanges() {
        var table = new SurfaceVisibility();
        int first = table.allocate();
        table.begin(); table.select(first, .25f);
        var before = table.finish();
        table.begin(); table.select(first, .25f);
        assertSame(before, table.finish(), "Unchanged inputs must reuse immutable frame data");
        table.begin();
        for (int i = 0; i < 300; i++) table.allocate();
        var hidden = table.finish();
        assertEquals(.25f, before.bytes().getFloat(first * 4), "In-flight publication must remain immutable");
        for (int key = 1; key <= 301; key++) assertEquals(-2f, hidden.bytes().getFloat(key * 4));
        table.release(first);
        assertEquals(first, table.allocate(), "Retired slots must be reused instead of growing forever");
        table.begin(); table.select(first, 1);
        assertEquals(1f, table.finish().bytes().getFloat(first * 4));
        assertThrows(IllegalArgumentException.class, () -> table.select(first, Float.NaN));
        table.reset(); assertEquals(1, table.allocate());
    }
}

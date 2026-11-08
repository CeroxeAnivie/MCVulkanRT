package top.ceroxe.mcvulkanrt.renderer;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainCacheBudgetTest {
    private static final long MIB = 1024L * 1024;

    @Test void aCameraTurnDoesNotCollapseTheBudgetWhenThePlayerLooksAtTheSky() {
        var budget = new TerrainCacheBudget(null);
        assertEquals(16 * MIB, budget.observe(0));
        assertEquals(1200 * MIB, budget.observe(600 * MIB));
        assertEquals(1200 * MIB, budget.observe(2 * MIB));
        assertEquals(1400 * MIB, budget.observe(700 * MIB));
    }

    @Test void denseCustomGeometryCannotCreateAnUnboundedInactiveCache() {
        var budget = new TerrainCacheBudget(null);
        assertEquals(2048 * MIB, budget.observe(Long.MAX_VALUE));
        assertEquals(2048 * MIB, budget.observe(0));
        assertThrows(IllegalArgumentException.class, () -> budget.observe(-1));
    }

    @Test void explicitLegacyOverridesRemainAuthoritativeIncludingZero() {
        assertEquals(0, new TerrainCacheBudget(0L).observe(600 * MIB));
        assertEquals(0, new TerrainCacheBudget(-1L).observe(600 * MIB));
        assertEquals(16 * MIB, new TerrainCacheBudget(16L).observe(600 * MIB));
        assertEquals(128 * MIB, new TerrainCacheBudget(Long.MAX_VALUE).observe(600 * MIB));
    }

    @Test void aWorldOrAtlasResetReleasesThePreviousPeak() {
        var budget = new TerrainCacheBudget(null);
        budget.observe(700 * MIB);
        budget.reset();
        assertEquals(16 * MIB, budget.observe(MIB));
    }

    @Test void nativeSlotMotionDoesNotDiscardTheOverlappingWorkingSet() {
        var budget = new TerrainCacheBudget(null);
        assertEquals(1200 * MIB, budget.observe(600 * MIB, true));
        assertEquals(1200 * MIB, budget.observe(600 * MIB, false));
        assertEquals(1200 * MIB, budget.observe(2 * MIB, true));
        for(int i=0;i<200;i++) assertEquals(1200 * MIB,budget.observe(MIB,(i&1)==0));
        assertEquals(0, new TerrainCacheBudget(0L).observe(600 * MIB, false));
        assertEquals(128 * MIB, new TerrainCacheBudget(128L).observe(600 * MIB, true));
    }
}

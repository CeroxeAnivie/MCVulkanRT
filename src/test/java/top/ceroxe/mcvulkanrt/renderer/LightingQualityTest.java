package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteOrder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class LightingQualityTest {
    @AfterEach void restoreDefault() { LightingQuality.reset(); }

    @Test void balancedIsTheDefaultRuntimePresetAndCanBeChangedWithoutRestart() {
        LightingQuality.reset();
        assertEquals(new LightingQuality.Settings(2, 2, 6, .35f), LightingQuality.current());

        var detail = LightingQuality.forPreset(LightingQuality.Preset.HIGH_DETAIL);
        LightingQuality.set(detail);
        assertSame(detail, LightingQuality.current());
        assertEquals(1920, ShadowSampling.extent(1920, LightingQuality.current()));
        assertEquals(683, ShadowSampling.extent(1365, LightingQuality.BALANCED));

        var updated = LightingQuality.update(value -> value.withIndirectSamples(3).withIndirectStrength(.5f));
        assertEquals(3, updated.indirectSamples());
        assertEquals(.5f, updated.indirectStrength());
        assertEquals(updated, LightingQuality.current());
    }

    @Test void productionShaderDataTracksEveryRuntimeQualityChange() {
        var balanced = LightingOptions.production(LightingQuality.BALANCED);
        var same = LightingOptions.production(LightingQuality.BALANCED);
        assertSame(balanced, same);

        var custom = new LightingQuality.Settings(1, 5, 9, .7f);
        var changed = LightingOptions.production(custom);
        assertNotSame(balanced, changed);
        assertSame(changed, LightingOptions.production(custom));
        var bytes = changed.bytes().order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(5, bytes.getInt(4));
        assertEquals(9, bytes.getFloat(8));
        assertEquals(.7f, bytes.getFloat(12));
    }

    @Test void rejectsInvalidSettingsAndNullUpdates() {
        assertThrows(IllegalArgumentException.class, () -> new LightingQuality.Settings(0, 2, 6, .35f));
        assertThrows(IllegalArgumentException.class, () -> new LightingQuality.Settings(2, 9, 6, .35f));
        assertThrows(IllegalArgumentException.class, () -> new LightingQuality.Settings(2, 2, Float.NaN, .35f));
        assertThrows(NullPointerException.class, () -> LightingQuality.update(value -> null));
        assertNotNull(LightingQuality.current());
    }
}

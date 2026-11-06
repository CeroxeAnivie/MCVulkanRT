package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteOrder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class LightingQualityTest {
    @AfterEach void restoreDefault() { LightingQuality.reset(); }

    @Test void balancedIsTheDefaultRuntimePresetAndCanBeChangedWithoutRestart() {
        LightingQuality.reset();
        assertEquals(new LightingQuality.Settings(2, 0, 6, 0), LightingQuality.current());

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
    @Test void opticalControlsAreDynamicAndWorldAndHandOptionsRetainSeparateSnapshots() {
        var scene=new top.ceroxe.mcvulkanrt.medium.MediumScene();
        var base=LightingQuality.BALANCED;
        var world=LightingOptions.production(base,false);var hand=LightingOptions.production(base,true);
        var worldData=scene.options(world,base.mediumTransport());var handData=scene.options(hand,base.mediumTransport());
        assertSame(world,LightingOptions.production(base,false));assertSame(hand,LightingOptions.production(base,true));
        assertSame(worldData,scene.options(world,base.mediumTransport()));assertSame(handData,scene.options(hand,base.mediumTransport()));
        var changed=base.withMediumTransport(base.mediumTransport().withOpticalSamples(3).withScatteringSteps(12).withMaxInterfaceEvents(24));
        var data=top.ceroxe.mcvulkanrt.medium.MediumScene.pack(LightingOptions.production(changed),changed.mediumTransport(),
                java.util.List.of(top.ceroxe.mcvulkanrt.medium.MediumProfile.AIR),0).bytes();
        assertEquals(24,data.getInt(24));assertEquals(12,data.getInt(28));assertEquals(3,data.getInt(36));
    }
    @Test void disabledMediaUsesOnlyDirectAndGiPanelsWithoutCaptureOrSceneUploads() {
        if (top.ceroxe.mcvulkanrt.medium.MediumWorld.enabled()) return;
        var world=LightingOptions.production(LightingQuality.BALANCED,false);
        var hand=LightingOptions.production(LightingQuality.BALANCED,true);
        var scene=new top.ceroxe.mcvulkanrt.medium.MediumScene();
        assertEquals(0,world.bytes().getInt(0)&128);
        assertEquals(1,world.bytes().getInt(0)&1);
        assertEquals(0,world.bytes().getInt(0)&(32|128|2048));
        assertEquals(64,hand.bytes().getInt(0)&64);
        assertSame(world,scene.options(world,LightingQuality.BALANCED.mediumTransport()));
        assertSame(hand,scene.options(hand,LightingQuality.BALANCED.mediumTransport()));
        top.ceroxe.mcvulkanrt.medium.MediumWorld.register();
        top.ceroxe.mcvulkanrt.medium.MediumWorld.prepareFrame();
        assertTrue(top.ceroxe.mcvulkanrt.medium.MediumWorld.hasSnapshot());
        assertTrue(top.ceroxe.mcvulkanrt.medium.MediumWorld.ready());
        assertEquals(0,top.ceroxe.mcvulkanrt.medium.MediumWorld.pending());
        assertEquals(0,top.ceroxe.mcvulkanrt.medium.MediumWorld.statistics().triangles());
        assertFalse(scene.synchronize(top.ceroxe.rt.renderer.api.SceneTransaction.builder(1)));
    }
}

package top.ceroxe.mcvulkanrt.bridge;

import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadView;
import net.fabricmc.fabric.api.client.renderer.v1.sprite.SpriteFinder;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CasterAnimationTest {
    private static SpriteFinder finder() {
        return new SpriteFinder() {
            @Override public TextureAtlasSprite find(QuadView quad) { return null; }
            @Override public TextureAtlasSprite find(float u, float v) { return null; }
        };
    }

    private static final class Clock implements SpriteAnimation.Clock {
        int frame, subFrame;
        @Override public int mcvulkanrt$frame() { return frame; }
        @Override public int mcvulkanrt$subFrame() { return subFrame; }
        SpriteAnimation animation(boolean interpolate) {
            return new SpriteAnimation(new int[]{0, 1}, new int[]{4, 4}, 2, interpolate, this);
        }
    }

    @Test void comparesEveryReferencedFrameAndOnlyTheRelevantChannels() {
        int[][] sheet = {{0x80442211, 0x80662211}, {0x40882211, 0x80442211}};
        SpritePixelWriter.Pixels pixels = (x, y) -> sheet[y][x];
        assertFalse(CasterAnimation.differs(new int[]{0, 1, 3}, 2, 1, 1, false, pixels), "constant-alpha water");
        assertTrue(CasterAnimation.differs(new int[]{0, 1, 3}, 2, 1, 1, true, pixels), "glass / ice RGB");
        assertTrue(CasterAnimation.differs(new int[]{3, 0, 1, 2}, 2, 1, 1, false, pixels), "only the last frame changes alpha");
        assertFalse(CasterAnimation.differs(new int[]{3, 3, 0}, 2, 1, 1, true, pixels), "duplicate and equal frames");
    }

    @Test void knownUsageDemandsOnlyCasterRelevantAnimations() {
        var finder = finder();
        var waterClock = new Clock();
        var tintClock = new Clock();
        var water = waterClock.animation(false);
        var tint = tintClock.animation(true);
        var catalog = new CasterAnimation.Catalog(finder, List.of(tint));
        VisibleBlockAnimations.Mesh mesh = () -> new VisibleBlockAnimations.Usage(finder, List.of(water, tint));
        var tracker = new CasterAnimation(mesh);
        var requests = new ArrayList<VisibleBlockAnimations.Usage>();
        assertTrue(tracker.changed(catalog, new Object(), requests::add));
        assertEquals(List.of(tint), requests.getFirst().animations());
        assertFalse(tracker.coveredBy(java.util.Set.of(water)), "a cutout must not hide another material's invalidation");
        assertTrue(tracker.coveredBy(java.util.Set.of(tint)));
        assertSame(finder, requests.getFirst().finder());

        waterClock.frame = 1;
        assertFalse(tracker.changed(catalog, new Object(), requests::add));
        tintClock.subFrame = 1;
        assertTrue(tracker.changed(catalog, new Object(), requests::add));
        assertEquals(2, requests.size());
        assertFalse(tracker.changed(catalog, new Object(), requests::add));
    }

    @Test void unknownAndStaleUsageUseOnlyCurrentCatalogRevisions() {
        var clock = new Clock();
        var animation = clock.animation(false);
        var currentFinder = finder();
        var catalog = new CasterAnimation.Catalog(currentFinder, List.of(animation));
        var tracker = new CasterAnimation(new Object());
        VisibleBlockAnimations.Mesh staleMesh = () -> new VisibleBlockAnimations.Usage(finder(), List.of());
        var stale = new CasterAnimation(staleMesh);
        var requests = new ArrayList<VisibleBlockAnimations.Usage>();
        Object firstFrame = new Object();
        assertTrue(tracker.changed(catalog, firstFrame, requests::add));
        assertFalse(tracker.coveredBy(java.util.Set.of(animation)), "an unknown mesh must remain conservative");
        assertTrue(stale.changed(catalog, firstFrame, requests::add));
        assertEquals(1, requests.size(), "unknown sections share one filtered demand");
        assertEquals(List.of(animation), requests.getFirst().animations());
        clock.subFrame = 1;
        assertFalse(tracker.changed(catalog, new Object(), requests::add));
        clock.frame = 1;
        Object nextFrame = new Object();
        assertTrue(tracker.changed(catalog, nextFrame, requests::add));
        assertTrue(stale.changed(catalog, nextFrame, requests::add));
        assertFalse(tracker.changed(catalog, nextFrame, requests::add));
        assertEquals(2, requests.size());

        var reloaded = new CasterAnimation.Catalog(finder(), List.of());
        assertTrue(tracker.changed(reloaded, new Object(), requests::add));
        assertFalse(tracker.changed(reloaded, new Object(), requests::add));
        assertEquals(2, requests.size(), "the replacement atlas has no relevant upload demands");
    }
}

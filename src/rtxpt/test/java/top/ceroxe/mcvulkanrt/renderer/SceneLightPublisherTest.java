package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;
import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.SceneLight;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import static org.junit.jupiter.api.Assertions.*;

class SceneLightPublisherTest {
    @Test void staticIdentitySkipsWorkWhileDynamicMoveAndRemovalStillPublish() {
        var publisher = new SceneLightPublisher();
        var block = SceneLight.point(1, 1, 2, 3).build();
        var moving = SceneLight.point(1L << 62, 4, 5, 6).build();
        var blocks = List.of(block);
        var first = SceneTransaction.builder(1);
        assertTrue(publisher.synchronize(first, blocks, List.of(moving)));
        assertEquals(2, first.build().upserts().lights().size());
        assertFalse(publisher.synchronize(SceneTransaction.builder(2), blocks, List.of(moving)));

        var moved = SceneLight.point(1L << 62, 7, 8, 9).build();
        var next = SceneTransaction.builder(2);
        assertTrue(publisher.synchronize(next, blocks, List.of(moved)));
        assertEquals(List.of(moved), List.copyOf(next.build().upserts().lights()));

        var removed = SceneTransaction.builder(3);
        assertTrue(publisher.synchronize(removed, List.of(), List.of(moved)));
        assertEquals(1, removed.build().removals().lightIds().get());
        publisher.clear();
        var reopened = SceneTransaction.builder(4);
        assertTrue(publisher.synchronize(reopened, blocks, List.of(moved)));
        assertEquals(2, reopened.build().upserts().lights().size());
    }
}

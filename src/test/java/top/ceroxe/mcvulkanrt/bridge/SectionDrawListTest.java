package top.ceroxe.mcvulkanrt.bridge;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SectionDrawListTest {
    @Test void unchangedGroupReusesItsEntireBackingList() {
        var previous = new ArrayList<Object>();
        for (int i = 0; i < 1024; i++) previous.add(new Object());
        var next = new SectionDrawList<>(previous);
        for (var command : previous) next.add(command);
        assertSame(previous, next.snapshot());
        assertEquals(previous, next);
        assertEquals(previous.reversed(), next.snapshot().reversed());
    }

    @Test void reorderedShrunkAndGrownGroupsKeepOldFramesAndTransparentOrder() {
        Object a = new Object(), b = new Object(), c = new Object(), d = new Object();
        var old = List.of(a, b, c);
        var reordered = new SectionDrawList<>(old);
        for (var item : List.of(a, c, b, d)) reordered.add(item);
        var reorderedFrame = reordered.snapshot();
        assertEquals(List.of(d, b, c, a), reorderedFrame.reversed());
        var shorter = new SectionDrawList<>(reorderedFrame);
        shorter.add(a); shorter.add(c);
        var shortFrame = shorter.snapshot();
        assertEquals(List.of(a, c), shortFrame);
        var longer = new SectionDrawList<>(shortFrame);
        longer.add(a); longer.add(c); longer.add(b);
        assertEquals(List.of(a, c, b), longer.snapshot());
        assertEquals(List.of(a, b, c), old);
        assertEquals(List.of(a, c, b, d), reorderedFrame);
        assertEquals(List.of(a, c), shortFrame);
    }
}

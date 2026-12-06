package top.ceroxe.mcvulkanrt.terrain;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LoadedColumnMarksTest {
    @Test void adjacentPacketsVisitExactlyTheSameUnionOncePerDrain() {
        var marks = new LoadedColumnMarks();
        for (int drain = 0; drain < 2; drain++) {
            int notified = 0;
            for (int center = -4; center <= 4; center++)
                for (int z = -1; z <= 1; z++) for (int x = center-1; x <= center+1; x++)
                    if (marks.first(x, z)) notified++;
            assertEquals(33, notified); // 81 column notifications without coalescing
            for (int z = -1; z <= 1; z++) for (int x = -5; x <= 5; x++) assertFalse(marks.first(x,z));
            marks.clear();
        }
    }
    @Test void wideBurstsNeverSuppressANewColumn() {
        var marks = new LoadedColumnMarks();
        for (int i=0; i<4000; i++) assertTrue(marks.first(-i, i));
    }
}

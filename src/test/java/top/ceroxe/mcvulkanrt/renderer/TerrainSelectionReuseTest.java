package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainSelectionReuseTest {
    private record Section(Object source, int x, float visibility) {}
    @Test void onlyExactlyEqualSelectionsBeforeRetirementCanReuse() {
        var proof = new TerrainSelectionReuse();var source = new Object();
        var section = new Section(source, 16, 1f);
        assertFalse(proof.matches(List.of(section), 16, 1));
        proof.capture(List.of(section), 16, 100);
        assertTrue(proof.matches(List.of(new Section(source, 16, 1f)), 16, 99));
        assertFalse(proof.matches(List.of(section), 16, 100));
        assertFalse(proof.matches(List.of(section), 17, 99));
        assertFalse(proof.matches(List.of(new Section(new Object(), 16, 1f)), 16, 99));
        assertFalse(proof.matches(List.of(new Section(source, 17, 1f)), 16, 99));
        assertFalse(proof.matches(List.of(new Section(source, 16, Math.nextDown(1f))), 16, 99));
        assertFalse(proof.matches(List.of(), 16, 99));
        proof.reset();assertFalse(proof.matches(List.of(section), 16, 99));
    }
    @Test void orderingAndDuplicateEntriesArePartOfTheExactInput() {
        var proof = new TerrainSelectionReuse();var a = new Object();var b = new Object();
        proof.capture(List.of(a,b), 16, Long.MAX_VALUE);
        assertFalse(proof.matches(List.of(b,a), 16, 1));
        assertFalse(proof.matches(List.of(a,a), 16, 1));
        assertTrue(proof.matches(List.of(a,b), 16, 1));
    }
}

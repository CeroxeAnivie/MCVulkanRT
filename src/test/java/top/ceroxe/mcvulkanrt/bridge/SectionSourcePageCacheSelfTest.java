package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.renderer.scene.CapturedSectionBlockStates;

import java.util.concurrent.atomic.AtomicInteger;

/** Focused ownership and invalidation checks for persistent compact source pages. */
public final class SectionSourcePageCacheSelfTest {
    private SectionSourcePageCacheSelfTest() {
    }

    public static void main(String[] args) {
        reusesOnlyAnIdenticalSourceGeneration();
        worldAndChunkRetirementReleasePersistentSlots();
        targetPublicationRoutesSharedNeighborPages();
        System.out.println("SectionSourcePageCacheSelfTest passed");
    }

    private static void reusesOnlyAnIdenticalSourceGeneration() {
        SectionSourcePageCache cache = new SectionSourcePageCache();
        Object world = new Object();
        Object firstSection = new Object();
        AtomicInteger captures = new AtomicInteger();
        long coordinate = SectionPos.asLong(2, 3, 4);

        CapturedSectionBlockStates.SourcePage first = cache.resolve(
                world, coordinate, firstSection, 7L, () -> page(captures.incrementAndGet())
        );
        CapturedSectionBlockStates.SourcePage reused = cache.resolve(
                world, coordinate, firstSection, 7L, () -> page(captures.incrementAndGet())
        );
        require(first == reused, "unchanged identity/revision must reuse the immutable page");
        require(captures.get() == 1, "cache hit must not invoke source capture");

        CapturedSectionBlockStates.SourcePage revised = cache.resolve(
                world, coordinate, firstSection, 8L, () -> page(captures.incrementAndGet())
        );
        require(revised != first, "a content revision must publish a new source generation");
        CapturedSectionBlockStates.SourcePage replaced = cache.resolve(
                world, coordinate, new Object(), 8L, () -> page(captures.incrementAndGet())
        );
        require(replaced != revised, "a replacement section identity must invalidate the old generation");
        require(captures.get() == 3, "revision and identity changes must each capture exactly once");
    }

    private static void worldAndChunkRetirementReleasePersistentSlots() {
        SectionSourcePageCache cache = new SectionSourcePageCache();
        Object firstWorld = new Object();
        Object secondWorld = new Object();
        cache.resolve(firstWorld, SectionPos.asLong(4, 1, 6), new Object(), 0L, () -> page(1));
        cache.resolve(firstWorld, SectionPos.asLong(4, 2, 6), new Object(), 0L, () -> page(2));
        cache.resolve(firstWorld, SectionPos.asLong(5, 1, 6), new Object(), 0L, () -> page(3));
        require(cache.size() == 3, "three source slots must be resident");

        cache.forgetChunk(4, 6);
        require(cache.size() == 1, "chunk retirement must release every vertical source slot only in that column");
        require(cache.indexedChunkCount() == 1, "chunk retirement must release its direct membership bucket");
        cache.resolve(secondWorld, SectionPos.asLong(8, 1, 9), new Object(), 0L, () -> page(4));
        require(cache.size() == 1, "world identity transition must discard the previous world's slots");
        require(cache.indexedChunkCount() == 1, "world transition must rebuild only the new world's membership");
    }

    private static void targetPublicationRoutesSharedNeighborPages() {
        CapturedSectionBlockStates.SourcePage[] pages = new CapturedSectionBlockStates.SourcePage[27];
        for (int index = 0; index < pages.length; index++) {
            pages[index] = page(100 + index);
        }
        CapturedSectionBlockStates captured = CapturedSectionBlockStates.fromSourcePages(pages);
        pages[0] = page(-1);

        require(captured.blockStateIdAt(-2, -2, -2) == 100,
                "negative shell coordinates must route to the detached lower neighbor page");
        require(captured.blockStateIdAt(0, 0, 0) == 113,
                "center coordinates must route to the center source page");
        require(captured.blockStateIdAt(17, 17, 17) == 126,
                "positive shell coordinates must route to the upper neighbor page");
        require(captured.estimatedRetainedBytes() == 27L * Long.BYTES,
                "target publication must own references rather than duplicate packed payloads");
    }

    private static CapturedSectionBlockStates.SourcePage page(int stateId) {
        return CapturedSectionBlockStates.SourcePage.uniform(stateId);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}

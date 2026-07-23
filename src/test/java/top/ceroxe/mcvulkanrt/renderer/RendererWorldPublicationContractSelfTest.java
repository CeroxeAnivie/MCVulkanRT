package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldInvalidation;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldPublication;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.List;
import java.util.Set;

/**
 * Adversarial contract checks for host-neutral world publications.
 *
 * <p>A source snapshot and an invalidation are equally capable of changing
 * renderer state, so both must prove membership in the same immutable world
 * publication. This remains executable without Minecraft or Vulkan.</p>
 */
public final class RendererWorldPublicationContractSelfTest {
    private RendererWorldPublicationContractSelfTest() {
    }

    public static void main(String[] args) {
        acceptsInvalidationTouchingPublishedTerrain();
        rejectsSinglePointInvalidationsOutsidePublishedTerrain();
        rejectsRangeInvalidationOutsidePublishedTerrain();
        System.out.println("RendererWorldPublicationContractSelfTest passed");
    }

    private static void acceptsInvalidationTouchingPublishedTerrain() {
        ChunkKey chunk = new ChunkKey(3, -4);
        RendererWorldPublication publication = new RendererWorldPublication(
                1L,
                0L,
                residency(chunk),
                List.of(),
                List.of(),
                List.of(
                        RendererWorldInvalidation.sectionDirtyWithNeighbors(3, 5, -4),
                        RendererWorldInvalidation.blockMutation(3 * 16 + 2, 70, -4 * 16 + 9, true),
                        RendererWorldInvalidation.chunkPacketReplacement(3, -4),
                        RendererWorldInvalidation.sectionRangeDirty(2, 0, -5, 4, 15, -3)
                )
        );
        require(publication.invalidations().size() == 4,
                "all resident invalidation kinds must remain observable");
    }

    private static void rejectsSinglePointInvalidationsOutsidePublishedTerrain() {
        requireRejected(RendererWorldInvalidation.sectionDirtyWithNeighbors(4, 5, -4));
        requireRejected(RendererWorldInvalidation.blockMutation(4 * 16, 70, -4 * 16, true));
        requireRejected(RendererWorldInvalidation.chunkPacketReplacement(4, -4));
    }

    private static void rejectsRangeInvalidationOutsidePublishedTerrain() {
        requireRejected(RendererWorldInvalidation.sectionRangeDirty(4, 0, -4, 6, 15, -2));
    }

    private static void requireRejected(RendererWorldInvalidation invalidation) {
        try {
            new RendererWorldPublication(1L, 0L, residency(new ChunkKey(3, -4)), List.of(), List.of(), List.of(invalidation));
            throw new AssertionError("retired-world invalidation was accepted: " + invalidation);
        } catch (IllegalArgumentException expected) {
            // The constructor is the authoritative membership firewall.
        }
    }

    private static TerrainResidencySnapshot residency(ChunkKey chunk) {
        SectionKey section = new SectionKey(chunk.x(), 0, chunk.z());
        return new TerrainResidencySnapshot(1L, Set.of(chunk), Set.of(section), Set.of(chunk), Set.of(), Set.of(section), Set.of());
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}

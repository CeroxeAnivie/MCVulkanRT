package top.ceroxe.mcvulkanrt;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.bridge.TerrainSectionSnapshot;

/** Compares the compile view with vanilla on the actual saved chunk data. */
final class TerrainSectionSnapshotCheck {
    private TerrainSectionSnapshotCheck() {}

    static void verify(ClientLevel level, SectionPos first, SectionPos second) {
        var regions = new RenderRegionCache();
        var a = regions.createRegion(level, first.asLong());
        var b = regions.createRegion(level, second.asLong());
        try (var firstView = new TerrainSectionSnapshot(a, first)) {
            compare(a, firstView, first);
            try (var nestedView = new TerrainSectionSnapshot(b, second)) {
                compare(b, nestedView, second);
            }
            compare(a, firstView, first);
        }
        try (var reusedView = new TerrainSectionSnapshot(b, second)) {
            compare(b, reusedView, second);
        }
        MCVulkanRTClient.LOG.info("TERRAIN_SECTION_SNAPSHOT_PASS first={} second={}", first, second);
    }

    private static void compare(RenderSectionRegion original, TerrainSectionSnapshot snapshot, SectionPos section) {
        var pos = new BlockPos.MutableBlockPos();
        // Include the two-block cache border and a third block on either side to exercise vanilla fallback.
        for (int y = -3; y <= 18; y++) {
            for (int z = -3; z <= 18; z++) {
                for (int x = -3; x <= 18; x++) {
                    pos.set(section.minBlockX() + x, section.minBlockY() + y, section.minBlockZ() + z);
                    if (snapshot.getBlockState(pos) != original.getBlockState(pos)
                            || snapshot.getFluidState(pos) != original.getFluidState(pos)) {
                        throw new AssertionError("Terrain compile snapshot differs from vanilla at " + pos);
                    }
                }
            }
        }
    }
}

package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

/** Overflow-safe Minecraft block/chunk/section coordinate conversion. */
final class MinecraftSectionCoordinates {
    private MinecraftSectionCoordinates() {
    }

    static int chunk(double blockCoordinate) {
        return clampedFloor(blockCoordinate / 16.0D);
    }

    static int section(double blockCoordinate) {
        return clampedFloor(blockCoordinate / SectionVoxelSnapshot.SECTION_SIZE);
    }

    static int section(long blockCoordinate) {
        long section = Math.floorDiv(blockCoordinate, (long) SectionVoxelSnapshot.SECTION_SIZE);
        if (section <= Integer.MIN_VALUE) return Integer.MIN_VALUE;
        if (section >= Integer.MAX_VALUE) return Integer.MAX_VALUE;
        return (int) section;
    }

    static long absoluteDifference(int left, int right) {
        return Math.abs((long) left - right);
    }

    private static int clampedFloor(double value) {
        double floored = Math.floor(value);
        if (floored <= Integer.MIN_VALUE) return Integer.MIN_VALUE;
        if (floored >= Integer.MAX_VALUE) return Integer.MAX_VALUE;
        return (int) floored;
    }
}

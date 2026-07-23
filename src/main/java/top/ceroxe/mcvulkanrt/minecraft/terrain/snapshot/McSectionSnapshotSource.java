package top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot;

import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Objects;

/** Exact CFR source generation plus resource-generation resolvers captured before worker handoff. */
public final class McSectionSnapshotSource {
    private final SectionKey key;
    private final BlockAndTintGetter region;
    private final BlockColors blockColors;
    private final FluidStateModelSet fluidModels;
    private final McSectionLightSnapshot light;

    private McSectionSnapshotSource(
            SectionKey key,
            BlockAndTintGetter region,
            BlockColors blockColors,
            FluidStateModelSet fluidModels,
            McSectionLightSnapshot light
    ) {
        this.key = Objects.requireNonNull(key, "key");
        this.region = Objects.requireNonNull(region, "region");
        this.blockColors = Objects.requireNonNull(blockColors, "blockColors");
        this.fluidModels = Objects.requireNonNull(fluidModels, "fluidModels");
        this.light = Objects.requireNonNull(light, "light");
    }

    public static McSectionSnapshotSource capture(
            SectionKey key,
            RenderSectionRegion region,
            BlockColors blockColors,
            FluidStateModelSet fluidModels
    ) {
        return capture(
                key, region, blockColors, fluidModels, new McSectionLightSnapshot.CaptureCache()
        );
    }

    public static McSectionSnapshotSource capture(
            SectionKey key,
            RenderSectionRegion region,
            BlockColors blockColors,
            FluidStateModelSet fluidModels,
            McSectionLightSnapshot.CaptureCache lightCache
    ) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(region, "region");
        Objects.requireNonNull(lightCache, "lightCache");
        try {
            return new McSectionSnapshotSource(
                    key,
                    region,
                    blockColors,
                    fluidModels,
                    McSectionLightSnapshot.captureView(key, region, lightCache)
            );
        } catch (RuntimeException | LinkageError failure) {
            int x = key.x() << 4;
            int y = key.y() << 4;
            int z = key.z() << 4;
            throw new McSectionSnapshotException(McSectionSnapshotStage.LIGHT_CAPTURE, key, x, y, z, failure);
        }
    }

    static McSectionSnapshotSource forTesting(
            SectionKey key,
            BlockAndTintGetter region,
            BlockColors blockColors,
            FluidStateModelSet fluidModels,
            McSectionLightSnapshot light
    ) {
        return new McSectionSnapshotSource(key, region, blockColors, fluidModels, light);
    }

    SectionKey key() {
        return key;
    }

    BlockAndTintGetter region() {
        return region;
    }

    BlockColors blockColors() {
        return blockColors;
    }

    FluidStateModelSet fluidModels() {
        return fluidModels;
    }

    McSectionLightSnapshot light() {
        return light;
    }
}

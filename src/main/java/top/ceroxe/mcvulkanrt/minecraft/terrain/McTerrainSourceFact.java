package top.ceroxe.mcvulkanrt.minecraft.terrain;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Objects;

/** One CFR SectionUpdateRenderState translated without owning its Minecraft source type. */
public record McTerrainSourceFact<S>(SectionKey sectionKey, boolean playerChanged, S source) {
    public McTerrainSourceFact {
        sectionKey = Objects.requireNonNull(sectionKey, "sectionKey");
        source = Objects.requireNonNull(source, "source");
    }
}

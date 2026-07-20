package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.util.ArrayList;
import java.util.List;

/** Composes cohesive domain catalogs; contains no scenario definitions itself. */
final class RendererBridgeCatalog {
    private RendererBridgeCatalog() {
    }

    static RendererBridgeManifest create() {
        List<RendererBridgeManifest.Capability> capabilities =
                new ArrayList<>(RendererBridgeManifest.Domain.values().length);
        TerrainBridgeCatalog.appendTo(capabilities);
        WorldSimulationBridgeCatalog.appendTo(capabilities);
        MaterialEcosystemBridgeCatalog.appendTo(capabilities);
        DynamicSceneBridgeCatalog.appendTo(capabilities);
        GpuPixelBridgeCatalog.appendTo(capabilities);
        QualityPerformanceBridgeCatalog.appendTo(capabilities);
        return new RendererBridgeManifest(RendererBridgeManifest.FORMAT_VERSION, capabilities);
    }
}

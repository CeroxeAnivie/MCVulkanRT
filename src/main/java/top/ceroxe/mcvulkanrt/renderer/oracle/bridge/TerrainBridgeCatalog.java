package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.util.List;

import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeCapabilityFactory.cpu;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.ORACLE_REPLAY;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.SECTION_SNAPSHOT;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.SECTION_TRACE;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.BLOCK_STATE_SPACE;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.BULK_MUTATION;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.MODEL_VARIANT_RANDOMNESS;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.MULTIBLOCK_STRUCTURES;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.SPATIAL_BOUNDARIES;

/** Terrain state, model, topology and batch source bridge declarations. */
final class TerrainBridgeCatalog {
    private TerrainBridgeCatalog() {
    }

    static void appendTo(List<RendererBridgeManifest.Capability> target) {
        target.add(cpu(
                BLOCK_STATE_SPACE,
                "section:block-owner",
                List.of(
                        "blockstate.registry-all-states",
                        "blockstate.property-transition-edges",
                        "blockstate.restore-after-mutation",
                        "blockstate.waterlogged-combinations"
                ),
                SECTION_SNAPSHOT, SECTION_TRACE, ORACLE_REPLAY
        ));
        target.add(cpu(
                MODEL_VARIANT_RANDOMNESS,
                "model:block-owner+world-position+seed",
                List.of(
                        "model.weighted-all-choices",
                        "model.mirrored-and-rotated",
                        "model.multipart-conditions",
                        "model.coordinate-seed-classes"
                ),
                SECTION_SNAPSHOT, SECTION_TRACE
        ));
        target.add(cpu(
                MULTIBLOCK_STRUCTURES,
                "section:ordered-block-owner-set",
                List.of(
                        "multiblock.door",
                        "multiblock.bed",
                        "multiblock.double-plant",
                        "multiblock.large-chest",
                        "multiblock.piston",
                        "multiblock.connected-segments"
                ),
                SECTION_SNAPSHOT, SECTION_TRACE, ORACLE_REPLAY
        ));
        target.add(cpu(
                SPATIAL_BOUNDARIES,
                "world:section+chunk+neighbor-coordinate",
                List.of(
                        "spatial.section-six-faces",
                        "spatial.section-twelve-edges",
                        "spatial.section-eight-corners",
                        "spatial.chunk-boundaries",
                        "spatial.negative-floor-division",
                        "spatial.world-height-boundaries",
                        "spatial.twenty-six-neighbors",
                        "spatial.ao-corner-branches"
                ),
                SECTION_SNAPSHOT, SECTION_TRACE
        ));
        target.add(cpu(
                BULK_MUTATION,
                "world:mutation-batch+section-revision",
                List.of(
                        "mutation.multi-section-batch",
                        "mutation.add-remove-mixed",
                        "mutation.coalesced-final-revision",
                        "mutation.explosion-like-churn",
                        "mutation.no-op-elision"
                ),
                SECTION_SNAPSHOT, ORACLE_REPLAY
        ));
    }
}

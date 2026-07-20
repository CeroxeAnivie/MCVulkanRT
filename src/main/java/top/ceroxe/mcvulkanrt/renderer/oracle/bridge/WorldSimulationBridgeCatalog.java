package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.util.List;

import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeCapabilityFactory.artifacts;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeCapabilityFactory.capability;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeCapabilityFactory.cpu;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeCapabilityFactory.stages;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.FORWARD_COLOR;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.GBUFFER;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.ORACLE_REPLAY;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.PRESENTATION_TRACE;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.SECTION_SNAPSHOT;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.SECTION_TRACE;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.ASYNC_INTERLEAVINGS;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.CHUNK_LIFECYCLE;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.FLUID_DYNAMICS;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.LIGHT_PROPAGATION;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.TINT_AND_BIOME;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.BLAS;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.PRESENTATION;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.RT_CPU_PREUPLOAD;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.TLAS;

/** World simulation, lighting, fluid, tint and lifecycle bridge declarations. */
final class WorldSimulationBridgeCatalog {
    private WorldSimulationBridgeCatalog() {
    }

    static void appendTo(List<RendererBridgeManifest.Capability> target) {
        target.add(capability(
                ASYNC_INTERLEAVINGS,
                "runtime:source+worker+gpu-generation",
                List.of(
                        "async.out-of-order-build-completion",
                        "async.cancel-and-reschedule",
                        "async.packet-versus-mutation",
                        "async.reload-versus-build",
                        "async.late-blas-and-tlas"
                ),
                stages(RT_CPU_PREUPLOAD, BLAS, TLAS, PRESENTATION),
                artifacts(ORACLE_REPLAY, PRESENTATION_TRACE)
        ));
        target.add(capability(
                CHUNK_LIFECYCLE,
                "runtime:chunk+section-residency",
                List.of(
                        "chunk.load-unload-reload",
                        "chunk.packet-replacement",
                        "chunk.full-resync",
                        "chunk.cache-eviction-backfill",
                        "chunk.device-recovery"
                ),
                stages(RT_CPU_PREUPLOAD, BLAS, TLAS, PRESENTATION),
                artifacts(SECTION_SNAPSHOT, ORACLE_REPLAY, PRESENTATION_TRACE)
        ));
        target.add(cpu(
                LIGHT_PROPAGATION,
                "lighting:block+sky+vertex+environment-revision",
                List.of(
                        "lighting.block-and-sky-levels",
                        "lighting.emission-add-remove",
                        "lighting.skylight-column",
                        "lighting.cross-section-propagation",
                        "lighting.ao-flat-smooth-shade",
                        "lighting.global-lightmap-effects"
                ),
                SECTION_SNAPSHOT, SECTION_TRACE, GBUFFER, FORWARD_COLOR
        ));
        target.add(cpu(
                FLUID_DYNAMICS,
                "fluid:block-owner+neighbor-field+camera-medium",
                List.of(
                        "fluid.all-levels-and-falling",
                        "fluid.eight-flow-directions",
                        "fluid.four-corner-heights",
                        "fluid.overlay-neighbors",
                        "fluid.waterlogged",
                        "fluid.mixed-contact",
                        "fluid.cross-section-tick",
                        "fluid.camera-medium-enter-exit"
                ),
                SECTION_SNAPSHOT, SECTION_TRACE, GBUFFER, FORWARD_COLOR
        ));
        target.add(cpu(
                TINT_AND_BIOME,
                "material:block-owner+biome-sample+tint-index",
                List.of(
                        "tint.biome-grass-foliage-water",
                        "tint.biome-boundary-blend",
                        "tint.multiple-indices",
                        "tint.state-dependent-color",
                        "tint.custom-provider",
                        "tint.dynamic-biome-revision"
                ),
                SECTION_TRACE, GBUFFER, FORWARD_COLOR
        ));
    }
}

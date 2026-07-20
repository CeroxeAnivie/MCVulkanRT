package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.util.List;

import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeCapabilityFactory.artifacts;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeCapabilityFactory.capability;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeCapabilityFactory.stages;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.ACCELERATION_STRUCTURE_SNAPSHOT;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.FLIGHT_RECORDING;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.FORWARD_COLOR;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.GBUFFER;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.GPU_RESOURCE_SNAPSHOT;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.ORACLE_REPLAY;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.PRESENTATION_TRACE;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.DYNAMIC_GBUFFER_AND_COLOR;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.GPU_RESOURCE_CHAIN;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.TEMPORAL_PRESENTATION;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.BLAS;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.FINAL_COLOR;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.GPU_UPLOAD;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.PRESENTATION;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.RT_CPU_PREUPLOAD;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.RT_SHADER;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.SEMANTIC_GBUFFER;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.TLAS;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.VANILLA_REFERENCE;

/** GPU resource, pixel artifact and temporal presentation bridge declarations. */
final class GpuPixelBridgeCatalog {
    private GpuPixelBridgeCatalog() {
    }

    static void appendTo(List<RendererBridgeManifest.Capability> target) {
        target.add(capability(
                GPU_RESOURCE_CHAIN,
                "gpu:resource-generation+submission-token",
                List.of(
                        "gpu.dirty-range-upload",
                        "gpu.material-and-descriptor-tables",
                        "gpu.texture-upload",
                        "gpu.blas-build-refit",
                        "gpu.tlas-instance-revision",
                        "gpu.shader-dispatch",
                        "gpu.queue-and-present-sync"
                ),
                stages(RT_CPU_PREUPLOAD, GPU_UPLOAD, BLAS, TLAS, RT_SHADER, PRESENTATION),
                artifacts(GPU_RESOURCE_SNAPSHOT, ACCELERATION_STRUCTURE_SNAPSHOT,
                        PRESENTATION_TRACE, FLIGHT_RECORDING)
        ));
        target.add(capability(
                DYNAMIC_GBUFFER_AND_COLOR,
                "frame:content-revision+pixel-coordinate",
                List.of(
                        "pixels.per-transition-mcgb",
                        "pixels.per-transition-mcfc",
                        "pixels.coverage-depth-normal-material-light",
                        "pixels.exact-final-color"
                ),
                stages(VANILLA_REFERENCE, RT_SHADER, SEMANTIC_GBUFFER, FINAL_COLOR),
                artifacts(GBUFFER, FORWARD_COLOR)
        ));
        target.add(capability(
                TEMPORAL_PRESENTATION,
                "presentation:frame-token+committed-content-revision",
                List.of(
                        "temporal.old-or-new-atomic-frame",
                        "temporal.presentation-readiness",
                        "temporal.no-black-or-gray-transient",
                        "temporal.animation-frame-advance",
                        "temporal.camera-medium-transition"
                ),
                stages(RT_CPU_PREUPLOAD, GPU_UPLOAD, BLAS, TLAS, RT_SHADER, PRESENTATION),
                artifacts(PRESENTATION_TRACE, FORWARD_COLOR, ORACLE_REPLAY)
        ));
    }
}

package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.util.List;

import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeCapabilityFactory.artifacts;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeCapabilityFactory.capability;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeCapabilityFactory.stages;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.FAILURE_BUNDLE;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.FLIGHT_RECORDING;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.ORACLE_REPLAY;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.PERFORMANCE_SUMMARY;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.PRESENTATION_TRACE;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.SECTION_SNAPSHOT;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.SECTION_TRACE;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.KNOWN_FAILURE_PROGRESSION;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.LOSSLESS_PRECISION;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.PERFORMANCE_STABILITY;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.BLAS;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.GPU_UPLOAD;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.PERFORMANCE;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.PRESENTATION;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.RT_CPU_PREUPLOAD;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.RT_SHADER;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.TLAS;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.VANILLA_REFERENCE;

/** Precision, performance and explicit known-failure bridge declarations. */
final class QualityPerformanceBridgeCatalog {
    private QualityPerformanceBridgeCatalog() {
    }

    static void appendTo(List<RendererBridgeManifest.Capability> target) {
        target.add(capability(
                LOSSLESS_PRECISION,
                "protocol:producer+field-capability",
                List.of(
                        "precision.raw-ieee-position-uv-normal",
                        "precision.required-capability-bitmap",
                        "precision.unknown-is-hard-failure",
                        "precision.order-sensitive-quad-stream",
                        "precision.versioned-codec-roundtrip"
                ),
                stages(VANILLA_REFERENCE, RT_CPU_PREUPLOAD),
                artifacts(SECTION_SNAPSHOT, SECTION_TRACE, FAILURE_BUNDLE)
        ));
        target.add(capability(
                PERFORMANCE_STABILITY,
                "performance:workload+frame+cpu-gpu-stage",
                List.of(
                        "performance.rt-warmup",
                        "performance.steady-resident-world",
                        "performance.chunk-streaming",
                        "performance.block-light-fluid-churn",
                        "performance.fire-cutout-translucent",
                        "performance.dynamic-scene",
                        "performance.real-viewport",
                        "performance.long-run-leak-and-stall"
                ),
                stages(RT_CPU_PREUPLOAD, GPU_UPLOAD, BLAS, TLAS,
                        RT_SHADER, PRESENTATION, PERFORMANCE),
                artifacts(FLIGHT_RECORDING, PERFORMANCE_SUMMARY, PRESENTATION_TRACE)
        ));
        target.add(capability(
                KNOWN_FAILURE_PROGRESSION,
                "failure:scenario+first-difference+replay-artifact",
                List.of(
                        "failure.first-difference-location",
                        "failure.reproducible-artifact",
                        "failure.no-tolerance-or-allowlist",
                        "failure.monotonic-coverage-progression"
                ),
                stages(VANILLA_REFERENCE, RT_CPU_PREUPLOAD),
                artifacts(FAILURE_BUNDLE, ORACLE_REPLAY)
        ));
    }
}

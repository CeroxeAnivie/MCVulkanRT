package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.util.List;

import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeCapabilityFactory.artifacts;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeCapabilityFactory.capability;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeCapabilityFactory.cpu;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeCapabilityFactory.stages;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.DYNAMIC_SCENE;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.FORWARD_COLOR;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.GBUFFER;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.GPU_RESOURCE_SNAPSHOT;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.PRESENTATION_TRACE;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.RESOURCE_MANIFEST;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.SECTION_TRACE;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.ALPHA_AND_TRANSLUCENCY;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.ANIMATED_MATERIAL;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.BREAKING_OVERLAY;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.FABRIC_FRAPI;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.RESOURCE_RELOAD;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.FINAL_COLOR;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.GPU_UPLOAD;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.PRESENTATION;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.RT_CPU_PREUPLOAD;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.RT_SHADER;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.SEMANTIC_GBUFFER;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.VANILLA_REFERENCE;

/** Fabric, resource, animation, alpha and overlay bridge declarations. */
final class MaterialEcosystemBridgeCatalog {
    private MaterialEcosystemBridgeCatalog() {
    }

    static void appendTo(List<RendererBridgeManifest.Capability> target) {
        target.add(cpu(
                FABRIC_FRAPI,
                "fabric:final-quad+exact-block-owner",
                List.of(
                        "frapi.final-mutable-quad",
                        "frapi.transform-owner-preservation",
                        "frapi.custom-render-layer",
                        "frapi.modded-model",
                        "frapi.connected-texture",
                        "frapi.model-data-provider"
                ),
                SECTION_TRACE
        ));
        target.add(capability(
                RESOURCE_RELOAD,
                "resource:pack+atlas+model-generation",
                List.of(
                        "resource.pack-switch",
                        "resource.atlas-reload",
                        "resource.model-rebake",
                        "resource.texture-id-reassignment",
                        "resource.reload-versus-section-build"
                ),
                stages(RT_CPU_PREUPLOAD, GPU_UPLOAD, PRESENTATION),
                artifacts(RESOURCE_MANIFEST, GPU_RESOURCE_SNAPSHOT, PRESENTATION_TRACE)
        ));
        target.add(capability(
                ANIMATED_MATERIAL,
                "material:texture-generation+animation-frame",
                List.of(
                        "animation.water",
                        "animation.lava",
                        "animation.fire",
                        "animation.portal",
                        "animation.metadata-interpolation",
                        "animation.tick-versus-material-revision"
                ),
                stages(VANILLA_REFERENCE, RT_CPU_PREUPLOAD, GPU_UPLOAD, RT_SHADER, FINAL_COLOR),
                artifacts(RESOURCE_MANIFEST, GPU_RESOURCE_SNAPSHOT, FORWARD_COLOR)
        ));
        target.add(capability(
                ALPHA_AND_TRANSLUCENCY,
                "material:quad+submission-order+camera-sort-key",
                List.of(
                        "alpha.cutout-threshold",
                        "alpha.any-hit-discard",
                        "alpha.translucent-overlap",
                        "alpha.camera-sort-change",
                        "alpha.submission-order"
                ),
                stages(VANILLA_REFERENCE, RT_CPU_PREUPLOAD, RT_SHADER, SEMANTIC_GBUFFER, FINAL_COLOR),
                artifacts(SECTION_TRACE, GBUFFER, FORWARD_COLOR)
        ));
        target.add(capability(
                BREAKING_OVERLAY,
                "dynamic:block-owner+breaker-owner+overlay-stage",
                List.of(
                        "breaking.stages-zero-through-nine",
                        "breaking.multiple-owners",
                        "breaking.decal-lifecycle",
                        "breaking.completion-handoff"
                ),
                stages(VANILLA_REFERENCE, RT_CPU_PREUPLOAD, SEMANTIC_GBUFFER, FINAL_COLOR, PRESENTATION),
                artifacts(DYNAMIC_SCENE, GBUFFER, FORWARD_COLOR, PRESENTATION_TRACE)
        ));
    }
}

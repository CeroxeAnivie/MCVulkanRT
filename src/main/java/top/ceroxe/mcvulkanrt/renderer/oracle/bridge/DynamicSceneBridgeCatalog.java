package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.util.List;

import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeCapabilityFactory.artifacts;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeCapabilityFactory.capability;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeCapabilityFactory.stages;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.BASELINE_MANIFEST;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.BLOCK_ENTITY_TRACE;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.DYNAMIC_SCENE;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.FORWARD_COLOR;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.GBUFFER;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.ArtifactKind.PRESENTATION_TRACE;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.BLOCK_ENTITY;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Domain.CAMERA_AND_ENVIRONMENT;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.BLAS;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.FINAL_COLOR;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.PRESENTATION;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.RT_CPU_PREUPLOAD;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.RT_SHADER;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.SEMANTIC_GBUFFER;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.TLAS;
import static top.ceroxe.mcvulkanrt.renderer.oracle.bridge.RendererBridgeManifest.Stage.VANILLA_REFERENCE;

/** Block-entity, dynamic-instance, camera and environment bridge declarations. */
final class DynamicSceneBridgeCatalog {
    private DynamicSceneBridgeCatalog() {
    }

    static void appendTo(List<RendererBridgeManifest.Capability> target) {
        target.add(capability(
                BLOCK_ENTITY,
                "dynamic:block-entity-id+block-owner+model-part",
                List.of(
                        "blockentity.all-registered-renderers",
                        "blockentity.transform-and-animation",
                        "blockentity.material-and-light",
                        "blockentity.multiblock-owner",
                        "blockentity.moving-piston"
                ),
                stages(VANILLA_REFERENCE, RT_CPU_PREUPLOAD, BLAS, TLAS, SEMANTIC_GBUFFER, FINAL_COLOR),
                artifacts(BLOCK_ENTITY_TRACE, DYNAMIC_SCENE, GBUFFER, FORWARD_COLOR)
        ));
        target.add(capability(
                RendererBridgeManifest.Domain.DYNAMIC_SCENE,
                "dynamic:stable-instance-id+frame-revision",
                List.of(
                        "dynamic.entities",
                        "dynamic.items",
                        "dynamic.particles",
                        "dynamic.beams",
                        "dynamic.celestial-bodies",
                        "dynamic.weather-clouds-sky",
                        "dynamic.lights",
                        "dynamic.block-decals"
                ),
                stages(VANILLA_REFERENCE, RT_CPU_PREUPLOAD, BLAS, TLAS,
                        RT_SHADER, SEMANTIC_GBUFFER, FINAL_COLOR),
                artifacts(DYNAMIC_SCENE, GBUFFER, FORWARD_COLOR)
        ));
        target.add(capability(
                CAMERA_AND_ENVIRONMENT,
                "frame:camera+environment+medium-revision",
                List.of(
                        "camera.matrix-and-clipping",
                        "camera.air-water-lava-medium",
                        "environment.fog-and-cloud-range",
                        "environment.night-vision-darkness-gamma",
                        "environment.dimension-ambient",
                        "environment.time-weather-lightning"
                ),
                stages(VANILLA_REFERENCE, RT_CPU_PREUPLOAD, RT_SHADER,
                        SEMANTIC_GBUFFER, FINAL_COLOR, PRESENTATION),
                artifacts(BASELINE_MANIFEST, DYNAMIC_SCENE, GBUFFER,
                        FORWARD_COLOR, PRESENTATION_TRACE)
        ));
    }
}

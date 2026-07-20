package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.RendererSceneObservationPort;

/** Minecraft-free dynamic-scene observation boundary. */
final class DynamicObservationBridge {
    private DynamicObservationBridge() {
    }

    static void scene(RendererSceneObservationPort observation, DynamicRenderScene scene) {
        if (scene != null) observation.onObservedDynamicScene(scene);
    }

    static void collectionStart(RendererSceneObservationPort observation) {
        observation.onObservedDynamicFrameCollectionStart();
    }

    static void collectionEnd(RendererSceneObservationPort observation) {
        observation.onObservedDynamicFrameCollectionEnd();
    }

    static void primitive(RendererSceneObservationPort observation, DynamicRenderScene.DynamicPrimitive value) {
        if (value != null) observation.onObservedDynamicPrimitive(value);
    }

    static void model(RendererSceneObservationPort observation, DynamicRenderScene.DynamicModelObservation value) {
        if (value != null) observation.onObservedDynamicModelObservation(value);
    }

    static void particle(RendererSceneObservationPort observation, DynamicRenderScene.BillboardParticle value) {
        if (value != null) observation.onObservedDynamicParticle(value);
    }

    static void beam(RendererSceneObservationPort observation, DynamicRenderScene.Beam value) {
        if (value != null) observation.onObservedDynamicBeam(value);
    }

    static void blockDecal(RendererSceneObservationPort observation, DynamicRenderScene.BlockDecal value) {
        if (value != null) observation.onObservedDynamicBlockDecal(value);
    }

    static void weather(RendererSceneObservationPort observation, DynamicRenderScene.WeatherColumn value) {
        if (value != null) observation.onObservedDynamicWeatherColumn(value);
    }

    static void celestial(RendererSceneObservationPort observation, DynamicRenderScene.CelestialBody value) {
        if (value != null) observation.onObservedDynamicCelestialBody(value);
    }

    static void light(RendererSceneObservationPort observation, DynamicRenderScene.SceneLight value) {
        if (value != null) observation.onObservedDynamicLight(value);
    }

    static void environment(RendererSceneObservationPort observation, DynamicRenderScene.EnvironmentState value) {
        if (value != null) observation.onObservedDynamicEnvironmentState(value);
    }

    static void clear(RendererSceneObservationPort observation) {
        observation.onObservedDynamicSceneClear();
    }
}

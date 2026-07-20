package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;

import java.util.Objects;

/** Routes transient Minecraft render facts without owning a parallel scene graph. */
final class RenderDynamicObservationOwner {
    private final RenderObservationDispatch dispatch;

    RenderDynamicObservationOwner(RenderObservationDispatch dispatch) {
        this.dispatch = Objects.requireNonNull(dispatch, "dispatch");
    }

    void scene(DynamicRenderScene scene) {
        if (scene != null) dispatch.observeScene("dynamicScene", port -> DynamicObservationBridge.scene(port, scene));
    }

    void collectionStart() {
        dispatch.observeScene("dynamicFrameCollectionStart", DynamicObservationBridge::collectionStart);
    }

    void collectionEnd() {
        dispatch.observeScene("dynamicFrameCollectionEnd", DynamicObservationBridge::collectionEnd);
    }

    void primitive(DynamicRenderScene.DynamicPrimitive value) {
        if (value != null) dispatch.observeScene("dynamicPrimitive", port -> DynamicObservationBridge.primitive(port, value));
    }

    void model(DynamicRenderScene.DynamicModelObservation value) {
        if (value != null) dispatch.observeScene("dynamicModelObservation", port -> DynamicObservationBridge.model(port, value));
    }

    void particle(DynamicRenderScene.BillboardParticle value) {
        if (value != null) dispatch.observeScene("dynamicParticle", port -> DynamicObservationBridge.particle(port, value));
    }

    void beam(DynamicRenderScene.Beam value) {
        if (value != null) dispatch.observeScene("dynamicBeam", port -> DynamicObservationBridge.beam(port, value));
    }

    void blockDecal(DynamicRenderScene.BlockDecal value) {
        if (value != null) dispatch.observeScene("dynamicBlockDecal", port -> DynamicObservationBridge.blockDecal(port, value));
    }

    void weather(DynamicRenderScene.WeatherColumn value) {
        if (value != null) dispatch.observeScene("dynamicWeatherColumn", port -> DynamicObservationBridge.weather(port, value));
    }

    void celestial(DynamicRenderScene.CelestialBody value) {
        if (value != null) dispatch.observeScene("dynamicCelestialBody", port -> DynamicObservationBridge.celestial(port, value));
    }

    void light(DynamicRenderScene.SceneLight value) {
        if (value != null) dispatch.observeScene("dynamicLight", port -> DynamicObservationBridge.light(port, value));
    }

    void environment(DynamicRenderScene.EnvironmentState value) {
        if (value != null) dispatch.observeScene("dynamicEnvironmentState", port -> DynamicObservationBridge.environment(port, value));
    }

    void clear() {
        dispatch.observeScene("clearDynamicScene", DynamicObservationBridge::clear);
    }
}

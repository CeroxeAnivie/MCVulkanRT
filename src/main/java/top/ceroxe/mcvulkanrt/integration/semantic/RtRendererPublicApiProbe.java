package top.ceroxe.mcvulkanrt.integration.semantic;

import top.ceroxe.rt.renderer.api.CameraState;
import top.ceroxe.rt.renderer.api.CardinalLightingState;
import top.ceroxe.rt.renderer.api.DistanceFogState;
import top.ceroxe.rt.renderer.api.DirectionalDiffuseState;
import top.ceroxe.rt.renderer.api.EnvironmentState;
import top.ceroxe.rt.renderer.api.FramePrimitiveBatch;
import top.ceroxe.rt.renderer.api.InstanceRenderState;
import top.ceroxe.rt.renderer.api.LightmapState;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.PrimitiveInstance;
import top.ceroxe.rt.renderer.api.RenderFrameRequest;
import top.ceroxe.rt.renderer.api.SceneInstance;
import top.ceroxe.rt.renderer.api.SceneLight;
import top.ceroxe.rt.renderer.api.SurfaceOverlayState;
import top.ceroxe.rt.renderer.api.TextureAsset;
import top.ceroxe.rt.renderer.api.interop.vulkan.VulkanFrameInterop;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * Cold-path public API conformance probe. It intentionally imports only renderer-api types and
 * never reflects into Provider, shader, Vulkan, or presentation implementation packages.
 */
final class RtRendererPublicApiProbe {
    private static final String BUILD_METADATA = "/mcvulkanrt-build.properties";
    private static final String VERSION_PROPERTY = "rendererApiVersion";
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(
            "MCVulkanRT/ReferenceAudit");

    private RtRendererPublicApiProbe() {
    }

    static RtRendererCapabilityMatrix probeProduction() {
        Properties properties = new Properties();
        try (InputStream stream = RtRendererPublicApiProbe.class.getResourceAsStream(BUILD_METADATA)) {
            if (stream == null) {
                return RtRendererCapabilityMatrix.unavailable(
                        "missing", RtRendererCapabilityMatrix.ProbeStatus.METADATA_MISSING);
            }
            properties.load(stream);
        } catch (IOException | SecurityException metadataFailure) {
            return RtRendererCapabilityMatrix.unavailable(
                    "missing", RtRendererCapabilityMatrix.ProbeStatus.METADATA_MISSING);
        }
        String version = properties.getProperty(VERSION_PROPERTY);
        if (version == null || version.isBlank()) {
            return RtRendererCapabilityMatrix.unavailable(
                    "missing", RtRendererCapabilityMatrix.ProbeStatus.METADATA_MISSING);
        }
        return probe(version.trim());
    }

    static RtRendererCapabilityMatrix probe(String apiVersion) {
        if (!RtRendererCapabilityMatrix.AUDITED_API_VERSION.equals(apiVersion)) {
            return RtRendererCapabilityMatrix.unavailable(
                    apiVersion, RtRendererCapabilityMatrix.ProbeStatus.BASELINE_MISMATCH);
        }
        try {
            verifyPublished102Contract();
            return RtRendererCapabilityMatrix.audited102();
        } catch (LinkageError linkageFailure) {
            LOGGER.error("RTRendererAPI {} public contract linkage probe failed",
                    apiVersion, linkageFailure);
            return RtRendererCapabilityMatrix.unavailable(
                    apiVersion, RtRendererCapabilityMatrix.ProbeStatus.LINKAGE_FAILURE);
        } catch (RuntimeException contractFailure) {
            LOGGER.error("RTRendererAPI {} public contract behavior probe failed",
                    apiVersion, contractFailure);
            return RtRendererCapabilityMatrix.unavailable(
                    apiVersion, RtRendererCapabilityMatrix.ProbeStatus.CONTRACT_FAILURE);
        }
    }

    private static void verifyPublished102Contract() {
        TextureAsset texture = TextureAsset.color(1L, 1, 1,
                new byte[]{(byte) 0xff, (byte) 0x80, 0x40, (byte) 0xff});
        MaterialAsset masked = MaterialAsset.builder(2L)
                .baseColorTexture(texture)
                .blendMode(MaterialAsset.BlendMode.MASKED)
                .alphaCutoff(0.5F)
                .emissive(texture, 0xffff_ffff, 0.25F)
                .shadingModel(MaterialAsset.ShadingModel.LIGHTMAP_MODULATED)
                .build();
        MaterialAsset translucent = MaterialAsset.builder(3L)
                .baseColorTexture(texture)
                .transmission(0.75F)
                .indexOfRefraction(1.33F)
                .doubleSided(true)
                .build();
        SurfaceOverlayState overlay = SurfaceOverlayState.depthBias(
                0.01F, SurfaceOverlayState.CompositionMode.MULTIPLY);
        MaterialAsset unlitOverlay = MaterialAsset.builder(7L)
                .baseColorTexture(texture)
                .blendMode(MaterialAsset.BlendMode.TRANSLUCENT)
                .shadingModel(MaterialAsset.ShadingModel.UNLIT)
                .surfaceOverlay(overlay)
                .build();
        MeshAsset mesh = MeshAsset.builder(
                        4L,
                        new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0},
                        new int[]{0, 1, 2},
                        new long[]{masked.id()})
                .normals(new float[]{0, 0, 1, 0, 0, 1, 0, 0, 1})
                .tangents(new float[]{1, 0, 0, 1, 1, 0, 0, 1, 1, 0, 0, 1})
                .textureCoordinates(new float[]{0, 0, 1, 0, 0, 1})
                .lightmapCoordinates(new float[]{0, 0, 1, 0, 0, 1})
                .vertexColorsRgba8(new int[]{0xffff_ffff, 0xffff_ffff, 0xffff_ffff})
                .build();
        SceneInstance instance = SceneInstance.builder(5L, mesh.id())
                .mobility(SceneInstance.Mobility.DYNAMIC)
                .lightmapCoordinates(15, SceneInstance.MAX_LIGHT_COORDINATE)
                .build();
        DirectionalDiffuseState directionalDiffuse = DirectionalDiffuseState.builder()
                .coordinateSpace(DirectionalDiffuseState.CoordinateSpace.WORLD)
                .firstDirection(0.2F, 1.0F, -0.7F)
                .firstIntensity(0.6F)
                .secondDirection(-0.2F, 1.0F, 0.7F)
                .secondIntensity(0.6F)
                .ambient(0.4F)
                .backFacePolicy(DirectionalDiffuseState.BackFacePolicy.FLIP_ON_BACK_FACE)
                .build();
        CardinalLightingState cardinalLighting = CardinalLightingState.objectSpace(
                0.6F, 0.6F, 0.5F, 1.0F, 0.8F, 0.8F);
        InstanceRenderState primitiveRenderState = InstanceRenderState.builder()
                .surfaceMask(0x01)
                .overlayReceiverMask(0x01)
                .directionalDiffuse(directionalDiffuse)
                .build();
        InstanceRenderState cardinalRenderState = InstanceRenderState.builder()
                .cardinalLighting(cardinalLighting)
                .build();
        PrimitiveInstance primitive = PrimitiveInstance.builder(mesh.id())
                .renderState(primitiveRenderState)
                .build();
        FramePrimitiveBatch primitiveBatch = FramePrimitiveBatch.of(java.util.List.of(primitive));
        SceneLight light = SceneLight.directional(6L, 0.0F, -1.0F, 0.0F).build();
        EnvironmentState.Medium medium = EnvironmentState.Medium.builder()
                .extinction(0.2F, 0.1F, 0.05F)
                .scattering(0.01F, 0.02F, 0.03F)
                .density(1.0F)
                .indexOfRefraction(1.33F)
                .build();
        EnvironmentState environment = EnvironmentState.builder()
                .skyRadiance(0.1F, 0.2F, 0.3F)
                .ambientIntensity(0.25F)
                .sunDirection(0.0F, 1.0F, 0.0F)
                .sunRadiance(1.0F, 0.9F, 0.8F)
                .sunIntensity(2.0F)
                .cameraMedium(medium)
                .build();
        LightmapState lightmap = new LightmapState(1L, new int[LightmapState.ENTRY_COUNT]);
        DistanceFogState fog = DistanceFogState.builder()
                .color(0.1F, 0.2F, 0.3F)
                .opacity(0.5F)
                .sphericalRange(1.0F, 64.0F)
                .cylindricalRange(1.0F, 96.0F)
                .build();
        CameraState camera = CameraState.lookAt(0, 0, 0, 0, 0, -1).build();
        RenderFrameRequest frame = RenderFrameRequest.builder(1L, 16, 16, camera)
                .minimumSceneRevision(0L)
                .environment(environment)
                .lightmap(lightmap)
                .fog(fog)
                .primitiveBatch(primitiveBatch)
                .build();
        VulkanFrameInterop.FramePollResult notReady = VulkanFrameInterop.FrameNotReady.INSTANCE;

        int expectedPackedLight = 15 | SceneInstance.MAX_LIGHT_COORDINATE << 16;
        require(texture.rgba8().isReadOnly(), "TextureAsset did not retain immutable pixels");
        require(masked.blendMode() == MaterialAsset.BlendMode.MASKED,
                "masked material contract diverged");
        require(translucent.blendMode() == MaterialAsset.BlendMode.TRANSLUCENT
                        && translucent.transmission() == 0.75F,
                "transmission material contract diverged");
        require(unlitOverlay.shadingModel() == MaterialAsset.ShadingModel.UNLIT
                        && unlitOverlay.surfaceOverlay().equals(overlay)
                        && overlay.enabled()
                        && overlay.compositionMode()
                        == SurfaceOverlayState.CompositionMode.MULTIPLY,
                "surface-overlay/unlit contract diverged");
        require(mesh.vertexCount() == 3 && mesh.triangleMaterialIds().get(0) == masked.id(),
                "MeshAsset attribute/material contract diverged");
        require(instance.packedLight() == expectedPackedLight,
                "SceneInstance packed-light contract diverged");
        require(primitiveBatch.size() == 1
                        && primitiveBatch.primitives().getFirst().renderState()
                        .equals(primitiveRenderState)
                        && primitiveRenderState.directionalDiffuse().equals(directionalDiffuse)
                        && cardinalRenderState.cardinalLighting().equals(cardinalLighting)
                        && !cardinalRenderState.directionalDiffuse().enabled()
                        && !primitiveRenderState.cardinalLighting().enabled()
                        && cardinalLighting.coordinateSpace()
                        == CardinalLightingState.CoordinateSpace.OBJECT
                        && directionalDiffuse.coordinateSpace()
                        == DirectionalDiffuseState.CoordinateSpace.WORLD
                        && directionalDiffuse.backFacePolicy()
                        == DirectionalDiffuseState.BackFacePolicy.FLIP_ON_BACK_FACE,
                "frame-primitive/render-state contract diverged");
        require(light.type() == SceneLight.Type.DIRECTIONAL,
                "SceneLight contract diverged");
        require(frame.environment().cameraMedium().equals(medium)
                        && frame.lightmap().revision() == 1L
                        && frame.fog().opacity() == 0.5F
                        && frame.primitiveBatch().equals(primitiveBatch),
                "RenderFrameRequest environment contract diverged");
        require(notReady == VulkanFrameInterop.FrameNotReady.INSTANCE,
                "Vulkan frame-interop result contract diverged");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}

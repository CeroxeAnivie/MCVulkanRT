package top.ceroxe.mcvulkanrt.renderer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.MinecraftLighting;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;
import top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer;
import top.ceroxe.mcvulkanrt.lighting.NativeLightmapResponse;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** OPAQUE material, unchanged production ray flags, retained BLAS/TLAS versus real instance removal. */
@Tag("native")
class InactiveTerrainCacheGpuTest {
    private enum Light { BLOCK, SUN, MOON, DYNAMIC }

    @Test void opaqueInactiveBlockCacheMatchesPhysicalRemovalForEveryPixel() throws Exception { check(Light.BLOCK); }
    @Test void opaqueInactiveSunCacheMatchesPhysicalRemovalForEveryPixel() throws Exception { check(Light.SUN); }
    @Test void opaqueInactiveMoonCacheMatchesPhysicalRemovalForEveryPixel() throws Exception { check(Light.MOON); }
    @Test void opaqueInactiveDynamicCacheMatchesPhysicalRemovalForEveryPixel() throws Exception { check(Light.DYNAMIC); }

    private static void check(Light light) throws Exception {
        var program = SceneShaderProgram.builder()
                .shader(ShaderStage.RAY_GENERATION, source("terrain_shadow.rgen"))
                .shader(ShaderStage.RAY_MISS, source("terrain_shadow.rmiss"))
                .shader(ShaderStage.RAY_CLOSEST_HIT, source("terrain_shadow.rchit"))
                .shader(ShaderStage.RAY_ANY_HIT, source("terrain_shadow.rahit"))
                .dataBindingCount(4).build();
        try (var renderer = Renderer.open(TerrainRenderer.configuration().copyBuilder().sceneShaders(program).build())) {
            boolean sky = light == Light.SUN || light == Light.MOON;
            float block = light == Light.BLOCK ? 1 : 0, skylight = sky ? 1 : 0;
            var receiver = MeshAsset.builder(1, new float[]{-5,-5,0, 5,-5,0, 5,5,0, -5,5,0},
                    new int[]{0,1,2,2,3,0}, new long[]{1,1})
                    .lightmapCoordinates(new float[]{block,skylight, block,skylight, block,skylight, block,skylight}).build();
            var blocker = MeshAsset.triangles(2, new float[]{-1.8f,-2,1, -.4f,-2,1, -.4f,2,1, -1.8f,2,1},
                    new int[]{0,1,2,2,3,0}, 1);
            var surfaces = new SurfaceVisibility();
            int receiverKey = surfaces.allocate(), blockerKey = surfaces.allocate();
            var blockerInstance = SceneInstance.builder(2,2).visibilityMask(2).renderState(InstanceRenderState.builder().objectMask(blockerKey).build()).build();
            long revision = renderer.apply(SceneTransaction.builder(1)
                    .upsert(MaterialAsset.builder(1).blendMode(MaterialAsset.BlendMode.OPAQUE).doubleSided(false).build())
                    .upsert(receiver).upsert(blocker)
                    .upsert(SceneInstance.builder(1,1).visibilityMask(3).renderState(InstanceRenderState.builder().objectMask(receiverKey).build()).build())
                    .upsert(blockerInstance).build()).acceptedSceneRevision();
            var lights = new BlockLightIndex();
            if (light == Light.BLOCK) lights.set(-3,0,2,15);
            var dynamic = new DynamicLightBuffer(); dynamic.begin();
            if (light == Light.DYNAMIC) dynamic.add(-3,.5,2,15,0xffffff,.1f);
            if (light == Light.MOON) dynamic.moon(-.70710677f,0,.70710677f,1);
            var environment = EnvironmentState.builder().sunDirection(.70710677f,0,-.70710677f).sunIntensity(light == Light.SUN ? 1 : 0).build();
            var camera = CameraState.lookAt(0,0,4,0,0,0).build();
            var blockData = new ResourceData(ByteBuffer.wrap(lights.pack().bytes()).order(ByteOrder.LITTLE_ENDIAN));
            var dynamicData = dynamic.finish(null);
            var nativeResponse = light == Light.DYNAMIC ? dynamicResponse() : MinecraftLighting.response();
            long sequence = 0;
            surfaces.begin(); surfaces.select(receiverKey,1); surfaces.select(blockerKey,-1);
            var activeData = List.of(blockData,surfaces.finish(),dynamicData,nativeResponse);
            var active = FrameDelivery.render(renderer, RenderFrameRequest.builder(++sequence,32,32,camera)
                    .minimumSceneRevision(revision).environment(environment).shaderData(activeData).build(), Duration.ofSeconds(30));
            assertEquals(revision,active.renderedSceneRevision());
            byte[] activePixels = pixels(active);
            // Keep the identical API scene generation: the cache transition only publishes shader data.
            surfaces.begin(); surfaces.select(receiverKey,1);
            var inactiveData = List.of(blockData,surfaces.finish(),dynamicData,nativeResponse);
            var inactive = FrameDelivery.render(renderer, RenderFrameRequest.builder(++sequence,32,32,camera)
                    .minimumSceneRevision(revision).environment(environment).shaderData(inactiveData).build(), Duration.ofSeconds(30));
            assertEquals(revision,inactive.renderedSceneRevision());
            byte[] inactivePixels = pixels(inactive);
            revision = renderer.apply(SceneTransaction.builder(revision+1).removeInstance(2).build()).acceptedSceneRevision();
            var removed = FrameDelivery.render(renderer, RenderFrameRequest.builder(++sequence,32,32,camera)
                    .minimumSceneRevision(revision).environment(environment).shaderData(inactiveData).build(), Duration.ofSeconds(30));
            assertEquals(revision,removed.renderedSceneRevision());
            byte[] removedPixels = pixels(removed);
            assertFalse(Arrays.equals(activePixels,removedPixels),light+" fixture must actually cast a visible shadow");
            assertArrayEquals(removedPixels,inactivePixels,light+" inactive OPAQUE cache must match physical TLAS removal");
            revision = renderer.apply(SceneTransaction.builder(revision+1).upsert(blockerInstance).build()).acceptedSceneRevision();
            var restored = FrameDelivery.render(renderer, RenderFrameRequest.builder(++sequence,32,32,camera)
                    .minimumSceneRevision(revision).environment(environment).shaderData(activeData).build(), Duration.ofSeconds(30));
            assertEquals(revision,restored.renderedSceneRevision());
            assertArrayEquals(activePixels,pixels(restored),light+" reactivated cache must restore exact shadow pixels");
            System.out.println("OPAQUE_INACTIVE_CACHE_EXACT_PIXELS_OK light="+light+" comparedPixels=2048 retainedSceneGeneration=1 restored=1");
        }
    }

    private static byte[] pixels(FrameSnapshot frame) {
        var pixels = frame.pixels().duplicate();
        byte[] bytes = new byte[pixels.remaining()]; pixels.get(bytes); return bytes;
    }
    private static ResourceData dynamicResponse() {
        // Same unsaturated native response proven by VisualCorrectnessSmokeTest.
        var parameters = new NativeLightmapResponse.Parameters(1,1,1,1,0,1,1,1,
                .04f,.04f,.04f,0,0,0,1,1,1,0);
        float[] values = NativeLightmapResponse.table(parameters);
        var bytes = ByteBuffer.allocate(16+values.length*4).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(0x4d434c4d).putInt(16).putInt(16).putInt(0);
        for (float value : values) bytes.putFloat(value);
        bytes.flip(); return new ResourceData(bytes);
    }
    private static String source(String name) throws IOException {
        String result;
        try (var stream = InactiveTerrainCacheGpuTest.class.getClassLoader().getResourceAsStream("assets/mcvulkanrt/rt/"+name)) {
            if (stream == null) throw new IOException("Missing production shader: "+name);
            result = new String(stream.readAllBytes(),StandardCharsets.UTF_8);
        }
        for (String include : new String[]{"terrain_payload.glsl","terrain_surfaces.glsl","terrain_lightmap.glsl","terrain_coverage.glsl"}) {
            String directive = "#include "+(char)34+include+(char)34;
            if (result.contains(directive)) result = result.replace(directive,source(include));
        }
        return result;
    }
}

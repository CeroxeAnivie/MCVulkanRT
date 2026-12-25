package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.List;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;
import top.ceroxe.mcvulkanrt.bridge.AtlasReader;
import top.ceroxe.mcvulkanrt.bridge.AtlasTestAccess;
import top.ceroxe.mcvulkanrt.bridge.TerrainFrame;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("native")
class ShadowShadersTest {
    private static int decoded(FrameSnapshot frame) {
        int code=Byte.toUnsignedInt(frame.pixels().get((16*32+16)*4));
        return (int)Math.round(255*(code<=128 ? code/128.0 : Math.pow(2,(code-128)*Math.log(255)/Math.log(2)/127.0)));
    }
    private static double gain(FrameSnapshot frame,int channel) {
        int code=Byte.toUnsignedInt(frame.pixels().get((16*32+16)*4+channel));
        return code<=128 ? code/128.0 : Math.pow(2,(code-128)*Math.log(255)/Math.log(2)/127.0);
    }
    @Test void coloredDynamicLightIlluminatesDarkTerrainAndRespectsTheActualBlocker() throws Exception {
        try(var renderer=NativeTestRenderer.open(TerrainRenderer.configuration())) {
            var receiver=MeshAsset.triangles(1,new float[]{-5,-5,0,5,-5,0,5,5,0,-5,5,0},new int[]{0,1,2,2,3,0},1);
            var blocker=MeshAsset.triangles(2,new float[]{-1.8f,-2,1,-.4f,-2,1,-.4f,2,1,-1.8f,2,1},new int[]{0,1,2,2,3,0},1);
            long revision=renderer.apply(SceneTransaction.builder(1).upsert(MaterialAsset.builder(1).doubleSided(true).build())
                    .upsert(receiver).upsert(blocker).upsert(SceneInstance.builder(1,1).visibilityMask(3).build())
                    .upsert(SceneInstance.builder(2,2).visibilityMask(3).build()).build()).acceptedSceneRevision();
            var camera=CameraFrame.create(1,32,32,new Matrix4f().setPerspective((float)Math.toRadians(65),1,1000,.05f,true),new Matrix4f(),0,0,4);
            var projection=ExactProjectionState.builder(32,32).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                    .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                    .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE).cameraToWorld(camera.cameraToWorld())
                    .clipFromView(camera.projection()).build();
            var staticData=new ResourceData(ByteBuffer.wrap(new BlockLightIndex().pack().bytes()).order(ByteOrder.LITTLE_ENDIAN));
            var dynamic=new top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer();
            byte[] stable = null;
            for(int phase=0;phase<8;phase++) {
                if(phase==1) revision=renderer.apply(SceneTransaction.builder(2).removeInstance(2).build()).acceptedSceneRevision();
                dynamic.begin();
                if(phase==5) assertFalse(dynamic.addObserved(this,0,0,0,Float.NaN,0xffffff,0));
                if(phase!=4) dynamic.add(-3,.5,2,15,phase==2?0x0000ff:0xff0000,.1f);
                // Phase 3 moves the light away without a scene revision; 4 retires it.
                if(phase==3) { dynamic.begin(); dynamic.add(-300,.5,2,15,0xff0000,.1f); }
                var request=NativeTestFrame.builder(phase+1,32,32,CameraState.exactProjection(projection)).minimumSceneRevision(revision)
                        .lightingInputs(List.of(staticData,SurfaceVisibility.defaults(),dynamic.finish(null), top.ceroxe.mcvulkanrt.bridge.MinecraftLighting.response())).build();
                var frame=FrameDelivery.render(renderer,request,Duration.ofSeconds(30));
                double red=gain(frame,0),green=gain(frame,1),blue=gain(frame,2);
                if(phase==1 || phase>=5) { assertTrue(red>5,"New light must illuminate a receiver with zero native block light"); assertEquals(1,blue,.01); }
                else if(phase==2) { assertTrue(blue>5); assertEquals(1,red,.01); }
                else { assertEquals(1,red,.01,"Blocked, distant and removed lights must not illuminate the receiver"); assertEquals(1,blue,.01); }
                assertEquals(1,green,.01);
                if(phase>=5) {
                    var pixels=new byte[frame.pixels().remaining()];frame.pixels().duplicate().get(pixels);
                    if(stable!=null) assertArrayEquals(stable,pixels,"Unchanged valid lights must not alternate after a rejected observation");
                    stable=pixels;
                }
            }
            var skyReceiver=MeshAsset.builder(1,new float[]{-5,-5,0,5,-5,0,5,5,0,-5,5,0},new int[]{0,1,2,2,3,0},new long[]{1,1})
                    .lightmapCoordinates(new float[]{0,1,0,1,0,1,0,1}).build();
            revision=renderer.apply(SceneTransaction.builder(3).upsert(skyReceiver)
                    .upsert(SceneInstance.builder(2,2).visibilityMask(3).build()).build()).acceptedSceneRevision();
            dynamic.begin();dynamic.moon(-.83205f,0,.5547f,1);
            var moonFrame=FrameDelivery.render(renderer,NativeTestFrame.builder(9,32,32,CameraState.exactProjection(projection))
                    .minimumSceneRevision(revision).lightingInputs(List.of(staticData,SurfaceVisibility.defaults(),dynamic.finish(null), top.ceroxe.mcvulkanrt.bridge.MinecraftLighting.response())).build(),Duration.ofSeconds(30));
            assertTrue(gain(moonFrame,2)<.9,"Lunar direct light must trace the actual blocker");
            assertTrue(gain(moonFrame,0)>gain(moonFrame,2),"Lunar obstruction must retain its blue spectral weighting");
            System.out.println("V4_GPU_COLOR_DYNAMIC_OCCLUSION_MOVE_RETIRE_OK");
        }
    }
    @Test void texturedTranslucentBlockerFiltersColoredEmissiveLight() throws Exception {
        try (var renderer = NativeTestRenderer.open(TerrainRenderer.configuration()); var atlas=new AtlasReader()) {
            var receiver = MeshAsset.triangles(1, new float[]{-5,-5,0, 5,-5,0, 5,5,0, -5,5,0},
                    new int[]{0,1,2, 2,3,0}, 1);
            // The blocker intersects the light ray, but is excluded from primary rays.
            byte[] red={(byte)255,0,0,102};
            var tile=AtlasTestAccess.stage(atlas,20,1,red,red,
                Identifier.fromNamespaceAndPath("minecraft","block/red_stained_glass"),null).left();
            var blocker=TerrainAttributePublicationTest.quad(ChunkSectionLayer.TRANSLUCENT,
                new float[]{-1.8f,-2,1,-.4f,-2,1,-.4f,2,1,-1.8f,2,1},.25f,.5f);
            var terrain=new TerrainFrame(1,true,List.of(blocker.section(0,0,0,1)));
            var filteredScene=SceneTransaction.builder(2);
            AtlasTestAccess.selectTerrain(atlas,terrain);
            assertTrue(atlas.publish(filteredScene));
            assertTrue(new RetainedTerrainScene().synchronize(terrain,atlas,filteredScene));
            var tinted=filteredScene.build();
            var optical=tinted.upserts().materials().stream().filter(m->m.id()==tile.transmissiveMaterialId()).findFirst().orElseThrow();
            var transmission=tinted.upserts().textures().stream().filter(t->t.id()==optical.baseColorTextureId()).findFirst().orElseThrow();
            assertEquals(TextureAsset.ColorSpace.SRGB,transmission.colorSpace());
            // The shader receives the published, quantized sRGB texture, not
            // the unquantized optical density and not the vanilla texel alpha.
            var texel=transmission.rgba8();
            assertEquals(255,Byte.toUnsignedInt(texel.get(3)));
            double[] expected={srgbTransmission(texel.get(0)),srgbTransmission(texel.get(1)),srgbTransmission(texel.get(2))};
            assertEquals(faceSrgbCode(.93),Byte.toUnsignedInt(texel.get(0)),"Published single-face red calibration");
            assertEquals(faceSrgbCode(.07),Byte.toUnsignedInt(texel.get(1)),"Published single-face green calibration");
            assertEquals(expected[1],expected[2]);
            var indexMatched=optical.toBuilder().indexOfRefraction(1f).build();
            var highIndex=optical.toBuilder().indexOfRefraction(2.4f).build();
            var opaque=MaterialAsset.builder(tile.transmissiveMaterialId()).doubleSided(true).build();
            var camera = CameraState.lookAt(0, 0, 4, 0, 0, 0).build();
            var staticData = new ResourceData(ByteBuffer.wrap(new BlockLightIndex().pack().bytes()).order(ByteOrder.LITTLE_ENDIAN));
            var dynamic = new top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer();
            dynamic.begin();
            dynamic.add(-3, .5, 2, 15, 0xff99cc, .1f);
            var lighting = List.of(staticData, SurfaceVisibility.defaults(), dynamic.finish(null));

            var scenes = List.of(
                    SceneTransaction.builder(1).upsert(MaterialAsset.builder(1).build()).upsert(receiver)
                            .upsert(SceneInstance.builder(1, 1).visibilityMask(1).build()).build(),
                    tinted,
                    SceneTransaction.builder(3).upsert(indexMatched).build(),
                    SceneTransaction.builder(4).upsert(highIndex).build(),
                    SceneTransaction.builder(5).upsert(opaque).build());
            double[][] gains = new double[scenes.size()][3];
            for (int phase = 0; phase < scenes.size(); phase++) {
                long revision = renderer.apply(scenes.get(phase)).acceptedSceneRevision();
                var request = NativeTestFrame.builder(phase + 1, 32, 32, camera)
                        .minimumSceneRevision(revision).lightingInputs(lighting).build();
                // Read the real native plane before logarithmic UNORM8 gain
                // encoding: one compact code step can exceed this regression's tolerance.
                var frame = renderer.render(request, Duration.ofSeconds(30), NativeLightingPlan.Encoding.HDR_FLOAT16);
                assertEquals(revision, frame.renderedSceneRevision());
                for (int channel = 0; channel < 3; channel++) gains[phase][channel] = frame.pixels().getFloat(((16*32+16)*4+channel)*Float.BYTES);
            }

            double[] clear = gains[0], filtered = gains[1], blocked = gains[4];
            for(int channel=0;channel<3;channel++)
                assertEquals(expected[channel],(gains[2][channel]-1)/(clear[channel]-1),.015,
                        "Index matching removes reflection but not dye absorption, channel "+channel);
            double retainedHighIndex=(gains[3][0]-1)/(gains[2][0]-1);
            assertTrue(retainedHighIndex>.70&&retainedHighIndex<.85,"Fresnel reflection applies across the glass face: "+retainedHighIndex);
            String[] channels = {"red", "green", "blue"};
            for (int channel = 0; channel < channels.length; channel++) {
                String color = channels[channel];
                assertTrue(clear[channel] > 5, "Unblocked emitter must contribute " + color + ": " + clear[channel]);
                assertEquals(1, blocked[channel], .01, "Opaque blocker must fully shadow " + color);
                double retained = (filtered[channel] - 1) / (clear[channel] - 1);
                if (channel == 0) assertTrue(retained > .85, "Red texture must retain red illumination: " + retained);
                else assertEquals(expected[channel]*((filtered[0]-1)/(clear[0]-1))/expected[0],retained,.02,
                        "The glass must filter " + color + " across the whole face");
            }
        }
    }
    private static int faceSrgbCode(double unitColorTransmission) {
        // Density is 2/3 of the original unit value, split between two faces.
        return (int)Math.round(255*(1.055*Math.pow(Math.cbrt(unitColorTransmission),1/2.4)-.055));
    }
    private static double srgbTransmission(byte encoded) {
        double s=Byte.toUnsignedInt(encoded)/255.;
        return s<=.04045?s/12.92:Math.pow((s+.055)/1.055,2.4);
    }
    @Test void publishedProgramTracesLocalOcclusionAndReceivesUpdatedData() throws Exception {
        try (var renderer = NativeTestRenderer.open(TerrainRenderer.configuration())) {
            // Camera sees a receiver at z=0. A side blocker crosses the ray to the emitter,
            // while leaving the center camera ray clear.
            var material = MaterialAsset.builder(1).doubleSided(false).build();
            var surface = MeshAsset.builder(1, new float[]{-5,-5,0, 5,-5,0, 5,5,0, -5,5,0},
                    new int[]{0,1,2, 2,3,0}, new long[]{1,1})
                    .lightmapCoordinates(new float[]{1,0, 1,0, 1,0, 1,0}).build();
            var blocker = MeshAsset.triangles(2, new float[]{-1.8f,-2,1, -.4f,-2,1, -.4f,2,1, -1.8f,2,1},
                    new int[]{0,1,2, 2,3,0}, 1);
            var backFace = MeshAsset.triangles(3, new float[]{-5,-5,3, 5,-5,3, 5,5,3, -5,5,3},
                    new int[]{2,1,0, 0,3,2}, 1);
            long revision = renderer.apply(SceneTransaction.builder(1).upsert(material).upsert(surface).upsert(blocker).upsert(backFace)
                    .upsert(SceneInstance.builder(1, 1).visibilityMask(3)
                            .build())
                    .upsert(SceneInstance.builder(2, 2).visibilityMask(3).build())
                    .upsert(SceneInstance.builder(3, 3).visibilityMask(1).build()).build()).acceptedSceneRevision();
            renderer.surfaceKey(1,1);
            var camera = CameraFrame.create(1, 32, 32,
                    new Matrix4f().setPerspective((float)Math.toRadians(65), 1, 1000, .05f, true),
                    new Matrix4f(), 0, 0, 4);
            var projection = ExactProjectionState.builder(32,32)
                    .matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                    .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                    .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                    .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
            var lights = new BlockLightIndex();
            var surfaces = new SurfaceVisibility();
            int receiverKey = surfaces.allocate();
            surfaces.begin(); surfaces.select(receiverKey, 1);
            var surfaceData = surfaces.finish();
            int[] center = new int[3];
            for (int i = 0; i < 3; i++) {
                if (i == 1) lights.set(-3, 0, 2, 15);
                if (i == 2) lights.clear();
                var data = new ResourceData(ByteBuffer.wrap(lights.pack().bytes()).order(ByteOrder.LITTLE_ENDIAN));
                var request = NativeTestFrame.builder(i + 1, 32, 32, CameraState.exactProjection(projection))
                        .minimumSceneRevision(revision).lightingInputs(List.of(data, surfaceData, top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer.empty(), top.ceroxe.mcvulkanrt.bridge.MinecraftLighting.response())).build();
                var frame = FrameDelivery.render(renderer, request, Duration.ofSeconds(30));
                assertEquals(revision, frame.renderedSceneRevision());
                center[i] = decoded(frame);
            }
            assertEquals(255, center[0], "No emitters must preserve native lighting");
            assertTrue(center[1] < 100, "An actual blocker must darken the receiver: " + center[1]);
            assertEquals(255, center[2], "Removed source must not leave stale application data");
            lights.set(-3, 0, 2, 15);
            for (int i = 0; i < 2; i++) {
                surfaces.begin();
                if (i == 0) surfaces.select(receiverKey, .5f);
                var selection = NativeTestFrame.builder(4 + i, 32, 32, CameraState.exactProjection(projection))
                        .minimumSceneRevision(revision).lightingInputs(List.of(new ResourceData(
                                ByteBuffer.wrap(lights.pack().bytes()).order(ByteOrder.LITTLE_ENDIAN)), surfaces.finish(), top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer.empty(), top.ceroxe.mcvulkanrt.bridge.MinecraftLighting.response())).build();
                var frame = FrameDelivery.render(renderer, selection, Duration.ofSeconds(30));
                int value = decoded(frame);
                assertEquals(revision, frame.renderedSceneRevision(), "Selection/fade must not revise scene geometry");
                if (i == 0) assertTrue(value > 120 && value < 150, "Half fade must preserve shadow strength: " + value);
                else assertEquals(255, value, "Hidden receiver must be ignored by the actual primary RT ray");
            }
            // Replacing geometry under a stable section identity must update the actual BLAS,
            // without rewriting the unchanged instance. Then restore it before retirement.
            var movedBlocker = MeshAsset.triangles(2, new float[]{10,-2,1, 12,-2,1, 12,2,1, 10,2,1},
                    new int[]{0,1,2, 2,3,0}, 1);
            for (int i = 0; i < 2; i++) {
                revision = renderer.apply(SceneTransaction.builder(2 + i).upsert(i == 0 ? movedBlocker : blocker)
                        .build()).acceptedSceneRevision();
                var replacement = NativeTestFrame.builder(6 + i, 32, 32, CameraState.exactProjection(projection))
                        .minimumSceneRevision(revision).lightingInputs(List.of(new ResourceData(
                                ByteBuffer.wrap(lights.pack().bytes()).order(ByteOrder.LITTLE_ENDIAN)), surfaceData, top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer.empty(), top.ceroxe.mcvulkanrt.bridge.MinecraftLighting.response())).build();
                var updated = FrameDelivery.render(renderer, replacement, Duration.ofSeconds(30));
                int value = decoded(updated);
                assertEquals(revision, updated.renderedSceneRevision());
                if (i == 0) assertTrue(value > 150, "Stable-ID geometry move must uncover receiver: " + value);
                else assertTrue(value < 100, "Stable-ID geometry restore must block receiver: " + value);
            }
            revision = renderer.apply(SceneTransaction.builder(4).removeInstance(2).removeMesh(2).build()).acceptedSceneRevision();
            var request = NativeTestFrame.builder(8, 32, 32, CameraState.exactProjection(projection))
                    .minimumSceneRevision(revision).lightingInputs(List.of(new ResourceData(
                            ByteBuffer.wrap(lights.pack().bytes()).order(ByteOrder.LITTLE_ENDIAN)), surfaceData, top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer.empty(), top.ceroxe.mcvulkanrt.bridge.MinecraftLighting.response())).build();
            var unblocked = FrameDelivery.render(renderer, request, Duration.ofSeconds(30));
            assertTrue(decoded(unblocked) > 150,
                    "Removing the actual blocker must restore direct local illumination");
            System.out.println("PUBLIC_SCENE_LOCAL_OCCLUSION_OK: " + java.util.Arrays.toString(center));
        }
    }
}

package top.ceroxe.mcvulkanrt.renderer;

import java.nio.*;
import java.time.Duration;
import java.util.*;
import org.joml.Matrix4f;
import org.junit.jupiter.api.*;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;
import top.ceroxe.mcvulkanrt.lighting.*;
import top.ceroxe.mcvulkanrt.medium.*;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("native")
class LabelledMediumTest {
    private static final int W=48,H=48;
    private static final List<MediumProfile> PROFILES=List.of(MediumProfile.AIR,
            new MediumProfile(.2f,.4f,.8f,0,0,0,0,0,0,1,0,0),MediumProfile.water(0x3f76e4),MediumProfile.GLASS,
            new MediumProfile(0,0,0,0,0,0,0,0,0,1.5f,0,0));
    private static MediumGeometry.Cell cube(int id) {return new MediumGeometry.Cell(List.of(new MediumGeometry.Box(0,0,0,1,1,1,id)));}
    private long sequence;
    private FrameSnapshot render(Renderer renderer,long revision,boolean boundaries,double z,List<MediumProfile> profiles) throws Exception {
        return render(renderer,revision,boundaries,z,profiles,W,H,0,EnvironmentState.builder().skyRadiance(.3f,.5f,.8f).sunIntensity(0).build());
    }
    private FrameSnapshot render(Renderer renderer,long revision,boolean boundaries,double z,List<MediumProfile> profiles,int w,int h,int gi,EnvironmentState environment) throws Exception {
        var camera=CameraFrame.create(1,w,h,new Matrix4f().setPerspective((float)Math.toRadians(50),(float)w/h,1000,.05f,true),new Matrix4f(),.5,.5,z);
        return renderCamera(renderer,revision,boundaries,profiles,w,h,gi,environment,camera);
    }
    private FrameSnapshot renderCamera(Renderer renderer,long revision,boolean boundaries,List<MediumProfile> profiles,int w,int h,int gi,EnvironmentState environment,CameraFrame camera) throws Exception {
        var projection=ExactProjectionState.builder(w*4,h).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
        var options=MediumScene.pack(LightingOptions.production(new LightingQuality.Settings(1,gi,6,.35f)),MediumTransportOptions.balanced(),profiles,boundaries?1:0);
        var lights=new ResourceData(ByteBuffer.wrap(new BlockLightIndex().pack().bytes()).order(ByteOrder.LITTLE_ENDIAN));
        return FrameDelivery.render(renderer,RenderFrameRequest.builder(++sequence,w*4,h,CameraState.exactProjection(projection))
                .minimumSceneRevision(revision).environment(environment)
                .shaderData(List.of(lights,SurfaceVisibility.defaults(),DynamicLightBuffer.empty(),options)).build(),Duration.ofSeconds(30));
    }
    private static double channel(FrameSnapshot frame,int channel) {
        int value=Byte.toUnsignedInt(frame.pixels().get(((H/2)*W*4+W*3+W/2)*4+channel));
        return Math.pow(value/255.0,2)*16;
    }
    private static int alpha(FrameSnapshot frame) {return Byte.toUnsignedInt(frame.pixels().get(((H/2)*W*4+W*3+W/2)*4+3));}
    @Test void clippingSurfaceQueriesToTheNextInterfacePreservesAllFourPanels() throws Exception {
        String previous=System.getProperty("mcvulkanrt.unboundedOpticalSegments");
        String previousReference=System.getProperty("mcvulkanrt.referenceOpticalTraversal");
        try(var renderer=Renderer.open(TerrainRenderer.configuration())) {
            int[] indices={0,1,2,2,3,0};
            var water=MediumGeometry.build((x,y,z)->x==0&&y==0&&z==0?cube(2):MediumGeometry.Cell.AIR,0,0,0);
            var nestedCell=new MediumGeometry.Cell(List.of(new MediumGeometry.Box(0,0,0,1,1,.4,2),
                    new MediumGeometry.Box(0,0,.4,1,1,.6,3),new MediumGeometry.Box(0,0,.6,1,1,1,2)));
            var nested=MediumGeometry.build((x,y,z)->x==0&&y==0&&z==0?nestedCell:MediumGeometry.Cell.AIR,0,0,0);
            long revision=renderer.apply(SceneTransaction.builder(1).upsert(MaterialAsset.builder(1).doubleSided(true).build())
                    .upsert(MeshAsset.triangles(1,new float[]{-20,-20,-8,20,-20,-8,20,20,-8,-20,20,-8},indices,1))
                    .upsert(SceneInstance.builder(1,1).visibilityMask(3).build()).build()).acceptedSceneRevision();
            var atmosphere=EnvironmentState.Medium.builder().extinction(.003f,.004f,.005f).scattering(.002f,.003f,.004f)
                    .density(1).phaseAnisotropy(.55f).build();
            var environment=EnvironmentState.builder().skyRadiance(.3f,.5f,.8f).sunDirection(0,-.70710677f,-.70710677f)
                    .sunIntensity(1).cameraMedium(atmosphere).build();
            int comparisons=0;
            for(int state=0;state<5;state++) {
                boolean media=state!=0;
                if(state==1||state==2) revision=renderer.apply(SceneTransaction.builder(state+1)
                        .upsert((state==1?water:nested).asset(2,1)).upsert(SceneInstance.builder(2,2).visibilityMask(0x20).build()).build()).acceptedSceneRevision();
                if(state==3||state==4) {
                    // Receivers on either side of the original .002 interface tie range.
                    float z=state==3?.599f:.596f;
                    revision=renderer.apply(SceneTransaction.builder(state+1).upsert(MeshAsset.triangles(1,
                            new float[]{-20,-20,z,20,-20,z,20,20,z,-20,20,z},indices,1)).build()).acceptedSceneRevision();
                }
                for(double z:new double[]{4,.5,.9995}) {
                    System.setProperty("mcvulkanrt.unboundedOpticalSegments","true");
                    System.setProperty("mcvulkanrt.referenceOpticalTraversal","true");
                    var reference=render(renderer,revision,media,z,PROFILES,W,H,2,environment);
                    System.clearProperty("mcvulkanrt.unboundedOpticalSegments");
                    System.clearProperty("mcvulkanrt.referenceOpticalTraversal");
                    var bounded=render(renderer,revision,media,z,PROFILES,W,H,2,environment);
                    assertEquals(reference.pixels(),bounded.pixels(),"Segment clipping changed RGBA panels at state="+state+", cameraZ="+z);
                    comparisons++;
                }
            }
            System.out.println("OPTICAL_SEGMENT_EQUIVALENCE_OK: comparisons="+comparisons+",air,water,nested,inside,tieRange,GI2,scattering8");
        } finally {
            if(previous==null) System.clearProperty("mcvulkanrt.unboundedOpticalSegments");else System.setProperty("mcvulkanrt.unboundedOpticalSegments",previous);
            if(previousReference==null) System.clearProperty("mcvulkanrt.referenceOpticalTraversal");else System.setProperty("mcvulkanrt.referenceOpticalTraversal",previousReference);
        }
    }
    @Test void gpuUsesActualInsideOutsideLabelsAndBeerDistanceWithoutAContainmentStack() throws Exception {
        long start=System.nanoTime();
        try(var renderer=Renderer.open(TerrainRenderer.configuration())) {
            System.out.printf(Locale.ROOT,"NEW_MEDIUM_PIPELINE_OPEN_MS=%.3f%n",(System.nanoTime()-start)/1e6);
            long revision=renderer.apply(SceneTransaction.builder(1)
                    .upsert(MaterialAsset.builder(1).doubleSided(true).build())
                    .upsert(MeshAsset.triangles(1,new float[]{-5,-5,-1,5,-5,-1,5,5,-1,-5,5,-1},new int[]{0,1,2,2,3,0},1))
                    .upsert(SceneInstance.builder(1,1).visibilityMask(3).build()).build()).acceptedSceneRevision();
            assertEquals(0,alpha(render(renderer,revision,false,4,PROFILES)));
            var geometry=MediumGeometry.build((x,y,z)->x==0&&y==0&&z==0?cube(1):MediumGeometry.Cell.AIR,0,0,0);
            revision=renderer.apply(SceneTransaction.builder(2).upsert(geometry.asset(2,1)).upsert(SceneInstance.builder(2,2).visibilityMask(0x20).build()).build()).acceptedSceneRevision();
            var outside=render(renderer,revision,true,4,PROFILES);
            var inside=render(renderer,revision,true,.5,PROFILES);
            assertEquals(255,alpha(outside));assertEquals(255,alpha(inside));
            double[] coefficients={.2,.4,.8};
            for(int channel=0;channel<3;channel++) {
                double full=channel(outside,channel),half=channel(inside,channel);
                assertTrue(full>0&&half>full,"Camera inside must absorb only the remaining medium distance");
                assertEquals(Math.exp(-coefficients[channel]*.5),full/half,.07,"Beer distance ratio is wrong");
            }
            var water=MediumGeometry.build((x,y,z)->x==0&&y==0&&z==0?cube(2):MediumGeometry.Cell.AIR,0,0,0);
            revision=renderer.apply(SceneTransaction.builder(3).upsert(water.asset(2,1)).build()).acceptedSceneRevision();
            var waterImage=render(renderer,revision,true,4,PROFILES);
            var glass=MediumGeometry.build((x,y,z)->x==0&&y==0&&z==0?cube(3):MediumGeometry.Cell.AIR,0,0,0);
            revision=renderer.apply(SceneTransaction.builder(4).upsert(glass.asset(2,1)).build()).acceptedSceneRevision();
            var glassImage=render(renderer,revision,true,4,PROFILES);
            assertTrue(channel(waterImage,0)/channel(waterImage,2)<channel(glassImage,0)/channel(glassImage,2),"Water and glass must have different bulk chroma");
            var nested=new MediumGeometry.Cell(List.of(new MediumGeometry.Box(0,0,0,1,1,.4,2),
                    new MediumGeometry.Box(0,0,.4,1,1,.6,3),new MediumGeometry.Box(0,0,.6,1,1,1,2)));
            var nestedGeometry=MediumGeometry.build((x,y,z)->x==0&&y==0&&z==0?nested:MediumGeometry.Cell.AIR,0,0,0);
            revision=renderer.apply(SceneTransaction.builder(5).upsert(nestedGeometry.asset(2,1)).build()).acceptedSceneRevision();
            var nestedImage=render(renderer,revision,true,4,PROFILES);assertEquals(255,alpha(nestedImage));
            assertTrue(channel(nestedImage,2)>0,"Air-water-glass-water-air cannot disappear");
            revision=renderer.apply(SceneTransaction.builder(6).removeInstance(2).removeMesh(2).build()).acceptedSceneRevision();
            assertEquals(0,alpha(render(renderer,revision,false,4,PROFILES)),"Retired medium must not affect the next frame");
            System.out.printf(Locale.ROOT,"LABELLED_MEDIUM_GPU_OK: beerRGB,insideCamera,waterVsGlass,nested,retirement; gpu=%s%n",renderer.diagnostics().frameGpuTiming());
            var environment=EnvironmentState.builder().skyRadiance(.3f,.5f,.8f).sunDirection(0,-.70710677f,-.70710677f).sunIntensity(1).build();
            long sceneRevision=6;
            boolean mediumInstalled=false;
            for(String lane:List.of("air","offscreen-water","visible-water","nested-water-glass","rain")) {
                boolean needsMedium=!lane.equals("air")&&!lane.equals("rain");
                var transaction=SceneTransaction.builder(++sceneRevision);
                if(!needsMedium&&mediumInstalled) transaction.removeInstance(2).removeMesh(2);
                else if(needsMedium) transaction.upsert((lane.equals("nested-water-glass")?nestedGeometry:water).asset(2,1))
                        .upsert(SceneInstance.builder(2,2).visibilityMask(0x20).transform(lane.equals("offscreen-water")?
                                new AffineTransform(new float[]{1,0,0,100,0,1,0,0,0,0,1,0}):AffineTransform.identity()).build());
                if(needsMedium||mediumInstalled) revision=renderer.apply(transaction.build()).acceptedSceneRevision();
                mediumInstalled=needsMedium;
                var env=lane.equals("rain")?environment.toBuilder().cameraMedium(EnvironmentState.Medium.builder()
                        .extinction(.003f,.003f,.003f).scattering(.0027f,.0027f,.0027f).density(1).build()).build():environment;
                render(renderer,revision,!lane.equals("air")&&!lane.equals("rain"),4,PROFILES,960,540,2,env);
                var before=renderer.diagnostics().frameGpuTiming();
                for(int i=0;i<8;i++) render(renderer,revision,!lane.equals("air")&&!lane.equals("rain"),4,PROFILES,960,540,2,env);
                var after=renderer.diagnostics().frameGpuTiming();
                double gpu=(after.averageTotalNanos()*(double)after.completedSamples()-before.averageTotalNanos()*(double)before.completedSamples())
                        /(after.completedSamples()-before.completedSamples())/1e6;
                System.out.printf(Locale.ROOT,"LABELLED_MEDIUM_COST: %s gpuMs=%.4f, samples=%d, extent=960x540, giSamples=2%n",lane,gpu,after.completedSamples()-before.completedSamples());
            }
        }
    }
    @Test void refractionMovesTheReceiverBySnellsLawAndInternalReflectionDoesNotLeakThroughTheSlab() throws Exception {
        try(var renderer=Renderer.open(TerrainRenderer.configuration())) {
            var slab=MediumGeometry.build((x,y,z)->x>=0&&x<16&&y>=0&&y<16&&z==0?cube(4):MediumGeometry.Cell.AIR,0,0,0);
            int[] indices={0,1,2,2,3,0};
            long revision=renderer.apply(SceneTransaction.builder(1).upsert(MaterialAsset.builder(1).doubleSided(true).baseColorRgba8(0xff0000ff).build())
                    .upsert(MaterialAsset.builder(2).doubleSided(true).baseColorRgba8(0xffff0000).build())
                    .upsert(MeshAsset.triangles(1,new float[]{-10,-10,-1,5.77f,-10,-1,5.77f,20,-1,-10,20,-1},indices,1))
                    .upsert(MeshAsset.triangles(2,new float[]{5.77f,-10,-1,30,-10,-1,30,20,-1,5.77f,20,-1},indices,2))
                    .upsert(slab.asset(3,1)).upsert(SceneInstance.builder(1,1).visibilityMask(3).build())
                    .upsert(SceneInstance.builder(2,2).visibilityMask(3).build()).upsert(SceneInstance.builder(3,3).visibilityMask(0x20)
                            .transform(new AffineTransform(new float[]{100,0,0,0,0,1,0,0,0,0,1,0})).build())
                    .build()).acceptedSceneRevision();
            var environment=EnvironmentState.builder().skyRadiance(0,0,0).sunIntensity(0).build();
            var refractedCamera=CameraFrame.create(1,W,H,new Matrix4f().setPerspective((float)Math.toRadians(50),1,1000,.05f,true),
                    new Matrix4f().rotateY((float)Math.toRadians(30)),3,8,4);
            var refracted=renderCamera(renderer,revision,true,PROFILES,W,H,0,environment,refractedCamera);
            assertEquals(255,alpha(refracted));assertTrue(channel(refracted,0)>.5&&channel(refracted,2)<.05,
                    "Snell refraction must reach the red receiver; a straight ray reaches the blue receiver");
            var tirCamera=CameraFrame.create(1,W,H,new Matrix4f().setPerspective((float)Math.toRadians(50),1,1000,.05f,true),
                    new Matrix4f().rotateY((float)Math.toRadians(60)),3,8,.5);
            var tir=renderCamera(renderer,revision,true,PROFILES,W,H,0,environment,tirCamera);
            assertEquals(255,alpha(tir));assertTrue(channel(tir,0)<.02&&channel(tir,2)<.02,"Above-critical-angle rays cannot leak through the slab into the lit receiver");
            System.out.println("LABELLED_MEDIUM_SNELL_AND_TIR_OK");
        }
    }
}

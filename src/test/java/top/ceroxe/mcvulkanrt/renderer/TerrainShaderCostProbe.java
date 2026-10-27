package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import org.joml.Matrix4f;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;
import top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer;
import top.ceroxe.rt.renderer.api.*;

/** Separates MC-owned shader cost from world generation, rasterization and geometry capture. */
public final class TerrainShaderCostProbe {
    public static void main(String[] args) throws Exception {
        int width=960,height=540;long sequence=0;
        var camera=CameraFrame.create(1,width,height,new Matrix4f().setPerspective((float)Math.toRadians(65),width/(float)height,1000,.05f,true),
                new Matrix4f().rotationX(.5f),0,6,6);
        var projection=ExactProjectionState.builder(width*4,height).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
        var staticLights=new ResourceData(ByteBuffer.wrap(new BlockLightIndex().pack().bytes()));
        var dynamic=new DynamicLightBuffer();dynamic.begin();dynamic.add(0,1,0,15,0xffc080,.05f);
        var data=List.of(staticLights,SurfaceVisibility.defaults(),dynamic.finish(null),LightingOptions.production(LightingQuality.BALANCED));
        var water=EnvironmentState.Medium.builder().absorption(.04f,.015f,.008f)
                .scattering(.012f,.018f,.02f).density(1).indexOfRefraction(1.333f).phaseAnisotropy(.2f).build();
        try(var renderer=Renderer.open(TerrainRenderer.configuration())) {
            long revision=renderer.apply(SceneTransaction.builder(1)
                    .upsert(MaterialAsset.builder(1).doubleSided(true).build())
                    .upsert(MaterialAsset.builder(2).doubleSided(true).transmission(.995f).roughness(.035f).indexOfRefraction(1.333f).build())
                    .upsert(MeshAsset.builder(1,new float[]{-40,0,-40,40,0,-40,40,0,40,-40,0,40},new int[]{0,1,2,2,3,0},new long[]{1,1})
                            .lightmapCoordinates(new float[]{0,1,0,1,0,1,0,1}).build())
                    .upsert(MediumScene.prism(2,2,1,1,1,1))
                    .upsert(SceneInstance.builder(1,1).visibilityMask(3).build()).build()).acceptedSceneRevision();
            String[] lanes={"air","offscreen-water","visible-water","rain","air-restored"};
            for(int lane=0;lane<lanes.length;lane++) {
                if(lane==1 || lane==2) revision=renderer.apply(SceneTransaction.builder(lane+1)
                        .upsert(SceneInstance.builder(2,2).visibilityMask(8)
                                .transform(new AffineTransform(new float[]{6,0,0,lane==1?100:-3,0,4,0,0,0,0,6,-3}))
                                .mediumBoundary(MediumBoundaryState.builder(water).priority(1).build()).build()).build()).acceptedSceneRevision();
                if(lane==3) revision=renderer.apply(SceneTransaction.builder(4).removeInstance(2).build()).acceptedSceneRevision();
                var environment=EnvironmentState.builder().sunDirection(0,-1,0).sunIntensity(.7f)
                        .cameraMedium(lane==3?EnvironmentState.Medium.builder().extinction(.003f,.003f,.003f)
                                .scattering(.0027f,.0027f,.0027f).density(.5f).phaseAnisotropy(.55f).build():EnvironmentState.Medium.vacuum()).build();
                for(int variant=0;variant<(lane==1?4:1);variant++) {
                int panels=variant>=2?3:4;
                int indirectSamples=variant==1 || variant==3 ? 0 : LightingQuality.BALANCED.indirectSamples();
                var variantOptions=new ResourceData(ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(0,panels==4?165:37).putInt(4,indirectSamples).putFloat(8,6).putFloat(12,.35f));
                var laneData=List.of(data.get(0),data.get(1),data.get(2),variantOptions);
                var laneProjection=ExactProjectionState.builder(width*panels,height).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                        .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                        .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                        .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
                for(int frame=0;frame<4;frame++) present(renderer,++sequence,width,height,panels,revision,laneProjection,environment,laneData);
                var before=renderer.diagnostics().frameGpuTiming();long start=System.nanoTime();
                for(int frame=0;frame<12;frame++) present(renderer,++sequence,width,height,panels,revision,laneProjection,environment,laneData);
                long elapsed=System.nanoTime()-start;var after=renderer.diagnostics().frameGpuTiming();
                long completed=after.completedSamples()-before.completedSamples();
                double gpuNs=((double)after.averageTotalNanos()*after.completedSamples()-(double)before.averageTotalNanos()*before.completedSamples())/completed;
                if(completed!=12) throw new IllegalStateException("Incomplete GPU timing samples: "+completed);
                System.out.printf(Locale.ROOT,"MC_SHADER_COST lane=%s optics=%s indirectSamples=%d samples=%d gpuMs=%.6f completedFps=%.3f%n",lanes[lane],panels==4,indirectSamples,completed,gpuNs/1e6,12e9/elapsed);
                System.out.flush();
                }
            }
            System.out.println("MC_SHADER_COST_READY "+renderer.health());
        }
    }
    private static void present(Renderer renderer,long sequence,int width,int height,int panels,long revision,ExactProjectionState projection,
            EnvironmentState environment,List<ResourceData> data) throws InterruptedException {
        FrameDelivery.present(renderer,RenderFrameRequest.builder(sequence,width*panels,height,CameraState.exactProjection(projection))
                .minimumSceneRevision(revision).environment(environment).shaderData(data).build(),Duration.ofSeconds(30),(pixels,w,h)->true);
    }
}

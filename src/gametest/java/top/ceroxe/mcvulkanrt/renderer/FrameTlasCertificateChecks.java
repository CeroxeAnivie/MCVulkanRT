package top.ceroxe.mcvulkanrt.renderer;

import java.nio.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.LongAdder;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.mcvulkanrt.diagnostics.FrameTlasLifetime;
import top.ceroxe.mcvulkanrt.lighting.*;
import top.ceroxe.rt.renderer.api.*;

/** Must run after the actual Fabric mixin loader transforms API5; plain JUnit is insufficient. */
public final class FrameTlasCertificateChecks {
    private static final int[] INDICES={0,1,2,2,3,0};

    /** May also be called once at client smoke startup, before world RT activity/flight timings. */
    public static void run()throws Exception{
        require(ComponentTiming.ENABLED,"Set mcvulkanrt.componentTiming=true before class loading");
        requireMixin("VulkanSceneAcceleration","blasEpoch");
        requireMixin("VulkanFramePrimitiveResources","sourceCertificate");
        var batch=FramePrimitiveBatch.builder().add(PrimitiveInstance.builder(2).visibilityMask(2).build()).build();
        var doubleBatch=FramePrimitiveBatch.builder().add(batch.primitives().getFirst())
                .add(PrimitiveInstance.builder(2).visibilityMask(2)
                    .transform(new AffineTransform(new float[]{1,0,0,1.4f,0,1,0,0,0,0,1,0})).build()).build();
        var mesh=blocker(1);var opaque=material(255);var clear=material(0);
        var renderer=Renderer.open(TerrainRenderer.configuration());
        var state=new Run(renderer);long ownerCloses;
        try{
            state.apply(initial(1,mesh,opaque));byte[] active=null;
            // Warm every output slot, preserving the same exact poses and scene generation.
            for(int i=0;i<6;i++)active=state.render(batch);
            exact(fresh(mesh,opaque,batch),active,"initial active scene");
            var before=Counts.read();
            state.apply(SceneTransaction.builder(state.revision+1).upsert(clear).build());
            byte[] unblocked=state.render(batch);var after=Counts.read();
            materialPath(before,after,"material alpha zero");
            different(active,unblocked,"Material update must really change the masked shadow");
            exact(fresh(mesh,clear,batch),unblocked,"material-only clear versus fresh full build");

            before=Counts.read();
            state.apply(SceneTransaction.builder(state.revision+1).upsert(opaque).build());
            byte[] restored=state.render(batch);after=Counts.read();
            materialPath(before,after,"material alpha restored");exact(active,restored,"restored shadow");

            mesh=blocker(1.1875f);before=Counts.read();
            state.apply(SceneTransaction.builder(state.revision+1).upsert(mesh).build());
            byte[] replaced=state.render(batch);after=Counts.read();
            require(after.full>before.full,"Real BLAS replacement must force full frame TLAS build");
            require(after.allowed==before.allowed,"Real BLAS replacement must not pass the old certificate");
            require(after.rejected>before.rejected,"Real BLAS replacement must reject the old certificate");
            exact(fresh(mesh,opaque,batch),replaced,"BLAS replacement fallback");

            before=Counts.read();byte[] more=state.render(doubleBatch);after=Counts.read();
            require(after.full>before.full,"Changed instance count must force full build");
            require(after.updates==before.updates,"Count change must not be an update");
            exact(fresh(mesh,opaque,doubleBatch),more,"changed-count fallback");

            before=Counts.read();state.apply(initial(state.revision+1,mesh,opaque));
            byte[] reset=state.render(doubleBatch);after=Counts.read();
            require(after.full>before.full,"Scene reset must force full build");
            require(after.allowed==before.allowed&&after.rejected>before.rejected,"Reset must invalidate the old owner epoch");
            exact(fresh(mesh,opaque,doubleBatch),reset,"reset fallback");
            // A new stable acceleration epoch may safely certify later appearance-only updates.
            before=Counts.read();state.apply(SceneTransaction.builder(state.revision+1).upsert(clear).build());
            byte[] resetClear=state.render(doubleBatch);after=Counts.read();materialPath(before,after,"post-reset material update");
            exact(fresh(mesh,clear,doubleBatch),resetClear,"post-reset appearance update");
        }finally{
            ownerCloses=Counts.read().ownerCloses;renderer.close();
            require(Counts.read().ownerCloses>ownerCloses,"Actual owner close hook must run");
        }
        // A completely new owner starts without a source certificate and performs a full build.
        fresh(mesh,opaque,batch);
        System.out.println("FRAME_TLAS_CERTIFICATE_GPU_OK enabled="+FrameTlasLifetime.ENABLED
                +" materialRevisions=3 blasReplacement=1 countChange=1 reset=1 ownerClose=1 freshPixelComparisons=6 freshFullBuilds=7");
    }
    private static void materialPath(Counts before,Counts after,String label){
        if(FrameTlasLifetime.ENABLED){
            require(after.allowed>before.allowed&&after.updates>before.updates,label+" must use certified update");
            require(after.full==before.full,label+" must not full-build");
        }else{
            require(after.allowed==before.allowed&&after.full>before.full,label+" opt-out must keep original full build");
        }
    }
    private static byte[] fresh(MeshAsset mesh,MaterialAsset material,FramePrimitiveBatch batch)throws Exception{
        try(var renderer=Renderer.open(TerrainRenderer.configuration())){
            var state=new Run(renderer);state.apply(initial(1,mesh,material));var before=Counts.read();
            byte[] pixels=state.render(batch);require(Counts.read().full>before.full,"Fresh owner oracle must execute a full build");return pixels;
        }
    }
    private static SceneTransaction initial(long revision,MeshAsset mesh,MaterialAsset material){
        return SceneTransaction.builder(revision).resetScene().upsert(MaterialAsset.builder(1).build()).upsert(material)
                .upsert(MeshAsset.builder(1,new float[]{-5,-5,0,5,-5,0,5,5,0,-5,5,0},INDICES,new long[]{1,1})
                    .lightmapCoordinates(new float[8]).build())
                .upsert(mesh).upsert(SceneInstance.builder(1,1).visibilityMask(3).build()).build();
    }
    private static MaterialAsset material(int alpha){return MaterialAsset.builder(2).blendMode(MaterialAsset.BlendMode.MASKED)
            .baseColorRgba8(alpha<<24|0x00ffffff).doubleSided(true).alphaCutoff(.1f).build();}
    private static MeshAsset blocker(float z){return MeshAsset.triangles(2,
            new float[]{-1.8f,-2,z,-.4f,-2,z,-.4f,2,z,-1.8f,2,z},INDICES,2);}
    private static final class Run{
        final Renderer renderer;final List<ResourceData> data;long revision,sequence;
        Run(Renderer renderer){
            this.renderer=renderer;var dynamic=new DynamicLightBuffer();dynamic.begin();dynamic.add(-3,.5,2,15,0xffffff,.1f);
            var block=new ResourceData(ByteBuffer.wrap(new BlockLightIndex().pack().bytes()).order(ByteOrder.LITTLE_ENDIAN));
            var parameters=new NativeLightmapResponse.Parameters(1,1,1,1,0,1,1,1,.04f,.04f,.04f,0,0,0,1,1,1,0);
            float[] table=NativeLightmapResponse.table(parameters);var bytes=ByteBuffer.allocate(16+table.length*4).order(ByteOrder.LITTLE_ENDIAN);
            bytes.putInt(0x4d434c4d).putInt(16).putInt(16).putInt(0);for(float value:table)bytes.putFloat(value);bytes.flip();
            data=List.of(block,SurfaceVisibility.defaults(),dynamic.finish(null),new ResourceData(bytes));
        }
        void apply(SceneTransaction transaction){revision=renderer.apply(transaction).acceptedSceneRevision();}
        byte[] render(FramePrimitiveBatch batch)throws Exception{
            var frame=FrameDelivery.render(renderer,RenderFrameRequest.builder(++sequence,32,32,CameraState.lookAt(0,0,4,0,0,0).build())
                    .minimumSceneRevision(revision).shaderData(data).primitiveBatch(batch).build(),Duration.ofSeconds(30));
            require(frame.renderedSceneRevision()==revision,"Exact scene revision must render");var pixels=frame.pixels().duplicate();
            byte[] result=new byte[pixels.remaining()];pixels.get(result);return result;
        }
    }
    private record Counts(long full,long updates,long allowed,long rejected,long ownerCloses){
        static Counts read()throws Exception{return new Counts(units("api.frameTlas.fullBuilds"),units("api.frameTlas.updates"),
                units("api.frameTlas.crossRevisionAllowed"),units("api.frameTlas.crossRevisionRejected"),units("api.frameTlas.ownerCloses"));}
    }
    private static long units(String stage)throws Exception{
        var field=ComponentTiming.class.getDeclaredField("counters");field.setAccessible(true);var map=(Map<?,?>)field.get(null);long sum=0;
        for(var entry:map.entrySet())if(entry.getKey().toString().startsWith(stage+"|")){
            var unit=entry.getValue().getClass().getDeclaredField("units");unit.setAccessible(true);sum+=((LongAdder)unit.get(entry.getValue())).sum();
        }return sum;
    }
    private static void requireMixin(String simple,String marker)throws Exception{
        var type=Class.forName("top.ceroxe.rt.renderer.backend.vulkan."+simple,false,Renderer.class.getClassLoader());
        require(Arrays.stream(type.getDeclaredFields()).anyMatch(f->f.getName().contains(marker)),
                "Actual Fabric mixin transformation missing on "+simple+"; plain nativeSmoke cannot validate this candidate");
    }
    private static void require(boolean valid,String message){if(!valid)throw new AssertionError(message);}
    private static void exact(byte[] expected,byte[] actual,String label){require(Arrays.equals(expected,actual),label+" pixels differ");}
    private static void different(byte[] first,byte[] second,String label){require(!Arrays.equals(first,second),label);}
}

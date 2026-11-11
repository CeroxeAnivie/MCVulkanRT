package top.ceroxe.mcvulkanrt.renderer;

import java.nio.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.locks.LockSupport;
import java.util.function.LongConsumer;
import top.ceroxe.mcvulkanrt.bridge.NativeLightingReadback;
import top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.rtxpt.RtxptRenderers;

/** Native-lighting adapter for existing visual fixtures, using public API 8 controls only.
 * Fixture geometry revisions and API revisions differ because source-only changes now have
 * their own scene transactions. Every returned frame is checked against the actual API revision
 * before translating it back to the fixture's geometry revision. */
final class NativeTestRenderer implements AutoCloseable {
    private final Renderer renderer;
    private final NativeLightingControl lighting;
    private final SparseLightingControl sparse;
    private final NativeLightSources sources=new NativeLightSources();
    private final SparseLightingPublisher publisher=new SparseLightingPublisher();
    private final NativeLightingReadback readback;
    private final Map<Long,SceneInstance> instances=new LinkedHashMap<>();
    private long fixtureRevision,actualRevision,generation;
    private NativeTestRenderer(RendererConfig configuration) {
        renderer=RtxptRenderers.openNativeLighting(configuration,plan(32,32,EnvironmentState.neutral(),DynamicLightBuffer.empty()));
        lighting=renderer.extension(NativeLightingControl.class).orElseThrow();
        sparse=renderer.extension(SparseLightingControl.class).orElseThrow();
        lighting.lightingReconstruction(NativeLightingReconstruction.NONE);
        try {readback=new NativeLightingReadback();} catch(RuntimeException|Error failure){renderer.close();throw failure;}
    }
    static NativeTestRenderer open(RendererConfig configuration){return new NativeTestRenderer(configuration);}
    Renderer.SceneUpdateResult apply(SceneTransaction transaction) {
        if(transaction.revision()<=fixtureRevision)throw new IllegalArgumentException("Nonmonotonic fixture revision");
        var translated=copy(transaction,actualRevision+1);
        long accepted=renderer.apply(translated).acceptedSceneRevision();
        if(accepted!=translated.revision())throw new AssertionError("Geometry admission changed revision");
        actualRevision=accepted;fixtureRevision=transaction.revision();
        if(transaction.reset()){instances.clear();sources.reset();publisher.reset();}
        ids(transaction.removals().instanceIds(),instances::remove);
        for(var instance:transaction.upserts().instances())instances.put(instance.id(),instance);
        return new Renderer.SceneUpdateResult(fixtureRevision);
    }
    private static SceneTransaction copy(SceneTransaction input,long revision) {
        var builder=SceneTransaction.builder(revision);if(input.reset())builder.resetScene();
        var up=input.upserts();builder.upsertTextures(up.textures()).upsertMaterials(up.materials())
            .upsertMeshes(up.meshes()).upsertLights(up.lights());
        for(var instance:up.instances()) {
            // The fixture's old objectMask indexes SurfaceVisibility. Keep the
            // original instance in our publication map, but do not send that
            // host-owned lookup key as unsupported native render state.
            var nativeState=instance.renderState().toBuilder().objectMask(0).build();
            if(!nativeState.equals(InstanceRenderState.defaults()))
                throw new IllegalArgumentException("Native fixture adapter only consumes objectMask; unsupported render state: "+instance.renderState());
            builder.upsert(instance.toBuilder().renderState(nativeState).build());
        }
        var remove=input.removals();ids(remove.textureIds(),builder::removeTexture);
        ids(remove.materialIds(),builder::removeMaterial);
        ids(remove.meshIds(),builder::removeMesh);
        ids(remove.instanceIds(),builder::removeInstance);
        ids(remove.lightIds(),builder::removeLight);return builder.build();
    }
    private static void ids(LongBuffer ids,LongConsumer action){while(ids.hasRemaining())action.accept(ids.get());}
    FrameSnapshot render(RenderFrameRequest request,Duration timeout) {
        if(request.minimumSceneRevision()!=fixtureRevision)throw new AssertionError("Fixture requested stale geometry");
        var data=request.shaderData();
        List<SparseLightSource> blocks=data.isEmpty()?List.of():sources.blocks(data.get(0));
        List<SparseLightSource> dynamic=data.isEmpty()?List.of():sources.dynamic(data.get(2));
        var sourceUpdate=publisher.apply(sparse,null,actualRevision,blocks,dynamic);
        if(sourceUpdate!=null)actualRevision=sourceUpdate.revision();
        var surface=data.isEmpty()?SurfaceVisibility.defaults().bytes():data.get(1).bytes();surface.order(ByteOrder.LITTLE_ENDIAN);
        var attributes=new ArrayList<NativeLightingPublication.Instance>();
        for(var instance:instances.values()) {
            int mask=instance.visibilityMask(),roles=(mask&7)|8|16;
            int key=instance.renderState().objectMask();float visibility=instance.surfaceVisibility();
            if(key>0&&key*4<surface.remaining()) {
                float selected=surface.getFloat(key*4);
                if(selected<-1)roles=0;
                else if(selected<0){roles&=~1;visibility=1;}
                else visibility*=selected;
            }
            if(!instance.castsShadow())roles&=~2;
            attributes.add(new NativeLightingPublication.Instance(instance.id(),roles,visibility,0,1,1,0,0));
        }
        lighting.publishLightingAttributes(new NativeLightingPublication(++generation,attributes,List.of(),null,null,
            response(data.size()>3?data.get(3):null)));
        lighting.nativeLightingPlan(plan(request.width(),request.height(),request.environment(),data.size()>2?data.get(2):DynamicLightBuffer.empty()));
        var actual=request.toBuilder().minimumSceneRevision(actualRevision).shaderData(List.of()).build();
        long deadline=System.nanoTime()+timeout.toNanos();
        for(;;) {
            var attempt=renderer.trySubmit(actual);
            if(attempt instanceof Renderer.FrameSubmitted accepted) {
                if(accepted.submission().scheduledSceneRevision()!=actualRevision)throw new AssertionError("Native submission used stale resources");
                break;
            }
            if(System.nanoTime()>=deadline)throw new AssertionError("Native submission timed out: "+attempt);
            LockSupport.parkNanos(1_000_000);
        }
        for(;;) {
            var acquired=lighting.acquireLightingFrame();
            if(acquired.isPresent()) {
                var lease=acquired.get();var frame=lease.frame();
                if(frame.sequence()!=request.sequence()||frame.sceneRevision()!=actualRevision) {
                    lease.close();throw new AssertionError("Native packet sequence/revision differs from accepted frame");
                }
                return new FrameSnapshot(frame.sequence(),fixtureRevision,readback.read(lease));
            }
            if(renderer.status()==Renderer.Status.FAILED)throw new AssertionError("Native renderer failed: "+renderer.diagnostics());
            if(System.nanoTime()>=deadline)throw new AssertionError("Native lighting output timed out: "+renderer.diagnostics());
            LockSupport.parkNanos(1_000_000);
        }
    }
    private static NativeLightingPlan plan(int width,int height,EnvironmentState environment,ResourceData dynamic) {
        var bytes=dynamic.bytes().order(ByteOrder.LITTLE_ENDIAN);
        var sun=new NativeLightingPlan.Directional(-environment.sunDirectionX(),-environment.sunDirectionY(),-environment.sunDirectionZ(),environment.sunIntensity(),1,1,1);
        var moon=bytes.getFloat(28)>0?new NativeLightingPlan.Directional(bytes.getFloat(16),bytes.getFloat(20),bytes.getFloat(24),bytes.getFloat(28),.8f,.9f,1):null;
        var style=new NativeLightingStyle(NativeLightingStyle.AdditionMode.HOST_RESPONSE_PARTIAL_SKY_V1,0,0,.55f,.18f,.8f,.9f,1,0,255,1);
        return new NativeLightingPlan(width,height,Set.of(NativeLightingPlan.Signal.DIRECT_GAIN),0,6,0,style,sun,moon)
            .withEncoding(NativeLightingPlan.Encoding.COMPACT_RESPONSE_UNORM8)
            .withDirectAlphaMode(NativeLightingPlan.DirectAlphaMode.RECONSTRUCTION_COVERAGE_V1);
    }
    private static NativeLightingHostResponse response(ResourceData resource) {
        var bytes=resource==null?ByteBuffer.allocate(16):resource.bytes().order(ByteOrder.LITTLE_ENDIAN);
        float[] values=new float[16*16*3];
        for(int sky=0;sky<16;sky++)for(int local=0;local<16;local++)for(int c=0;c<3;c++) {
            int texel=sky*16+local;
            // The old standalone fixture's fallback is .04+.75*local+.55*sky.
            // A uniform scale fits [0,1] and preserves every response ratio exactly.
            values[texel*3+c]=bytes.getInt(0)!=0x4d434c4d?(.04f+.75f*local/15+.55f*sky/15)/1.34f
                :bytes.getInt(12)==1?((bytes.getInt(16+texel*4)>>>(8*c))&255)/255f:bytes.getFloat(16+(texel*3+c)*4);
        }
        return new NativeLightingHostResponse(values);
    }
    @Override public void close(){try{readback.close();}finally{renderer.close();}}
}

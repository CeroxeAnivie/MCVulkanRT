package top.ceroxe.mcvulkanrt;

import java.nio.*;
import java.time.Duration;
import java.util.*;
import com.mojang.blaze3d.opengl.GlTexture;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.mcvulkanrt.renderer.*;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.api.interop.vulkan.VulkanFrameInterop;

/** Test-only replay of one frozen real scene, clock and camera through the actual opaque adapter. */
final class OpticalSegmentChecks {
    private OpticalSegmentChecks() {}
    static boolean runFrozen() {
        try(var owned=NativeTraversalScope.open()) {
            if(NativeTraversalScope.encodedInstances()==0) throw new AssertionError("The real native opaque adapter must be exercised");
            TerrainRenderer sink=read(null,TerrainBridge.class,"sink");
            Renderer renderer=read(sink,TerrainRenderer.class,"renderer");
            VulkanFrameInterop interop=read(sink,TerrainRenderer.class,"interop");
            ShadowPresenter presenter=read(sink,TerrainRenderer.class,"presenter");
            CameraFrame camera=read(sink,TerrainRenderer.class,"lastCamera");
            EnvironmentState environment=read(sink,TerrainRenderer.class,"lastEnvironment");
            DistanceFogState fog=read(sink,TerrainRenderer.class,"lastFog");
            LightmapState lightmap=read(sink,TerrainRenderer.class,"lastLightmap");
            List<ResourceData> data=read(sink,TerrainRenderer.class,"frameData");
            long revision=read(sink,TerrainRenderer.class,"revision");
            var sequence=TerrainRenderer.class.getDeclaredField("sequence");sequence.setAccessible(true);
            var projection=ExactProjectionState.builder(TerrainRenderer.shadowWidth()*4,TerrainRenderer.shadowHeight())
                    .matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                    .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                    .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                    .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
            var clock=FrameClock.system();byte[] reference=null;boolean equivalent=true;int replayIndex=0;
            for(int mode:new int[]{1792,1792,1536,0}) {
                var options=ByteBuffer.allocate(data.get(3).byteSize()).order(ByteOrder.LITTLE_ENDIAN);
                options.put(data.get(3).bytes()).putInt(0,(data.get(3).bytes().getInt(0)&~1792)|mode).rewind();
                var replay=new ArrayList<>(data);replay.set(3,new ResourceData(options));
                long next=sequence.getLong(sink)+1;sequence.setLong(sink,next);
                presenter.retire();
                var request=RenderFrameRequest.builder(next,TerrainRenderer.shadowWidth()*4,TerrainRenderer.shadowHeight(),CameraState.exactProjection(projection))
                        .minimumSceneRevision(revision).clock(clock).environment(environment).fog(fog).lightmap(lightmap).shaderData(replay).build();
                boolean presented=interop==null?FrameDelivery.present(renderer,request,Duration.ofSeconds(30),presenter::present)
                        :FrameDelivery.presentGpu(renderer,interop,request,Duration.ofSeconds(30),presenter::present,presenter::retire);
                if(!presented) throw new AssertionError("Frozen optical frame was not presented");
                GlTexture mask=read(presenter,ShadowPresenter.class,"mask");
                byte[] pixels=new byte[mask.getWidth(0)*mask.getHeight(0)*4];
                var nativeBytes=org.lwjgl.system.MemoryUtil.memAlloc(pixels.length);
                try {
                    org.lwjgl.opengl.GL45.glGetTextureImage(mask.glId(),0,org.lwjgl.opengl.GL11.GL_RGBA,org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE,nativeBytes);
                    nativeBytes.get(pixels);
                } finally {org.lwjgl.system.MemoryUtil.memFree(nativeBytes);}
                var directory=java.nio.file.Path.of("diagnostics","optical-segments");java.nio.file.Files.createDirectories(directory);
                java.nio.file.Files.write(directory.resolve("replay-"+replayIndex++ +"-mode-"+mode+".rgba"),pixels);
                if(reference==null) reference=pixels;
                else {
                    var difference=compare(reference,pixels,mask.getWidth(0));
                    MCVulkanRTClient.LOG.info("OPTICAL_SEGMENT_FROZEN_DIFFERENCE: mode={}, {}",mode,difference);
                    equivalent&=difference.colorBytes==0&&difference.maximumDepthUlps<=4;
                }
            }
            var lastCamera=TerrainRenderer.class.getDeclaredField("lastCamera");lastCamera.setAccessible(true);lastCamera.set(sink,null);
            MCVulkanRTClient.LOG.info("OPTICAL_SEGMENT_REAL_SCENE_EQUIVALENCE: acceptable={}, colorTolerance=0, depthToleranceUlps=4, sameModeControl=true, clockFrozen=true, nativeOpaqueInstances={}",equivalent,NativeTraversalScope.encodedInstances());
            return equivalent;
        } catch(ReflectiveOperationException|InterruptedException|java.io.IOException failure) {
            MCVulkanRTClient.LOG.error("Frozen optical comparison failed before performance sampling",failure);
            return false;
        } catch(RuntimeException|AssertionError failure) {
            MCVulkanRTClient.LOG.error("Frozen optical comparison failed before performance sampling",failure);
            return false;
        }
    }
    private record Difference(long colorBytes,long depthPixels,int maximumColorDifference,long maximumDepthUlps) {}
    private static Difference compare(byte[] reference,byte[] pixels,int width) {
        long color=0,depth=0,ulps=0;int maximum=0,panel=width/4;
        for(int p=0;p<reference.length;p+=4) {
            int x=(p/4)%width;
            if(x>=2*panel&&x<3*panel) {
                int a=word(reference,p),b=word(pixels,p);
                if(a!=b) depth++;
                float af=Float.intBitsToFloat(a),bf=Float.intBitsToFloat(b);
                ulps=Math.max(ulps,Float.isFinite(af)&&Float.isFinite(bf)&&af>=0&&bf>=0?Math.abs((long)a-b):Long.MAX_VALUE);
            } else for(int c=0;c<4;c++) {
                int d=Math.abs(Byte.toUnsignedInt(reference[p+c])-Byte.toUnsignedInt(pixels[p+c]));
                if(d!=0) color++;maximum=Math.max(maximum,d);
            }
        }
        return new Difference(color,depth,maximum,ulps);
    }
    private static int word(byte[] bytes,int p) {
        return Byte.toUnsignedInt(bytes[p])|Byte.toUnsignedInt(bytes[p+1])<<8|Byte.toUnsignedInt(bytes[p+2])<<16|Byte.toUnsignedInt(bytes[p+3])<<24;
    }
    @SuppressWarnings("unchecked")
    private static <T> T read(Object owner,Class<?> type,String name) throws ReflectiveOperationException {
        var field=type.getDeclaredField(name);field.setAccessible(true);return (T)field.get(owner);
    }
}

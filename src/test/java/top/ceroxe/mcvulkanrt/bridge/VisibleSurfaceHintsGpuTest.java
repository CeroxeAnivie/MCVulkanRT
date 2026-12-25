package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.locks.LockSupport;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import top.ceroxe.mcvulkanrt.shaders.PrecompiledDisplayShaders;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.rtxpt.RtxptRenderers;
import top.ceroxe.rt.renderer.rtxpt.RtxptVisibleSurfaceAccess;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.opengl.GL45C.*;

@Tag("native")
class VisibleSurfaceHintsGpuTest {
    private static int texture(int format,int w,int h){
        int t=glCreateTextures(GL_TEXTURE_2D);glTextureStorage2D(t,1,format,w,h);
        glTextureParameteri(t,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTextureParameteri(t,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        return t;
    }
    @Test void actualComputeBinaryMapsReverseDepthAndRejectsUnsupportedSites(){
        assertTrue(GLFW.glfwInit());GLFW.glfwDefaultWindowHints();GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        long window=GLFW.glfwCreateWindow(16,16,"Raster input check",0,0);assertNotEquals(0,window);
        try{
            GLFW.glfwMakeContextCurrent(window);GL.createCapabilities();
            int program=PrecompiledDisplayShaders.loadComputeProgram("visible_surface_hint");glUseProgram(program);
            // Infinite reverse-Z: view = (x,y,-1)/depth. Top and bottom
            // rows have different depths so a vertical flip cannot pass.
            glProgramUniformMatrix4fv(program,3,false,new float[]{1,0,0,0, 0,1,0,0, 0,0,0,1, 0,0,-1,0});
            glProgramUniformMatrix3fv(program,7,false,new float[]{1,0,0,0,1,0,0,0,1});
            for(int scale=1;scale<=5;scale++){
                int w=11*scale+1,h=7*scale+1;
                int z=texture(GL_R32F,w,h),g=texture(GL_RG32F,w,h),dst=texture(GL_RGBA32F,11,7);
                float[] depths=new float[w*h],geometry=new float[2*w*h],pixels=new float[11*7*4];
                for(int i=0;i<w*h;i++){
                    depths[i]=i/w>=h/2?.25f:.5f;geometry[2*i+1]=768;
                    if(i%w<w/5)geometry[2*i+1]=-768;
                    if(i%w>w*4/5)geometry[2*i]=.125f;
                }
                glTextureSubImage2D(z,0,0,0,w,h,GL_RED,GL_FLOAT,depths);
                glTextureSubImage2D(g,0,0,0,w,h,GL_RG,GL_FLOAT,geometry);
                glBindTextureUnit(0,z);glBindTextureUnit(6,g);glBindImageTexture(0,dst,0,false,0,GL_WRITE_ONLY,GL_RGBA32F);
                glDispatchCompute(2,1,1);glMemoryBarrier(GL_TEXTURE_UPDATE_BARRIER_BIT);
                glGetTextureImage(dst,0,GL_RGBA,GL_FLOAT,pixels);assertEquals(GL_NO_ERROR,glGetError());
                assertEquals(4*Math.hypot(1,6./7),pixels[5*4],.0001);
                assertEquals(2*Math.hypot(1,6./7),pixels[(6*11+5)*4],.0001);
                assertEquals(1f,pixels[5*4+3]);assertEquals(0f,pixels[0]);assertEquals(0f,pixels[10*4]);
                if(h%2==0)assertEquals(0f,pixels[(3*11+5)*4],"straddling two depths must reject");
                glDeleteTextures(z);glDeleteTextures(g);glDeleteTextures(dst);
            }
            glDeleteProgram(program);
        }finally{GL.setCapabilities(null);GLFW.glfwMakeContextCurrent(0);GLFW.glfwDestroyWindow(window);GLFW.glfwTerminate();}
    }

    @Test void actualGlProducerFeedsNativeSharedSlotAndRecoversAfterResize(){
        var style=new NativeLightingStyle(NativeLightingStyle.AdditionMode.DYNAMIC_ONLY_V1,0,0,.55f,.18f,.8f,.9f,1,0,255,1);
        var signals=Set.of(NativeLightingPlan.Signal.DIRECT_GAIN);
        var sun=new NativeLightingPlan.Directional(0,0,1,1,1,1,1);
        var initial=new NativeLightingPlan(17,13,signals,0,6,0,style,sun,null);
        try(var readback=new NativeLightingReadback();var renderer=RtxptRenderers.openNativeLighting(TerrainRenderer.configuration(),initial);
                var hints=new VisibleSurfaceHints()){
            assumeTrue(hints.interopSupported(),"GL/D3D12 interop unavailable");
            glClipControl(GL_LOWER_LEFT,GL_ZERO_TO_ONE);
            var access=renderer.extension(RtxptVisibleSurfaceAccess.class).orElseThrow();
            var lighting=renderer.extension(NativeLightingControl.class).orElseThrow();
            lighting.lightingReconstruction(NativeLightingReconstruction.NONE);
            var surface=MeshAsset.builder(1,new float[]{-20,-20,-4,20,-20,-4,20,20,-4,-20,20,-4},
                    new int[]{0,1,2,2,3,0},new long[]{1,1}).lightmapCoordinates(new float[]{0,1,0,1,0,1,0,1}).build();
            var caster=MeshAsset.triangles(2,new float[]{-8,-8,-3,0,-8,-3,0,8,-3,-8,8,-3},new int[]{0,1,2,2,3,0},1);
            renderer.apply(SceneTransaction.builder(1).upsert(MaterialAsset.builder(1).doubleSided(true).build())
                    .upsert(surface).upsert(caster).upsert(SceneInstance.builder(1,1).visibilityMask(3).build())
                    .upsert(SceneInstance.builder(2,2).visibilityMask(2).build()).build());
            long sequence=1;
            long previousSharedIdentity=0;
            for(int generation=1;generation<=2;generation++){
                int w=33+2*generation,h=25+2*generation,gw=(w+1)/2,gh=(h+1)/2;
                var raster=new Matrix4f().setPerspective((float)Math.toRadians(65),(float)w/h,1000,.05f,true);
                var camera=CameraFrame.create(generation,w,h,raster,new Matrix4f(),0,0,0);
                var projection=ExactProjectionState.builder(w,h).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                        .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                        .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE).cameraToWorld(camera.cameraToWorld())
                        .clipFromView(camera.projection()).build();
                lighting.nativeLightingPlan(new NativeLightingPlan(gw,gh,signals,0,6,0,style,sun,null));
                var ordinary=directFrame(renderer,lighting,readback,sequence++,gw,gh,projection);
                int middle=gh/2*gw;
                assertTrue(ordinary.getFloat((middle+gw/4)*16)<ordinary.getFloat((middle+3*gw/4)*16),
                        "Fixture must observe real off-primary direct occlusion");
                hints.resetViewport(generation);
                if(generation>1)assertTrue(access.acquireVisibleSurfaceShadowTarget(sequence,generation-1,w,h,gw,gh).isEmpty());
                int depth=texture(GL_R32F,w,h),geometry=texture(GL_RG32F,w,h);
                try{
                    var z=new float[w*h];var g=new float[w*h*2];
                    for(int i=0;i<z.length;i++){
                        // Both exact and deliberately wrong planes share the same
                        // dispatch; a wrong raster distance must not alter lighting.
                        float distance=i%w<w/2?4:2;
                        z[i]=(-distance*raster.m22()+raster.m32())/distance;
                        g[2*i+1]=768;
                    }
                    glTextureSubImage2D(depth,0,0,0,w,h,GL_RED,GL_FLOAT,z);
                    glTextureSubImage2D(geometry,0,0,0,w,h,GL_RG,GL_FLOAT,g);
                    var target=access.acquireVisibleSurfaceShadowTarget(sequence,generation,w,h,gw,gh).orElseThrow();
                    assertNotEquals(previousSharedIdentity,target.identity(),"Resize must not borrow the previous generation's GL allocation");
                    previousSharedIdentity=target.identity();
                    try{
                        assertTrue(hints.produce(target,camera,depth,geometry),"GL rejected the actual D3D12 slot");
                    }catch(RuntimeException|Error uncertain){access.quarantineVisibleSurfaceShadowTarget(target);throw uncertain;}
                    access.publishVisibleSurfaceShadowTarget(target);
                    assertEquals(ordinary,directFrame(renderer,lighting,readback,sequence++,gw,gh,projection));
                    var unused=access.acquireVisibleSurfaceShadowTarget(sequence,generation,w,h,gw,gh).orElseThrow();
                    access.quarantineVisibleSurfaceShadowTarget(unused);
                    var fallback=access.acquireVisibleSurfaceShadowTarget(sequence,generation,w,h,gw,gh).orElseThrow();
                    assertNotEquals(unused.identity(),fallback.identity(),"Unknown GL ownership must quarantine the exact slot");
                    access.abandonVisibleSurfaceShadowTarget(fallback,false);
                    assertEquals(ordinary,directFrame(renderer,lighting,readback,sequence++,gw,gh,projection));
                }finally{glDeleteTextures(depth);glDeleteTextures(geometry);}
            }
        }
    }

    private static ByteBuffer directFrame(Renderer renderer,NativeLightingControl lighting,NativeLightingReadback readback,
            long sequence,int width,int height,ExactProjectionState camera){
        renderer.submit(RenderFrameRequest.builder(sequence,width,height,CameraState.exactProjection(camera)).minimumSceneRevision(1).build());
        long deadline=System.nanoTime()+Duration.ofSeconds(30).toNanos();
        for(;;){
            var output=lighting.acquireLightingFrame();
            if(output.isPresent()){
                var lease=output.orElseThrow();
                if(lease.frame().sequence()!=sequence){lease.close();throw new AssertionError("Stale native fixture frame");}
                return readback.read(lease);
            }
            if(System.nanoTime()>=deadline)throw new AssertionError("No native receiver fixture frame");
            LockSupport.parkNanos(100_000);
        }
    }
}

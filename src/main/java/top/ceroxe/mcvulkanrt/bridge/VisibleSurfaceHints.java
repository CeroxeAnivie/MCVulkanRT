package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.nio.ByteOrder;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;
import org.joml.Matrix4d;
import top.ceroxe.rt.renderer.rtxpt.VisibleSurfaceShadowTarget;
import top.ceroxe.mcvulkanrt.shaders.PrecompiledDisplayShaders;

import static org.lwjgl.opengl.GL45C.*;
import static org.lwjgl.opengl.EXTMemoryObject.*;
import static org.lwjgl.opengl.EXTMemoryObjectWin32.GL_DEVICE_LUID_EXT;
import static org.lwjgl.opengl.EXTMemoryObjectWin32.GL_HANDLE_TYPE_D3D12_RESOURCE_EXT;
import static org.lwjgl.opengl.EXTMemoryObjectWin32.GL_LUID_SIZE_EXT;
import static org.lwjgl.opengl.EXTMemoryObjectWin32.glImportMemoryWin32HandleEXT;
import static org.lwjgl.opengl.EXTSemaphore.*;
import static org.lwjgl.opengl.EXTSemaphoreWin32.GL_D3D12_FENCE_VALUE_EXT;
import static org.lwjgl.opengl.EXTSemaphoreWin32.GL_HANDLE_TYPE_D3D12_FENCE_EXT;
import static org.lwjgl.opengl.EXTSemaphoreWin32.glImportSemaphoreWin32HandleEXT;

/** GL owner only. Produces small, same-frame traversal hints from native-resolution MRT + depth. */
public final class VisibleSurfaceHints implements AutoCloseable {
    public static final boolean ENABLED=Boolean.getBoolean("mcvulkanrt.visibleSurfaceShadow");
    private static final int[] NO_BUFFERS={},GENERAL={GL_LAYOUT_GENERAL_EXT};
    private final Imported[] imports=new Imported[3];
    private int program,nearest;
    private long adapter;
    private long generation;
    private boolean checked,unavailable;

    public boolean supported() {
        return ENABLED&&interopSupported();
    }

    boolean interopSupported() {
        if(unavailable)return false;
        if(checked)return true;
        var caps=GL.getCapabilities();
        // Minecraft asks GLFW for 3.3. Drivers exposing the needed later
        // operations as ARB extensions are also usable by this optional path.
        boolean dsa=caps.OpenGL45||caps.GL_ARB_direct_state_access;
        boolean compute=caps.OpenGL43||caps.GL_ARB_compute_shader;
        boolean images=caps.OpenGL42||caps.GL_ARB_shader_image_load_store;
        boolean uniforms=caps.OpenGL41||caps.GL_ARB_separate_shader_objects;
        if(!dsa||!compute||!images||!uniforms||(!caps.OpenGL45&&!caps.GL_ARB_clip_control)
                ||(!caps.OpenGL46&&!caps.GL_ARB_gl_spirv)||!caps.GL_EXT_memory_object||!caps.GL_EXT_memory_object_win32
                ||!caps.GL_EXT_semaphore||!caps.GL_EXT_semaphore_win32){
            unavailable=true;return false;
        }
        try(var stack=MemoryStack.stackPush()){
            var luid=stack.malloc(GL_LUID_SIZE_EXT).order(ByteOrder.LITTLE_ENDIAN);
            org.lwjgl.opengl.EXTMemoryObject.glGetUnsignedBytevEXT(GL_DEVICE_LUID_EXT,luid);
            check("GL adapter query");adapter=luid.getLong(0);
            checked=true;return true;
        }catch(RuntimeException|LinkageError failure){disable(failure);return false;}
    }

    /** Returns true only after the external fence signal has been successfully enqueued. */
    public boolean produce(VisibleSurfaceShadowTarget target, CameraFrame camera) {
        var depth=TerrainDiffuseReceiver.currentDepth();var geometry=TerrainDiffuseReceiver.motion();
        if(!supported()||target.adapterLuid()!=adapter||target.viewportGeneration()!=generation
                ||target.viewportWidth()!=camera.width||target.viewportHeight()!=camera.height
                ||!extent(depth,camera)||!extent(geometry,camera)
                ||!(depth.texture() instanceof GlTexture z)||!(geometry.texture() instanceof GlTexture g))return false;
        return produce(target,camera,z.glId(),g.glId());
    }

    // Exact level-zero textures from the raster owner, or the same inputs from a GPU fixture.
    boolean produce(VisibleSurfaceShadowTarget target,CameraFrame camera,int depth,int geometry) {
        if(!interopSupported()||target.adapterLuid()!=adapter||target.viewportGeneration()!=generation
                ||target.viewportWidth()!=camera.width||target.viewportHeight()!=camera.height)return false;
        // Minecraft's GL backend uses LOWER_LEFT / ZERO_TO_ONE with reverse Z.
        // An incompatible backend or another renderer's override cannot supply hints.
        if(glGetInteger(GL_CLIP_ORIGIN)!=GL_LOWER_LEFT||glGetInteger(GL_CLIP_DEPTH_MODE)!=GL_ZERO_TO_ONE)return false;
        try {
            if(program==0)program=PrecompiledDisplayShaders.loadComputeProgram("visible_surface_hint");
            if(nearest==0){
                nearest=glGenSamplers();
                glSamplerParameteri(nearest,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
                glSamplerParameteri(nearest,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
            }
            var imported=importTarget(target);
            var p=camera.projection();
            // Convert *before* the inverse/float upload; evaluating 1-reverseDepth
            // per pixel in float would throw away most of reverse-Z's distant precision.
            for(int i=0;i<4;i++)p[8+i]=p[12+i]-p[8+i];
            var inverse=new Matrix4d().set(p).transpose().invert();
            var c=camera.cameraToWorld();
            glProgramUniformMatrix4fv(program,3,false,new float[]{
                    (float)inverse.m00(),(float)inverse.m01(),(float)inverse.m02(),(float)inverse.m03(),
                    (float)inverse.m10(),(float)inverse.m11(),(float)inverse.m12(),(float)inverse.m13(),
                    (float)inverse.m20(),(float)inverse.m21(),(float)inverse.m22(),(float)inverse.m23(),
                    (float)inverse.m30(),(float)inverse.m31(),(float)inverse.m32(),(float)inverse.m33()});
            glProgramUniformMatrix3fv(program,7,false,new float[]{
                    (float)c[0],(float)c[4],(float)c[8],(float)c[1],(float)c[5],(float)c[9],(float)c[2],(float)c[6],(float)c[10]});
            int image=glGetIntegeri(GL_IMAGE_BINDING_NAME,0),level=glGetIntegeri(GL_IMAGE_BINDING_LEVEL,0);
            boolean layered=glGetIntegeri(GL_IMAGE_BINDING_LAYERED,0)!=0;
            int layer=glGetIntegeri(GL_IMAGE_BINDING_LAYER,0),access=glGetIntegeri(GL_IMAGE_BINDING_ACCESS,0),format=glGetIntegeri(GL_IMAGE_BINDING_FORMAT,0);
            int priorProgram=glGetInteger(GL_CURRENT_PROGRAM),activeUnit=glGetInteger(GL_ACTIVE_TEXTURE);
            int sampler0=glGetIntegeri(GL_SAMPLER_BINDING,0),sampler6=glGetIntegeri(GL_SAMPLER_BINDING,6);
            glActiveTexture(GL_TEXTURE0);int texture0=glGetInteger(GL_TEXTURE_BINDING_2D);
            glActiveTexture(GL_TEXTURE6);int texture6=glGetInteger(GL_TEXTURE_BINDING_2D);
            try {
                // Native only borrows a completed slot. The GPU semaphore wait additionally
                // transfers ownership/layout to GL without a GPU-to-CPU completion wait.
                glSemaphoreParameterui64EXT(imported.semaphore,GL_D3D12_FENCE_VALUE_EXT,target.acquireValue());
                glWaitSemaphoreEXT(imported.semaphore,NO_BUFFERS,imported.textureBinding,GENERAL);
                check("Acquire visible-surface target in GL");
                glUseProgram(program);
                glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,depth);
                glActiveTexture(GL_TEXTURE6);glBindTexture(GL_TEXTURE_2D,geometry);
                glBindSampler(0,nearest);glBindSampler(6,nearest);
                glBindImageTexture(0,imported.texture,0,false,0,GL_WRITE_ONLY,GL_RGBA32F);
                glDispatchCompute((target.gridWidth()+7)/8,(target.gridHeight()+7)/8,1);
                glMemoryBarrier(GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
                check("Produce visible-surface hints");
            }finally{
                glBindImageTexture(0,image,level,layered,layer,image==0?GL_READ_ONLY:access,image==0?GL_RGBA8:format);
                glBindSampler(0,sampler0);glBindSampler(6,sampler6);
                glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,texture0);
                glActiveTexture(GL_TEXTURE6);glBindTexture(GL_TEXTURE_2D,texture6);
                glActiveTexture(activeUnit);glUseProgram(priorProgram);
            }
            glSemaphoreParameterui64EXT(imported.semaphore,GL_D3D12_FENCE_VALUE_EXT,target.readyValue());
            check("Set visible-surface fence");
            glSignalSemaphoreEXT(imported.semaphore,NO_BUFFERS,imported.textureBinding,GENERAL);
            check("Publish visible-surface hints");
            glFlush(); // native may queue a wait before any later GL draw or swap
            return true;
        }catch(RuntimeException|LinkageError failure){
            // An uncertain write must not be recycled or cause native to wait on a
            // signal which never reached GL. The caller quarantines this reservation.
            disable(failure);throw failure;
        }
    }
    private static boolean extent(GpuTextureView view,CameraFrame camera) {
        return view!=null&&!view.isClosed()&&!view.texture().isClosed()&&view.baseMipLevel()==0
                &&view.getWidth(0)==camera.width&&view.getHeight(0)==camera.height;
    }
    public void resetViewport(long generation) {
        if(this.generation==generation)return;
        closeImports();
        this.generation=generation;
    }
    private Imported importTarget(VisibleSurfaceShadowTarget target) {
        // The renderer bounds slots; older allocation IDs are evicted in FIFO order.
        for(var i:imports)if(i!=null&&i.identity==target.identity())return i;
        int slot=0;
        for(int i=1;i<imports.length;i++)if(imports[slot]!=null&&(imports[i]==null||imports[i].identity<imports[slot].identity))slot=i;
        var next=new Imported(target);
        if(imports[slot]!=null)imports[slot].close();
        return imports[slot]=next;
    }
    private static void check(String phase) {
        int error=glGetError();if(error!=GL_NO_ERROR)throw new IllegalStateException(phase+": GL error 0x"+Integer.toHexString(error));
    }
    public void disable(Throwable failure) {
        if(!unavailable)top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.warn("Disabling optional visible-surface hints; ordinary native lighting remains active",failure);
        unavailable=true;
        closeImports();
    }
    private void closeImports(){
        for(int i=0;i<imports.length;i++){if(imports[i]!=null)imports[i].close();imports[i]=null;}
    }
    @Override public void close(){
        closeImports();generation=0;
        if(program!=0)glDeleteProgram(program);
        if(nearest!=0)glDeleteSamplers(nearest);
        program=nearest=0;unavailable=checked=false;
    }
    private static final class Imported implements AutoCloseable {
        final long identity;
        int memory,semaphore,texture;
        int[] textureBinding;
        Imported(VisibleSurfaceShadowTarget target){
            identity=target.identity();
            try{
                semaphore=glGenSemaphoresEXT();
                glImportSemaphoreWin32HandleEXT(semaphore,GL_HANDLE_TYPE_D3D12_FENCE_EXT,target.fenceHandle());
                memory=glCreateMemoryObjectsEXT();glMemoryObjectParameteriEXT(memory,GL_DEDICATED_MEMORY_OBJECT_EXT,GL_TRUE);
                glImportMemoryWin32HandleEXT(memory,target.allocationBytes(),GL_HANDLE_TYPE_D3D12_RESOURCE_EXT,target.memoryHandle());
                texture=glCreateTextures(GL_TEXTURE_2D);
                glTextureStorageMem2DEXT(texture,1,GL_RGBA32F,target.gridWidth(),target.gridHeight(),memory,0);
                glTextureParameteri(texture,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTextureParameteri(texture,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
                textureBinding=new int[]{texture};check("Import native visible-surface target");
            }catch(RuntimeException|Error failure){close();throw failure;}
        }
        @Override public void close(){
            if(texture!=0)glDeleteTextures(texture);
            if(memory!=0)glDeleteMemoryObjectsEXT(memory);
            if(semaphore!=0)glDeleteSemaphoresEXT(semaphore);
        }
    }
}

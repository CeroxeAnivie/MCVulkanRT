package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteOrder;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.rt.renderer.api.*;
import static org.lwjgl.opengl.GL45C.*;
import static org.lwjgl.opengl.EXTMemoryObject.*;
import static org.lwjgl.opengl.EXTMemoryObjectWin32.GL_LUID_SIZE_EXT;
import static org.lwjgl.opengl.EXTMemoryObjectWin32.GL_DEVICE_LUID_EXT;
import static org.lwjgl.opengl.EXTMemoryObjectWin32.GL_HANDLE_TYPE_D3D12_RESOURCE_EXT;
import static org.lwjgl.opengl.EXTMemoryObjectWin32.glImportMemoryWin32HandleEXT;
import static org.lwjgl.opengl.EXTSemaphore.*;
import static org.lwjgl.opengl.EXTSemaphoreWin32.GL_HANDLE_TYPE_D3D12_FENCE_EXT;
import static org.lwjgl.opengl.EXTSemaphoreWin32.GL_D3D12_FENCE_VALUE_EXT;
import static org.lwjgl.opengl.EXTSemaphoreWin32.glImportSemaphoreWin32HandleEXT;

/** D3D12 -> GL lighting signal handoff. Borrowed handles remain owned by the API. */
final class LightingFrameCopy implements AutoCloseable {
    private record Key(long generation,long fence,List<LightingFrameLease.Plane> planes) {}
    private record Completion(Imported imported,LightingFrameLease lease,long value) {}
    private static final int[] NO_BUFFERS=new int[0];
    private final Thread owner=Thread.currentThread();
    private final long adapter;
    private final LinkedHashMap<Key,Imported> imports=new LinkedHashMap<>();
    private final java.util.ArrayDeque<Completion> pendingCompletions=new java.util.ArrayDeque<>();
    private boolean closed;

    LightingFrameCopy() {
        var caps=GL.getCapabilities();
        // MC requests a 3.3 context; NVIDIA exposes the required DSA/copy commands as ARB extensions.
        if(!(caps.OpenGL45 || (caps.GL_ARB_direct_state_access && caps.GL_ARB_copy_image))
                || !caps.GL_EXT_memory_object || !caps.GL_EXT_memory_object_win32
                || !caps.GL_EXT_semaphore || !caps.GL_EXT_semaphore_win32)
            throw new UnsupportedOperationException("RTXPT lighting requires GL DSA/copy-image and Win32 external memory/semaphore support"
                    + " (core45="+caps.OpenGL45+", dsa="+caps.GL_ARB_direct_state_access
                    +", copyImage="+caps.GL_ARB_copy_image+", memory="+caps.GL_EXT_memory_object
                    +", win32Memory="+caps.GL_EXT_memory_object_win32+", semaphore="+caps.GL_EXT_semaphore
                    +", win32Semaphore="+caps.GL_EXT_semaphore_win32+")");
        try(var stack=MemoryStack.stackPush()) {
            var luid=stack.malloc(GL_LUID_SIZE_EXT).order(ByteOrder.LITTLE_ENDIAN);
            org.lwjgl.opengl.EXTMemoryObject.glGetUnsignedBytevEXT(GL_DEVICE_LUID_EXT,luid);
            check("GL adapter query");adapter=luid.getLong(0);
        }
    }
    private void owner() {
        if(Thread.currentThread()!=owner || closed) throw new IllegalStateException("Lighting imports require their live GL owner thread");
    }
    void copy(LightingFrameLease lease,int gain) {copy(lease,gain,0,0,0,0,0,0,0);}
    void copy(LightingFrameLease lease,int gain,int specular,int penumbra,int dielectric,int refinement,int indirect,int normalDistance,int directRefinement) {
        owner();
        try(lease) {
            var frame=lease.frame();
            if(frame.adapterLuid()!=adapter) throw new IllegalStateException("RTXPT and Minecraft must use the same GPU adapter");
            if(frame.encoding()!=NativeLightingPlan.Encoding.COMPACT_RESPONSE_UNORM8&&frame.encoding()!=NativeLightingPlan.Encoding.HDR_FLOAT16)
                throw new IllegalStateException("Expected native-response direct lighting");
            var key=new Key(frame.generation(),frame.fenceHandle(),frame.planes());
            if (OpticalDiagnostics.ENABLED) OpticalDiagnostics.indirectChain("shared-frame-copy",
                    "sequence",frame.sequence(),"generation",frame.generation(),"readyFence",Long.toUnsignedString(frame.fenceHandle()),
                    "readyValue",frame.readyValue(),"completionValue",frame.completionValue(),"extent",frame.width()+"x"+frame.height(),
                    "planes",frame.planes(),"cachedImport",imports.containsKey(key),"pendingGpuCompletions",pendingCompletions.size());
            var imported=imports.get(key);
            if(imported==null) {
                // A returned slot fence guarantees its preceding consumer completed. Other slots stay live.
                var iterator=imports.entrySet().iterator();
                while(iterator.hasNext()) {var entry=iterator.next();if(entry.getKey().fence()==frame.fenceHandle()) {
                    iterator.remove();entry.getValue().close();
                }}
                if(imports.size()>=3) throw new IllegalStateException("Lighting producer exceeded its three-slot import lifetime");
                try(var diagnostic=new Timing("delivery.IMAGE_IMPORT")) {imported=new Imported(frame);}
                imports.put(key,imported);
            }
            try(var diagnostic=new Timing("delivery.GL_READY_ENQUEUE")) {imported.waitReady(frame.readyValue());}
            lease.markImported();
            var completion=new Completion(imported,lease,frame.completionValue());
            pendingCompletions.addLast(completion);
            try {
                glCopyImageSubData(imported.gain,GL_TEXTURE_2D,0,0,0,0,gain,GL_TEXTURE_2D,0,0,0,0,frame.width(),frame.height(),1);
                if(specular!=0){
                    if(imported.specular==0)throw new IllegalArgumentException("Missing directional specular plane");
                    glCopyImageSubData(imported.specular,GL_TEXTURE_2D,0,0,0,0,specular,GL_TEXTURE_2D,0,0,0,0,frame.width(),frame.height(),1);
                }
                if(penumbra!=0){
                    if(imported.penumbra==0)throw new IllegalArgumentException("Missing sun shadow penumbra plane");
                    glCopyImageSubData(imported.penumbra,GL_TEXTURE_2D,0,0,0,0,penumbra,GL_TEXTURE_2D,0,0,0,0,frame.width(),frame.height(),1);
                }
                if(dielectric!=0){
                    if(imported.dielectric==0)throw new IllegalArgumentException("Missing dielectric radiance plane");
                    glCopyImageSubData(imported.dielectric,GL_TEXTURE_2D,0,0,0,0,dielectric,GL_TEXTURE_2D,0,0,0,0,frame.width(),frame.height(),1);
                }
                if(refinement!=0){
                    if(imported.refinement==0)throw new IllegalArgumentException("Missing dielectric refinement plane");
                    glCopyImageSubData(imported.refinement,GL_TEXTURE_2D,0,0,0,0,refinement,GL_TEXTURE_2D,0,0,0,0,frame.width(),frame.height(),1);
                }
                if(directRefinement!=0){
                    if(imported.directRefinement==0)throw new IllegalArgumentException("Missing direct gain refinement plane");
                    glCopyImageSubData(imported.directRefinement,GL_TEXTURE_2D,0,0,0,0,directRefinement,GL_TEXTURE_2D,0,0,0,0,frame.width(),frame.height(),1);
                }
                if(indirect!=0){
                    if(imported.indirect==0||imported.normalDistance==0||normalDistance==0)
                        throw new IllegalArgumentException("Indirect lighting requires its receiver distance plane");
                    glCopyImageSubData(imported.indirect,GL_TEXTURE_2D,0,0,0,0,indirect,GL_TEXTURE_2D,0,0,0,0,frame.width(),frame.height(),1);
                    glCopyImageSubData(imported.normalDistance,GL_TEXTURE_2D,0,0,0,0,normalDistance,GL_TEXTURE_2D,0,0,0,0,frame.width(),frame.height(),1);
                }
                check("Lighting plane copy");
                if (OpticalDiagnostics.ENABLED) OpticalDiagnostics.indirectChain("shared-frame-copy-complete",
                        "sequence",frame.sequence(),"generation",frame.generation(),
                        "extent",frame.width()+"x"+frame.height(),"copiedGain",gain!=0,
                        "copiedIndirect",indirect!=0,"copiedReceiver",normalDistance!=0,
                        "copiedPlanes",frame.planes().stream().map(LightingFrameLease.Plane::signal).toList(),
                        "glError",GL_NO_ERROR,"completionFenceValue",completion.value());
            } catch(RuntimeException|Error failure) {
                if (OpticalDiagnostics.ENABLED) OpticalDiagnostics.indirectChain("shared-frame-copy-failed",
                        "sequence",frame.sequence(),"generation",frame.generation(),
                        "extent",frame.width()+"x"+frame.height(),"planes",frame.planes(),
                        "exception",failure.getClass().getName()+":"+failure.getMessage(),
                        "glError",Integer.toHexString(glGetError()));
                throw failure;
            } finally {
                complete(completion);
            }
            ComponentTiming.count("delivery.importSlots",imports.size());
        }
    }
    private void complete(Completion completion){
        try(var diagnostic=new Timing("delivery.GL_COMPLETION_SIGNAL")) {completion.imported().signalDone(completion.value());}
        completion.lease().completionSignalEnqueued();
        pendingCompletions.remove(completion);
    }
    private static final class Timing implements AutoCloseable {
        private final String name; private final long started=ComponentTiming.start();
        Timing(String name){this.name=name;}
        public void close(){ComponentTiming.end(name,started);}
    }
    private static void check(String action) {
        int error=glGetError();if(error!=GL_NO_ERROR) throw new IllegalStateException(action+": GL error 0x"+Integer.toHexString(error));
    }
    private static final class Imported implements AutoCloseable {
        final int semaphore=glGenSemaphoresEXT();
        final int[] textures,memory,layouts;
        int gain,specular,penumbra,dielectric,refinement,indirect,normalDistance,directRefinement;
        Imported(LightingFrameLease.Frame frame) {
            textures=new int[frame.planes().size()];memory=new int[textures.length];layouts=new int[textures.length];
            java.util.Arrays.fill(layouts,GL_LAYOUT_GENERAL_EXT);
            try {
                glImportSemaphoreWin32HandleEXT(semaphore,GL_HANDLE_TYPE_D3D12_FENCE_EXT,frame.fenceHandle());
                for(int i=0;i<textures.length;i++) {
                    var plane=frame.planes().get(i);
                    boolean dielectricPlane=plane.signal()==NativeLightingPlan.Signal.DIELECTRIC_RADIANCE;
                    boolean refinementPlane=plane.signal()==NativeLightingPlan.Signal.DIELECTRIC_REFINEMENT;
                    boolean distancePlane=plane.signal()==NativeLightingPlan.Signal.NORMAL_DISTANCE;
                    boolean indirectPlane=plane.signal()==NativeLightingPlan.Signal.INDIRECT_DIFFUSE;
                    boolean directDetail=plane.signal()==NativeLightingPlan.Signal.DIRECT_GAIN_REFINEMENT;
                    boolean wide=dielectricPlane||refinementPlane||distancePlane||directDetail;
                    boolean floating=(plane.signal()!=NativeLightingPlan.Signal.DIRECT_GAIN&&!indirectPlane)
                            ||frame.encoding()==NativeLightingPlan.Encoding.HDR_FLOAT16;
                    var expected=wide?LightingFrameLease.Format.RGBA32_FLOAT:
                            floating?LightingFrameLease.Format.RGBA16_FLOAT:LightingFrameLease.Format.RGBA8_UNORM;
                    if(plane.format()!=expected || plane.memoryHandle()==0
                            || plane.allocationBytes()<(long)frame.width()*frame.height()*(wide?16:floating?8:4))
                        throw new IllegalArgumentException("Invalid shared lighting allocation");
                    memory[i]=glCreateMemoryObjectsEXT();glMemoryObjectParameteriEXT(memory[i],GL_DEDICATED_MEMORY_OBJECT_EXT,GL_TRUE);
                    glImportMemoryWin32HandleEXT(memory[i],plane.allocationBytes(),GL_HANDLE_TYPE_D3D12_RESOURCE_EXT,plane.memoryHandle());
                    textures[i]=glCreateTextures(GL_TEXTURE_2D);
                    glTextureStorageMem2DEXT(textures[i],1,wide?GL_RGBA32F:floating?GL_RGBA16F:GL_RGBA8,frame.width(),frame.height(),memory[i],0);
                    if(plane.signal()==NativeLightingPlan.Signal.DIRECT_GAIN && gain==0) gain=textures[i];
                    else if(plane.signal()==NativeLightingPlan.Signal.DIRECTIONAL_SPECULAR && specular==0) specular=textures[i];
                    else if((plane.signal()==NativeLightingPlan.Signal.SUN_SHADOW_PENUMBRA||plane.signal()==NativeLightingPlan.Signal.DIRECT_SHADOW_CONTOURS) && penumbra==0) penumbra=textures[i];
                    else if(dielectricPlane && dielectric==0) dielectric=textures[i];
                    else if(refinementPlane && refinement==0) refinement=textures[i];
                    else if(directDetail && directRefinement==0) directRefinement=textures[i];
                    else if(indirectPlane && indirect==0) indirect=textures[i];
                    else if(distancePlane && normalDistance==0) normalDistance=textures[i];
                    else throw new IllegalArgumentException("Missing or duplicate lighting plane");
                }
                if(gain==0) throw new IllegalArgumentException("Direct gain is required");
                check("D3D12 lighting import");
            } catch(RuntimeException|Error failure) {close();throw failure;}
        }
        void waitReady(long value) {
            glSemaphoreParameterui64EXT(semaphore,GL_D3D12_FENCE_VALUE_EXT,value);
            glWaitSemaphoreEXT(semaphore,NO_BUFFERS,textures,layouts);check("Lighting ready wait enqueue");
        }
        void signalDone(long value) {
            glSemaphoreParameterui64EXT(semaphore,GL_D3D12_FENCE_VALUE_EXT,value);
            glSignalSemaphoreEXT(semaphore,NO_BUFFERS,textures,layouts);
            try(var diagnostic=new Timing("delivery.GL_FLUSH")) {glFlush();}
            check("Lighting completion signal enqueue");
        }
        @Override public void close() {
            for(int texture:textures) if(texture!=0) glDeleteTextures(texture);
            for(int allocation:memory) if(allocation!=0) glDeleteMemoryObjectsEXT(allocation);
            if(semaphore!=0) glDeleteSemaphoresEXT(semaphore);
        }
    }
    @Override public void close() {
        if(closed)return;owner();
        // A failed signal/acknowledgement must retain the imported lease. A
        // retry on this same GL queue still follows its original copy commands;
        // it never claims completion without publishing the real shared fence.
        while(!pendingCompletions.isEmpty()){
            var completion=pendingCompletions.getFirst();
            complete(completion);completion.lease().close();
        }
        if(!imports.isEmpty()) {
            // Shutdown only: production frames enqueue GPU dependencies and never CPU-wait for completion.
            long fence=glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE,0);
            if(fence==0) throw new IllegalStateException("Lighting shutdown fence unavailable");
            try {
                glFlush();
                int result=glClientWaitSync(fence,GL_SYNC_FLUSH_COMMANDS_BIT,Duration.ofSeconds(5).toNanos());
                if(result!=GL_ALREADY_SIGNALED && result!=GL_CONDITION_SATISFIED)
                    throw new IllegalStateException("Lighting shutdown did not retire all consumer GPU work");
            } finally {glDeleteSync(fence);}
        }
        for(var imported:imports.values()) imported.close();imports.clear();closed=true;
    }
}

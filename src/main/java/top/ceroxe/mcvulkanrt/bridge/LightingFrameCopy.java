package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteOrder;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.rt.renderer.api.*;
import static top.ceroxe.rt.renderer.api.NativeLightingPlan.Signal.*;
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
public final class LightingFrameCopy implements AutoCloseable {
    private record Key(long generation,long fence,int width,int height,NativeLightingPlan.Encoding encoding,
                       List<LightingFrameLease.Plane> planes) {}
    private static final class Completion {
        final Imported imported;
        final LightingFrameLease lease;
        final long value;
        boolean signaled,flushed,acknowledged;
        Completion(Imported imported,LightingFrameLease lease,long value){
            this.imported=imported;this.lease=lease;this.value=value;
        }
    }
    private static final int[] NO_BUFFERS=new int[0];
    private final Thread owner=Thread.currentThread();
    private final long adapter;
    private final java.util.function.IntSupplier receiverIdentity;
    private final LinkedHashMap<Key,Imported> imports=new LinkedHashMap<>();
    private Completion pending;
    private boolean closed;

    private static int bit(NativeLightingPlan.Signal signal){return 1<<signal.ordinal();}
    /** Metadata only: also used on the producer thread before transferring CPU ownership. */
    public static int validateLayout(LightingFrameLease.Frame frame){
        if(frame.width()<=0||frame.height()<=0||frame.generation()==0||frame.fenceHandle()==0
                ||(frame.readyValue()&1L)==0||frame.completionValue()==0||frame.completionValue()!=frame.readyValue()+1
                ||frame.clock()==null||frame.encoding()==NativeLightingPlan.Encoding.COMPACT_UNORM8)
            throw new IllegalArgumentException("Invalid shared lighting layout or fence pair");
        long pixels=(long)frame.width()*frame.height();
        int received=0;
        for(var plane:frame.planes()){
            var signal=java.util.Objects.requireNonNull(plane.signal());
            if((received&bit(signal))!=0)throw new IllegalArgumentException("Duplicate lighting plane: "+signal);
            received|=bit(signal);
            var expected=switch(signal){
                case DIRECT_GAIN,INDIRECT_DIFFUSE -> frame.encoding()==NativeLightingPlan.Encoding.HDR_FLOAT16
                        ?LightingFrameLease.Format.RGBA16_FLOAT:LightingFrameLease.Format.RGBA8_UNORM;
                case RECEIVER_IDENTITY -> LightingFrameLease.Format.RGBA32_UINT;
                case NORMAL_DISTANCE,DIELECTRIC_RADIANCE,DIELECTRIC_REFINEMENT,DIRECT_GAIN_REFINEMENT -> LightingFrameLease.Format.RGBA32_FLOAT;
                case DIRECT_SHADOW_CONTOURS,SUN_SHADOW_PENUMBRA,DIRECTIONAL_SPECULAR -> LightingFrameLease.Format.RGBA16_FLOAT;
            };
            int bytes=switch(expected){case RGBA32_UINT,RGBA32_FLOAT -> 16;case RGBA16_FLOAT -> 8;case RGBA8_UNORM -> 4;};
            if(plane.format()!=expected||plane.memoryHandle()==0||plane.allocationBytes()/bytes<pixels)
                throw new IllegalArgumentException("Invalid shared lighting allocation: "+signal);
        }
        boolean indirect=(received&bit(INDIRECT_DIFFUSE))!=0;
        if((received&bit(DIRECT_GAIN))==0
                ||(received&(bit(INDIRECT_DIFFUSE)|bit(RECEIVER_IDENTITY)|bit(DIRECT_GAIN_REFINEMENT)))!=0&&(received&bit(NORMAL_DISTANCE))==0
                ||(received&bit(DIELECTRIC_REFINEMENT))!=0&&(received&bit(DIELECTRIC_RADIANCE))==0
                ||(received&bit(DIRECT_SHADOW_CONTOURS))!=0&&(received&bit(SUN_SHADOW_PENUMBRA))!=0
                ||indirect!=(frame.diffuseOutput()==NativeLightingPlan.DiffuseOutput.MATERIAL_INDEPENDENT)
                ||indirect&&frame.encoding()!=NativeLightingPlan.Encoding.HDR_FLOAT16)
            throw new IllegalArgumentException("Incompatible lighting planes at frame "+frame.sequence());
        return received;
    }

    LightingFrameCopy() {this(()->0);}
    LightingFrameCopy(java.util.function.IntSupplier receiverIdentity) {
        this.receiverIdentity=receiverIdentity;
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
        try {
            drainCompletions();
            var frame=lease.frame();
            if(frame.adapterLuid()!=adapter) throw new IllegalStateException("RTXPT and Minecraft must use the same GPU adapter");
            if(gain==0)throw new IllegalArgumentException("Direct gain requires a live destination");
            var key=new Key(frame.generation(),frame.fenceHandle(),frame.width(),frame.height(),frame.encoding(),frame.planes());
            if (OpticalDiagnostics.ENABLED) OpticalDiagnostics.indirectChain("shared-frame-copy",
                    "sequence",frame.sequence(),"generation",frame.generation(),"readyFence",Long.toUnsignedString(frame.fenceHandle()),
                    "readyValue",frame.readyValue(),"completionValue",frame.completionValue(),"extent",frame.width()+"x"+frame.height(),
                    "planes",frame.planes(),"cachedImport",imports.containsKey(key));
            var imported=imports.get(key);
            if(imported==null) {
                validateLayout(frame);
                // RtrSignalFrameRing reuses a slot fence across layout generations,
                // and checks actual consumer completion before changing that layout.
                Key previous=null;
                for(var cached:imports.keySet())if(cached.fence()==key.fence()){previous=cached;break;}
                if(previous==null&&imports.size()>=3)throw new IllegalStateException("Lighting renderer changed without retiring GL imports");
                if(previous!=null&&(Long.compareUnsigned(previous.generation(),key.generation())>=0
                        ||Long.compareUnsigned(frame.readyValue(),imports.get(previous).lastCompletion)<=0))
                    throw new IllegalStateException("Stale or inconsistent lighting slot generation");
                try(var diagnostic=new Timing("delivery.IMAGE_IMPORT")) {imported=new Imported(frame);}
                imports.put(key,imported);
                if(previous!=null)imports.remove(previous).close();
            }
            if(Long.compareUnsigned(frame.readyValue(),imported.lastCompletion)<=0)
                throw new IllegalStateException("Lighting slot fence did not advance");
            // Resolve the paired identity attachment only after this frame's resize.
            int identity=normalDistance!=0&&imported.identity!=0?receiverIdentity.getAsInt():0;
            if(normalDistance!=0&&imported.identity!=0&&identity==0)
                throw new IllegalArgumentException("Missing receiver identity target");
            var completion=new Completion(imported,lease,frame.completionValue());
            try(var diagnostic=new Timing("delivery.GL_READY_ENQUEUE")) {imported.waitReady(frame.readyValue());}
            lease.markImported();
            pending=completion;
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
                }
                if(normalDistance!=0){
                    if(imported.normalDistance==0)throw new IllegalArgumentException("Missing receiver distance plane");
                    glCopyImageSubData(imported.normalDistance,GL_TEXTURE_2D,0,0,0,0,normalDistance,GL_TEXTURE_2D,0,0,0,0,frame.width(),frame.height(),1);
                }
                if(identity!=0){
                    glCopyImageSubData(imported.identity,GL_TEXTURE_2D,0,0,0,0,identity,GL_TEXTURE_2D,0,0,0,0,frame.width(),frame.height(),1);
                }
                check("Lighting plane copy");
                if (OpticalDiagnostics.ENABLED) OpticalDiagnostics.indirectChain("shared-frame-copy-complete",
                        "sequence",frame.sequence(),"generation",frame.generation(),
                        "extent",frame.width()+"x"+frame.height(),"copiedGain",gain!=0,
                        "copiedIndirect",indirect!=0,"copiedReceiver",normalDistance!=0,
                        "copiedPlanes",frame.planes().stream().map(LightingFrameLease.Plane::signal).toList(),
                        "copiedIdentity",identity!=0,"glError",GL_NO_ERROR,"completionFenceValue",completion.value);
            } catch(RuntimeException|Error failure) {
                if (OpticalDiagnostics.ENABLED) OpticalDiagnostics.indirectChain("shared-frame-copy-failed",
                        "sequence",frame.sequence(),"generation",frame.generation(),
                        "extent",frame.width()+"x"+frame.height(),"planes",frame.planes(),
                        "exception",failure.getClass().getName()+":"+failure.getMessage(),
                        "glError",Integer.toHexString(glGetError()));
                throw failure;
            } finally {
                drainCompletions();
            }
            ComponentTiming.count("delivery.importSlots",imports.size());
        }catch(RuntimeException|Error failure){
            if(pending==null||pending.lease!=lease)try{lease.close();}catch(RuntimeException|Error cleanup){failure.addSuppressed(cleanup);}
            throw failure;
        }
    }
    void drainCompletions(){
        owner();
        var completion=pending;
        if(completion==null)return;
        // Only one copy can be outstanding on this GL thread. A failed acknowledgement
        // must never cause a second signal of an already published fence value.
        if(!completion.signaled)try(var diagnostic=new Timing("delivery.GL_COMPLETION_SIGNAL")){
            completion.imported.signalDone(completion.value);
            completion.signaled=true;
        }
        if(!completion.flushed)try(var diagnostic=new Timing("delivery.GL_FLUSH")){
            glFlush();check("Lighting completion flush");completion.flushed=true;
        }
        if(!completion.acknowledged){
            completion.lease.completionSignalEnqueued();
            completion.acknowledged=true;
            completion.imported.lastCompletion=completion.value;
        }
        completion.lease.close();pending=null;
    }
    private static final class Timing implements AutoCloseable {
        private final String name; private final long started=ComponentTiming.start();
        Timing(String name){this.name=name;}
        public void close(){ComponentTiming.end(name,started);}
    }
    private static void check(String action) {
        int error=glGetError();if(error!=GL_NO_ERROR) throw new IllegalStateException(action+": GL error 0x"+Integer.toHexString(error));
    }
    static void configureIdentity(int texture){
        // CopyImage requires texture completeness even before a sampler is bound.
        // The default linear magnification filter is invalid for unsigned integer data.
        glTextureParameteri(texture,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
        glTextureParameteri(texture,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        check("Configure lighting receiver identity texture");
    }
    private static final class Imported implements AutoCloseable {
        final int semaphore;
        long lastCompletion;
        final int[] textures,memory,layouts;
        int gain,specular,penumbra,dielectric,refinement,indirect,normalDistance,directRefinement,identity;
        Imported(LightingFrameLease.Frame frame) {
            textures=new int[frame.planes().size()];memory=new int[textures.length];layouts=new int[textures.length];
            java.util.Arrays.fill(layouts,GL_LAYOUT_GENERAL_EXT);
            semaphore=glGenSemaphoresEXT();
            try {
                glImportSemaphoreWin32HandleEXT(semaphore,GL_HANDLE_TYPE_D3D12_FENCE_EXT,frame.fenceHandle());
                for(int i=0;i<textures.length;i++) {
                    var plane=frame.planes().get(i);
                    int format=switch(plane.format()){
                        case RGBA8_UNORM -> GL_RGBA8;
                        case RGBA16_FLOAT -> GL_RGBA16F;
                        case RGBA32_FLOAT -> GL_RGBA32F;
                        case RGBA32_UINT -> GL_RGBA32UI;
                    };
                    memory[i]=glCreateMemoryObjectsEXT();glMemoryObjectParameteriEXT(memory[i],GL_DEDICATED_MEMORY_OBJECT_EXT,GL_TRUE);
                    glImportMemoryWin32HandleEXT(memory[i],plane.allocationBytes(),GL_HANDLE_TYPE_D3D12_RESOURCE_EXT,plane.memoryHandle());
                    textures[i]=glCreateTextures(GL_TEXTURE_2D);
                    glTextureStorageMem2DEXT(textures[i],1,format,frame.width(),frame.height(),memory[i],0);
                    if(format==GL_RGBA32UI)configureIdentity(textures[i]);
                    switch(plane.signal()){
                        case DIRECT_GAIN -> gain=textures[i];
                        case DIRECTIONAL_SPECULAR -> specular=textures[i];
                        case SUN_SHADOW_PENUMBRA,DIRECT_SHADOW_CONTOURS -> penumbra=textures[i];
                        case DIELECTRIC_RADIANCE -> dielectric=textures[i];
                        case DIELECTRIC_REFINEMENT -> refinement=textures[i];
                        case DIRECT_GAIN_REFINEMENT -> directRefinement=textures[i];
                        case INDIRECT_DIFFUSE -> indirect=textures[i];
                        case NORMAL_DISTANCE -> normalDistance=textures[i];
                        case RECEIVER_IDENTITY -> identity=textures[i];
                    }
                }
                if(gain==0) throw new IllegalArgumentException("Direct gain is required");
                check("D3D12 lighting import");
            } catch(RuntimeException|Error failure) {close();throw failure;}
        }
        void waitReady(long value) {
            glSemaphoreParameterui64EXT(semaphore,GL_D3D12_FENCE_VALUE_EXT,value);
            check("Lighting ready fence value");
            glWaitSemaphoreEXT(semaphore,NO_BUFFERS,textures,layouts);check("Lighting ready wait enqueue");
        }
        void signalDone(long value) {
            glSemaphoreParameterui64EXT(semaphore,GL_D3D12_FENCE_VALUE_EXT,value);
            check("Lighting completion fence value");
            glSignalSemaphoreEXT(semaphore,NO_BUFFERS,textures,layouts);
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
        drainCompletions();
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

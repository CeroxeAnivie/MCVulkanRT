package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.CommandEncoder;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights;
import top.ceroxe.rt.renderer.api.SparseLightSource;
import static org.lwjgl.opengl.GL45C.*;

/** All inputs are geometry or source parameters. Never stores a receiver's last answer. */
final class WorldOcclusion implements AutoCloseable {
    private static final int UNIT=DirectionalCasterField.UNIT;
    private final DirectionalCasterField terrain=new DirectionalCasterField();
    private final ByteBuffer data=ByteBuffer.allocateDirect(80).order(ByteOrder.nativeOrder());
    private final Storage features=new Storage(2),sources=new Storage(3);
    private FeatureShadowMask mask;
    private List<SparseLightSource> indexed;
    private int capacity,generic;
    private final int[] textures=new int[4],samplers=new int[4];
    private GpuBufferSlice uniform;
    void features(FeatureShadowMask value){mask=value;}
    void invalidate(){terrain.invalidate();uniform=null;}
    boolean active(){return uniform!=null;}
    GpuBufferSlice uniform(){return uniform;}

    void prepare(CommandEncoder encoder,CameraFrame camera,boolean enabled,boolean indirect){
        uniform=null;
        if(!enabled)return;
        data.clear();
        var sun=TerrainBridge.environment();var moon=ClientDynamicLights.shadowMoon();
        boolean lunar=sun.sunIntensity()<=0 && moon.active();
        double dx=lunar?moon.x():-sun.sunDirectionX(),dy=lunar?moon.y():-sun.sunDirectionY();
        terrain.prepare(camera,data,dx,dy,mask);
        if(mask!=null){
            var projection=mask.projection.data();
            glNamedBufferData(features.id(),projection,GL_STREAM_DRAW);
            if(WorldFrameCapture.requested())WorldFrameCapture.projectedFeatures(projection);
        }
        if(indexed!=terrain.local.lights())uploadLights();
        data.putFloat(lunar?MinecraftLighting.MOONLIGHT_DIMMING*TerrainBridge.moonlight().weight():0);
        data.putFloat(mask!=null?1:0).putFloat(indirect?0:1).putFloat(indexed.isEmpty()?0:1);
        if(WorldFrameCapture.FIELD && WorldFrameCapture.requested())terrain.capture(data);
        uniform=encoder.transientMemory().uploadGpu(data.flip(),256,GpuBuffer.USAGE_UNIFORM);
    }
    private void uploadLights(){
        var lights=terrain.local.lights();
        var grid=ReceiverLightGrid.pack(lights,terrain.local);
        int bytes=grid.remaining();
        if(bytes>capacity){
            capacity=Math.max(bytes,capacity+capacity/2);
            glNamedBufferData(sources.id(),capacity,GL_DYNAMIC_DRAW);
        }
        glNamedBufferSubData(sources.id(),0,grid);
        indexed=lights;
    }
    void bind(){
        generic=glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
        features.bind();sources.bind();
        bind(UNIT,terrain.texture());bind(LocalCasterField.UNIT,terrain.lampDepth());
        bind(14,terrain.filter());bind(15,terrain.lampFilter());
    }
    private void bind(int unit,int id){
        textures[unit-UNIT]=glGetIntegeri(GL_TEXTURE_BINDING_2D_ARRAY,unit);
        samplers[unit-UNIT]=glGetIntegeri(GL_SAMPLER_BINDING,unit);
        glBindTextureUnit(unit,id);glBindSampler(unit,0);
    }
    void release(){
        int active=glGetInteger(GL_ACTIVE_TEXTURE);
        for(int i=0;i<textures.length;i++){
            glActiveTexture(GL_TEXTURE0+UNIT+i);glBindTexture(GL_TEXTURE_2D_ARRAY,textures[i]);glBindSampler(UNIT+i,samplers[i]);
        }
        glActiveTexture(active);
        features.restore();sources.restore();glBindBuffer(GL_SHADER_STORAGE_BUFFER,generic);
    }
    @Override public void close(){
        terrain.close();sources.close();features.close();indexed=null;capacity=0;mask=null;uniform=null;
    }
    private static final class Storage {
        final int slot;
        int buffer,old;
        long start,size;
        Storage(int slot){this.slot=slot;}
        int id(){if(buffer==0)buffer=glCreateBuffers();return buffer;}
        void bind(){
            if(buffer==0)return;
            old=glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING,slot);
            if(old!=0){start=glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START,slot);size=glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE,slot);}
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,slot,buffer);
        }
        void restore(){
            if(buffer==0)return;
            if(old==0||size==0)glBindBufferBase(GL_SHADER_STORAGE_BUFFER,slot,old);
            else glBindBufferRange(GL_SHADER_STORAGE_BUFFER,slot,old,start,size);
        }
        void close(){if(buffer!=0)glDeleteBuffers(buffer);buffer=0;}
    }
}

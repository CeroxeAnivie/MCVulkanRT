package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;
import top.ceroxe.mcvulkanrt.lighting.ClientBlockLights;

/** Membership only. Coarse rays provide the colours, never this table. */
final class EmitterCells implements AutoCloseable {
    private long revision=-1;
    private GpuTexture texture;
    private GpuTextureView view;
    private final LevelChunk[] chunks=new LevelChunk[256];
    private final long[] changes=new long[256];
    private final ByteBuffer columns=ByteBuffer.allocateDirect(256*16).order(ByteOrder.nativeOrder());
    private final BlockPos.MutableBlockPos pos=new BlockPos.MutableBlockPos();
    private int hashRows;

    static ByteBuffer pack(BlockLightIndex lights){
        return pack(lights,16);
    }
    private static ByteBuffer pack(BlockLightIndex lights,int minimum){
        // Integer positions modulo 65536 are exact in floats. Two loaded
        // cells of one world cannot be a whole period apart.
        int slots=minimum;
        while(slots<2L*lights.sourceCount() && slots<(1<<22))slots*=2;
        if(slots<=lights.sourceCount())return ByteBuffer.allocateDirect(16*minimum);
        int mask=slots-1;
        var data=ByteBuffer.allocateDirect(16*slots).order(ByteOrder.nativeOrder());
        lights.visitDisplayEmitters((x,y,z,kind)->{
            x&=65535;y&=65535;z&=65535;
            int i=BlockLightIndex.hash(x,y,z)&mask;
            while(data.getFloat(i*16+12)!=0)i=(i+1)&mask;
            data.putFloat(i*16,x).putFloat(i*16+4,y).putFloat(i*16+8,z).putFloat(i*16+12,kind);
        });
        return data;
    }

    void prepare(CommandEncoder encoder,BlockLightIndex lights,CameraFrame camera){
        prepareLights(encoder,lights);
        var level=Minecraft.getInstance().level;
        if(level==null || MinecraftLighting.overheadGain()<=0)return;
        int cx=(int)Math.floor(camera.x())>>4,cz=(int)Math.floor(camera.z())>>4;
        var cache=level.getChunkSource();
        for(int z=cz-8;z<cz+8;z++)for(int x=cx-8;x<cx+8;x++){
            int slot=(x&15)+16*(z&15);
            var chunk=cache.getChunk(x,z,ChunkStatus.FULL,false);
            long change=ClientBlockLights.columnRevision(x,z);
            if(chunks[slot]==chunk && changes[slot]==change)continue;
            chunks[slot]=chunk;changes[slot]=change;
            columns.clear();
            for(int j=0;j<16;j++)for(int i=0;i<16;i++){
                int wx=x*16+i,wz=z*16+j;
                int top=chunk==null?0:chunk.getHeight(Heightmap.Types.WORLD_SURFACE,i,j);
                int opaque=0;
                if(chunk!=null && top>=chunk.getMinY()){
                    pos.set(wx,top,wz);
                    var state=chunk.getBlockState(pos);
                    if(state.isSolidRender())opaque=top+32768;
                    else if(state.getBlock() instanceof SlabBlock && chunk.getBlockState(pos.set(wx,top-1,wz)).isSolidRender())opaque=top+32767;
                }
                float span=opaque==0?0:overhangSpan(chunk,wx,top,wz);
                columns.putFloat(wx&65535).putFloat(wz&65535).putFloat(chunk==null?0:top+32768+span).putFloat(opaque);
            }
            var staged=encoder.transientMemory().uploadGpu(columns.flip(),16,GpuBuffer.USAGE_COPY_SRC);
            encoder.copyBufferToTexture(staged,0,0,16,16,texture,(x&15)*16,hashRows+(z&15)*16,16,16,0,0);
        }
    }

    // The integer part remains WORLD_SURFACE. A non-zero fractional tag
    // describes a detached cap, in half-blocks down/up from its top cell's
    // base. The binary fraction is exact even at the biased build ceiling.
    private float overhangSpan(LevelChunk chunk,int x,int top,int z){
        int upper=1;
        for(int n=0;n<=8 && top-n>=chunk.getMinY();n++){
            var state=chunk.getBlockState(pos.set(x,top-n,z));
            if(state.isAir())return n==0?0:(4*n+upper)/64f;
            if(state.isSolidRender())continue;
            if(state.getBlock() instanceof SlabBlock){
                boolean bottom=state.getValue(SlabBlock.TYPE)==SlabType.BOTTOM;
                if(n==0 && bottom)upper=0;
                if(n>0 && !bottom && top-n>chunk.getMinY() && chunk.getBlockState(pos.set(x,top-n-1,z)).isAir())
                    return (4*n+2+upper)/64f;
            }else if(!(state.getBlock() instanceof StairBlock))return 0;
        }
        return 0;
    }

    private void prepareLights(CommandEncoder encoder,BlockLightIndex lights){
        if(revision==lights.revision())return;
        var pixels=pack(lights,256);
        int slots=pixels.remaining()/16;
        int w=Math.min(slots,2048),h=slots/w;
        if(texture==null||texture.getWidth(0)!=w||hashRows!=h){
            close();
            hashRows=h;
            java.util.Arrays.fill(changes,-1);
            var device=RenderSystem.getDevice();
            texture=device.createTexture(()->"MCVulkanRT solid emitter cells",GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_COPY_SRC|GpuTexture.USAGE_TEXTURE_BINDING,
                    GpuFormat.RGBA32_FLOAT,w,h+256,1,1);
            view=device.createTextureView(texture);
        }
        // Blaze3D's direct ByteBuffer upload interprets every component as
        // GL_UNSIGNED_BYTE. Buffer copies use the destination's float type.
        if(TerrainDiffuseReceiver.PBR_TRACE){
            var crc=new java.util.zip.CRC32();
            crc.update(pixels.duplicate());
            top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.info("EMITTER_UPLOAD revision={} slots={} crc32={}",lights.revision(),slots,crc.getValue());
        }
        var staged=encoder.transientMemory().uploadGpu(pixels,16,GpuBuffer.USAGE_COPY_SRC);
        encoder.copyBufferToTexture(staged,0,0,w,h,texture,0,0,w,h,0,0);
        revision=lights.revision();
    }

    GpuTextureView view(){return view;}
    @Override public void close(){
        java.util.Arrays.fill(chunks,null);
        if(view!=null){view.close();view=null;}
        if(texture!=null){texture.close();texture=null;}
        revision=-1;
    }
}

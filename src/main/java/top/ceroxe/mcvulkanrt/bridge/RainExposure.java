package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderSystem;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;

/** Rain reaches the first exposed surface in each column, regardless of where the viewer stands. */
final class RainExposure {
    private static final int SIDE=5, TILES=SIDE*SIDE, TILE_BYTES=16+256*2;
    private final ByteBuffer columns=ByteBuffer.allocateDirect(TILES*TILE_BYTES).order(ByteOrder.nativeOrder());
    private final BlockPos.MutableBlockPos pos=new BlockPos.MutableBlockPos();
    private ClientLevel world;
    private GpuBuffer buffer;
    private long lastTick=Long.MIN_VALUE;
    private int cursor;

    GpuBuffer prepare(CommandEncoder encoder,ClientLevel level,BlockPos eye,boolean raining){
        if(world!=level || buffer==null){
            close(); world=level;
            for(int i=0;i<TILES;i++) columns.putInt(i*TILE_BYTES+8,0);
            buffer=RenderSystem.getDevice().createBuffer(()->"MCVulkanRT exposed rain columns",GpuBuffer.USAGE_UNIFORM|GpuBuffer.USAGE_COPY_DST,columns.duplicate());
        }
        long tick=level.getGameTime();
        if(raining && lastTick!=tick){
            lastTick=tick;
            for(int i=0;i<2;i++){
                int cell=(cursor+12)%TILES;cursor=(cursor+1)%TILES;
                refresh(encoder,(eye.getX()>>4)+cell%SIDE-2,(eye.getZ()>>4)+cell/SIDE-2);
            }
        }
        return buffer;
    }
    private void refresh(CommandEncoder encoder,int cx,int cz){
        int start=(Math.floorMod(cz,SIDE)*SIDE+Math.floorMod(cx,SIDE))*TILE_BYTES;
        var chunk=world.getChunkSource().getChunk(cx,cz,ChunkStatus.FULL,false);
        int valid=chunk!=null?1:0;
        boolean changed=columns.getInt(start)!=cx||columns.getInt(start+4)!=cz||columns.getInt(start+8)!=valid;
        columns.putInt(start,cx).putInt(start+4,cz).putInt(start+8,valid);
        if(chunk!=null)for(int z=0;z<16;z++)for(int x=0;x<16;x++){
            int top=chunk.getHeight(Heightmap.Types.MOTION_BLOCKING,x,z);
            pos.set(cx*16+x,top+1,cz*16+z);
            int height=world.getPrecipitationAt(pos)==Biome.Precipitation.RAIN?top+32768:0xffff;
            int offset=start+16+2*(z*16+x);short value=(short)height;
            if(columns.getShort(offset)!=value){columns.putShort(offset,value);changed=true;}
        }
        if(changed)encoder.writeToBuffer(buffer.slice(start,TILE_BYTES),columns.slice(start,TILE_BYTES));
    }
    void close(){if(buffer!=null)buffer.close();buffer=null;world=null;cursor=0;lastTick=Long.MIN_VALUE;}
}

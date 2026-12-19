package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;

/** Per-section face UVs for the water ray. The section ring owns the lifetime and readiness. */
final class SubmergedFaces {
    // 64 rows of (model, tint RGB), then 256 models * 6 faces * 4 texels.
    private static final int WIDTH=64, HEIGHT=160, CELLS=4096;
    private static final Direction[] FACES={Direction.WEST,Direction.EAST,Direction.DOWN,Direction.UP,Direction.NORTH,Direction.SOUTH};
    private final ByteBuffer data=ByteBuffer.allocateDirect(WIDTH*HEIGHT*4).order(ByteOrder.LITTLE_ENDIAN);
    private final IdentityHashMap<BlockStateModelPart,Integer> models=new IdentityHashMap<>();
    private final ArrayList<BlockStateModelPart> parts=new ArrayList<>();
    private final RandomSource random=RandomSource.create(0);
    private final GpuTexture texture;
    final GpuTextureView view;

    SubmergedFaces(){
        var device=RenderSystem.getDevice();
        texture=device.createTexture(()->"MCVulkanRT submerged faces",GpuTexture.USAGE_TEXTURE_BINDING|GpuTexture.USAGE_COPY_DST,
                GpuFormat.RGBA8_UNORM,WIDTH*25,HEIGHT*3,1,1);
        view=device.createTextureView(texture);
    }

    void begin(){
        models.clear();data.clear();
        for(int i=0;i<CELLS;i++)data.putInt(0);
    }

    void put(ClientLevel level,BlockPos pos,BlockState state,int index){
        var mc=Minecraft.getInstance();
        var model=mc.getModelManager().getBlockStateModelSet().get(state);
        parts.clear();random.setSeed(state.getSeed(pos));model.collectParts(random,parts);
        if(parts.size()!=1)return;
        var part=parts.getFirst();
        Integer id=models.get(part);
        if(id==null){
            if(models.size()>=255)return;
            id=models.size()+1;models.put(part,id);
            for(int i=0;i<6;i++){
                var quads=part.getQuads(FACES[i]);
                int offset=CELLS*4+(id*6+i)*16;
                data.putInt(offset+12,0);
                if(quads.size()==1)writeFace(offset,i/2,quads.getFirst());
            }
        }
        int color=0xffffff;
        var tint=mc.getBlockColors().getTintSources(state);
        if(!tint.isEmpty() && tint.getFirst()!=null)color=tint.getFirst().colorInWorld(state,level,pos);
        data.putInt(index*4,id|(color<<8));
    }

    private void writeFace(int offset,int axis,BakedQuad quad){
        if(quad.materialInfo().tintIndex()>0)return;
        int corners=0;
        for(int i=0;i<4;i++){
            var p=quad.position(i);
            float u=p.get((axis+1)%3),v=p.get((axis+2)%3);
            if((u!=0 && u!=1)||(v!=0 && v!=1))return;
            int corner=(int)u+2*(int)v;
            corners|=1<<corner;
            if(corner==3)continue;
            long uv=quad.packedUV(i);
            data.putShort(offset+4*corner,(short)Math.round(UVPair.unpackU(uv)*65535));
            data.putShort(offset+4*corner+2,(short)Math.round(UVPair.unpackV(uv)*65535));
        }
        if(corners==15)data.putInt(offset+12,quad.materialInfo().isTinted()?2:1);
    }

    void upload(CommandEncoder encoder,int slot){
        int rows=64+((models.size()+1)*24+WIDTH-1)/WIDTH;
        data.position(0).limit(rows*WIDTH*4);
        encoder.writeToTexture(texture,data,0,0,slot%25*WIDTH,slot/25*HEIGHT,WIDTH,rows);
    }

    void close(){view.close();texture.close();}
}

package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.IdentityHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** Camera-local diffuse transport. Keep each world section in a stable texture slot as the eye moves. */
public final class WorldBounceField {
    private static final int SIDE=3, SLOTS=27, EMPTY=0, STOP=1;
    private static final long ABSENT=Long.MIN_VALUE;
    private static final long[] owners=new long[SLOTS];
    private static final byte[] implicitSky=new byte[16*16];
    private static final ByteBuffer brick=ByteBuffer.allocateDirect(4096*4).order(ByteOrder.LITTLE_ENDIAN);
    private static final ByteBuffer frame=ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder());
    private static final IdentityHashMap<BlockState,Integer> colors=new IdentityHashMap<>();
    private static GpuTexture texture;
    private static GpuTextureView view;
    private static ClientLevel world;
    private static int dirty,cursor;
    static { Arrays.fill(owners,ABSENT); }
    private WorldBounceField() {}

    static int slot(int x,int y,int z) {
        return Math.floorMod(x,SIDE)+SIDE*Math.floorMod(z,SIDE)+SIDE*SIDE*Math.floorMod(y,SIDE);
    }
    public static void invalidate(int x,int y,int z) {
        if(world==null)return;
        int i=slot(x,y,z);
        if(owners[i]==SectionPos.asLong(x,y,z))dirty|=1<<i;
    }
    public static void invalidateColumn(ClientLevel level,int x,int z) {
        if(world!=level)return;
        for(int i=0;i<SLOTS;i++){
            long owner=owners[i];
            if(owner!=ABSENT && SectionPos.x(owner)==x && SectionPos.z(owner)==z)dirty|=1<<i;
        }
    }
    static GpuTextureView view(){return view;}

    static GpuBufferSlice prepare(CommandEncoder encoder,ClientLevel level,Vec3 eye) {
        if(level!=world){close();world=level;}
        if(texture==null){
            var device=RenderSystem.getDevice();
            texture=device.createTexture(()->"MCVulkanRT nearby diffuse transport",GpuTexture.USAGE_TEXTURE_BINDING|GpuTexture.USAGE_COPY_DST,
                    GpuFormat.RGBA8_UNORM,16*9,256*3,1,1);
            view=device.createTextureView(texture);
        }
        int x0=(int)Math.floor(eye.x/16)-1,y0=(int)Math.floor(eye.y/16)-1,z0=(int)Math.floor(eye.z/16)-1;
        int ready=0,uploaded=0,next=cursor;
        for(int j=0;j<SLOTS;j++){
            // Begin at the eye on a cold start; rotate thereafter so distant dirt cannot starve.
            int k=(cursor+j+13)%SLOTS,x=x0+k%3,z=z0+k/3%3,y=y0+k/9;
            int i=slot(x,y,z),bit=1<<i;
            long owner=SectionPos.asLong(x,y,z);
            if(owners[i]!=owner || (dirty&bit)!=0){
                if(uploaded<1){
                    writeSection(encoder,level,x,y,z,i);
                    owners[i]=owner;dirty&=~bit;uploaded++;next=(cursor+j+1)%SLOTS;
                }
            }
            if(owners[i]==owner)ready|=bit;
        }
        cursor=next;
        frame.clear();frame.putFloat((float)(eye.x-16.*x0)).putFloat((float)(eye.y-16.*y0)).putFloat((float)(eye.z-16.*z0)).putFloat(0);
        frame.putInt(Math.floorMod(x0,3)).putInt(Math.floorMod(y0,3)).putInt(Math.floorMod(z0,3)).putInt(ready).flip();
        return encoder.transientMemory().uploadGpu(frame,256,GpuBuffer.USAGE_UNIFORM);
    }
    private static void writeSection(CommandEncoder enc,ClientLevel level,int x,int y,int z,int slot) {
        var chunk=level.getChunkSource().getChunkNow(x,z);
        int index=level.getSectionIndexFromSectionY(y);
        var section=chunk==null || index<0 || index>=chunk.getSections().length ? null : chunk.getSection(index);
        var key=SectionPos.of(x,y,z);
        var engine=level.getLightEngine();
        var sky=engine.getLayerListener(LightLayer.SKY).getDataLayerData(key);
        var block=engine.getLayerListener(LightLayer.BLOCK).getDataLayerData(key);
        var pos=new BlockPos.MutableBlockPos();
        int rgbFallback=chunk==null ? STOP:EMPTY;
        boolean hasBlocks=section!=null && !section.hasOnlyAir();
        // In a missing sky layer the light engine resolves to the same value
        // down the entire local column. Borrow it once, not for all 4096 cells.
        if(chunk!=null && sky==null){
            for(int iz=0;iz<16;iz++)for(int ix=0;ix<16;ix++){
                int value=level.getBrightness(LightLayer.SKY,pos.set(x*16+ix,y*16,z*16+iz));
                implicitSky[iz*16+ix]=(byte)value;
            }
        }
        brick.clear();
        for(int iy=0;iy<16;iy++)for(int iz=0;iz<16;iz++)for(int ix=0;ix<16;ix++){
            var state=hasBlocks?section.getBlockState(ix,iy,iz):null;
            int rgb=rgbFallback,light=0;
            if(state!=null && !state.isAir()){
                if(state.isSolidRender()){
                    var color=colors.get(state);
                    if(color==null){color=meanSurfaceColor(state);colors.put(state,color);}
                    rgb=color;light=state.getLightEmission();
                } else rgb=STOP; // Unknown coverage, cutouts and media never masquerade as air or a diffuse wall.
            }else if(chunk!=null){
                // Sky data is implicit in empty sections above the last materialized light layer.
                int skyLevel=sky!=null?sky.get(ix,iy,iz):implicitSky[iz*16+ix];
                light=(skyLevel<<4)|(block==null?0:block.get(ix,iy,iz));
            }
            brick.putInt((rgb>>>16&255)|(rgb&0xff00)|((rgb&255)<<16)|(light<<24));
        }
        brick.flip();enc.writeToTexture(texture,brick,0,0,slot%9*16,slot/9*256,16,256);
    }
    private static int meanSurfaceColor(BlockState state) {
        var sprite=Minecraft.getInstance().getModelManager().getBlockStateModelSet().getParticleMaterial(state).sprite().contents();
        var pixels=((SpritePixels)(Object)sprite).mcvulkanrt$image();
        int r=0,g=0,b=0,n=0;
        for(int j=0;j<4;j++)for(int i=0;i<4;i++){
            int c=pixels.getPixel((2*i+1)*sprite.width()/8,(2*j+1)*sprite.height()/8);
            if((c>>>24)<128)continue;
            r+=c>>16&255;g+=c>>8&255;b+=c&255;n++;
        }
        return n==0?STOP:Math.max(2,r/n<<16|g/n<<8|b/n);
    }
    static void close(){
        if(world==null && texture==null)return;
        if(view!=null){view.close();view=null;}if(texture!=null){texture.close();texture=null;}
        world=null;colors.clear();Arrays.fill(owners,ABSENT);dirty=cursor=0;
    }
}

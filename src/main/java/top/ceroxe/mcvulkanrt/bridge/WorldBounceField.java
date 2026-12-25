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
    private static final int SIDE=5, HEIGHT=3, PLANE=SIDE*SIDE, SLOTS=PLANE*HEIGHT, EMPTY=0, STOP=1;
    // Nonzero RGB + alpha 32..47 is a lit filter block, 48..63 a thin pane.
    // Air uses zero RGB, so its packed skylight and block light cannot collide with this tag.
    private static final int FILTER=32;
    private static final int PARTIAL_OCCLUDER=64;
    private static final long ABSENT=Long.MIN_VALUE;
    private static final long[] owners=new long[SLOTS];
    private static final byte[] implicitSky=new byte[16*16];
    private static final ByteBuffer brick=ByteBuffer.allocateDirect(4096*4).order(ByteOrder.LITTLE_ENDIAN);
    private static final int HEADER=48, LIGHTS=HEADER+16*SLOTS;
    private static final int IRRADIANCE=LIGHTS+16*PracticalLights.LIMIT;
    private static final ByteBuffer frame=ByteBuffer.allocateDirect(IRRADIANCE+16).order(ByteOrder.nativeOrder());
    private static final int[] ready=new int[3];
    private static final PracticalLights[] lights=new PracticalLights[SLOTS];
    private static final PracticalLights.Nearby nearby=new PracticalLights.Nearby();
    private static long lightAnchor=ABSENT;
    private static int originX,originY,originZ;
    private static final boolean[] dirty=new boolean[SLOTS];
    private static final EmittingPool[] pools=new EmittingPool[SLOTS];
    private static final IdentityHashMap<BlockState,Integer> colors=new IdentityHashMap<>();
    private static GpuTexture texture;
    private static GpuTextureView view;
    private static SubmergedFaces faces;
    private static ClientLevel world;
    private static int cursor;
    static { Arrays.fill(owners,ABSENT);Arrays.setAll(pools,i->new EmittingPool());Arrays.setAll(lights,i->new PracticalLights()); }
    private WorldBounceField() {}

    static int slot(int x,int y,int z) {
        return Math.floorMod(x,SIDE)+SIDE*Math.floorMod(z,SIDE)+PLANE*Math.floorMod(y,HEIGHT);
    }
    public static void invalidate(int x,int y,int z) {
        if(world==null)return;
        SectionIrradiance.invalidate(x,y,z);
        int i=slot(x,y,z);
        if(owners[i]==SectionPos.asLong(x,y,z))dirty[i]=true;
    }
    public static void invalidateColumn(ClientLevel level,int x,int z) {
        if(world!=level)return;
        SectionIrradiance.invalidateColumn(x,z);
        for(int i=0;i<SLOTS;i++){
            long owner=owners[i];
            if(owner!=ABSENT && SectionPos.x(owner)==x && SectionPos.z(owner)==z)dirty[i]=true;
        }
    }
    static GpuTextureView view(){return view;}
    /** Render-thread snapshot for comparisons of fully populated light fields. */
    public static boolean settled(ClientLevel level){
        if(world!=level||texture==null||!SectionIrradiance.settled())return false;
        for(int i=0;i<SLOTS;i++)if(dirty[i]||(ready[i>>>5]&(1<<(i&31)))==0)return false;
        return true;
    }
    static GpuTextureView faces(){return faces.view;}

    public static int mapLight(net.minecraft.client.renderer.entity.state.ItemFrameRenderState state,int packed){
        // ItemFrameRenderer submits before the opaque draw sets worldPresented. Use
        // the last completed terrain state and only the field belonging to this world.
        if(state.isGlowFrame || world==null || Minecraft.getInstance().level!=world
                || top.ceroxe.mcvulkanrt.RenderStatus.current().mode()!=top.ceroxe.mcvulkanrt.RenderStatus.Mode.ACTIVE
                || !WorldAtmosphere.dryMineralView() || !top.ceroxe.mcvulkanrt.RenderSettings.LOCAL_DIFFUSE_FILL.enabled())return packed;
        return FramedMapLight.sample(world,state,packed,nearby,originX,originY,originZ);
    }

    static GpuBufferSlice prepare(CommandEncoder encoder,ClientLevel level,Vec3 eye) {
        if(level!=world){close();world=level;}
        if(texture==null){
            var device=RenderSystem.getDevice();
            texture=device.createTexture(()->"MCVulkanRT nearby diffuse transport",GpuTexture.USAGE_TEXTURE_BINDING|GpuTexture.USAGE_COPY_DST,
                    GpuFormat.RGBA8_UNORM,16*PLANE,256*HEIGHT,1,1);
            view=device.createTextureView(texture);
            faces=new SubmergedFaces();
        }
        int x0=(int)Math.floor(eye.x/16)-SIDE/2,y0=(int)Math.floor(eye.y/16)-1,z0=(int)Math.floor(eye.z/16)-SIDE/2;
        originX=x0*16;originY=y0*16;originZ=z0*16;
        int uploaded=0,next=cursor;
        Arrays.fill(ready,0);
        for(int j=0;j<SLOTS;j++){
            // Begin at the eye on a cold start; rotate thereafter so distant dirt cannot starve.
            int k=(cursor+j+SLOTS/2)%SLOTS,x=x0+k%SIDE,z=z0+k/SIDE%SIDE,y=y0+k/PLANE;
            int i=slot(x,y,z);
            long owner=SectionPos.asLong(x,y,z);
            if(owners[i]!=owner || dirty[i]){
                if(uploaded<1){
                    writeSection(encoder,level,x,y,z,i);
                    owners[i]=owner;dirty[i]=false;uploaded++;next=(cursor+j+1)%SLOTS;
                }
            }
            if(owners[i]==owner)ready[i>>>5]|=1<<(i&31);
        }
        cursor=next;
        frame.clear();frame.putFloat((float)(eye.x-16.*x0)).putFloat((float)(eye.y-16.*y0)).putFloat((float)(eye.z-16.*z0)).putFloat(0);
        frame.putInt(Math.floorMod(x0,SIDE)).putInt(Math.floorMod(y0,HEIGHT)).putInt(Math.floorMod(z0,SIDE)).putInt(0);
        frame.putInt(ready[0]).putInt(ready[1]).putInt(ready[2]).putInt(0);
        int count=0;
        int ex=(int)Math.floor(eye.x),ey=(int)Math.floor(eye.y),ez=(int)Math.floor(eye.z);
        long anchor=BlockPos.asLong(ex,ey,ez);
        // Moving sources can change position, color or lifetime while the camera
        // and resident sections stay fixed, so rebuild the small ranked table each frame.
        boolean rebuild=true;
        if(rebuild){nearby.clear();lightAnchor=anchor;}
        for(int i=0;i<SLOTS;i++){
            var pool=pools[i];
            if((ready[i>>>5]&(1<<(i&31)))==0)continue;
            long key=owners[i];
            if(rebuild)nearby.include(lights[i],(SectionPos.x(key)-x0)*16,(SectionPos.y(key)-y0)*16,(SectionPos.z(key)-z0)*16,
                    ex-x0*16+.5f,ey-y0*16+.5f,ez-z0*16+.5f);
            if(pool.area==0)continue;
            frame.putFloat((SectionPos.x(key)-x0)*16+pool.x+.5f).putFloat((SectionPos.y(key)-y0)*16+pool.y+1.02f)
                    .putFloat((SectionPos.z(key)-z0)*16+pool.z+.5f).putFloat(pool.area);
            count++;
        }
        // Native sparse lights carry RGB, but their DYNAMIC layer is only a host
        // lightmap correction in this renderer. Feed the same moving emitters into
        // the local practical-light table so receivers get colored direct light.
        if(rebuild) for(var source:top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.currentSources())
            nearby.include(source.x()-x0*16.0,source.y()-y0*16.0,source.z()-z0*16.0,
                    Math.round(source.level()),source.rgb(),ex-x0*16+.5f,ey-y0*16+.5f,ez-z0*16+.5f);
        frame.putFloat(12,count);
        nearby.write(frame,LIGHTS);frame.putInt(28,nearby.count);
        SectionIrradiance.prepare(encoder,level,eye,x0+SIDE/2,y0+1,z0+SIDE/2,frame,IRRADIANCE);
        // The binding range must cover the statically declared GLSL array even when its active prefix is empty.
        frame.position(frame.capacity()).flip();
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
        faces.begin();
        var pool=pools[slot];pool.reset();
        var sources=lights[slot];sources.clear();
        for(int iy=0;iy<16;iy++){
        for(int iz=0;iz<16;iz++)for(int ix=0;ix<16;ix++){
            var state=hasBlocks?section.getBlockState(ix,iy,iz):null;
            int rgb=rgbFallback,light=0;
            if(state!=null && !state.isAir()){
                var color=colors.get(state);
                if(color==null){color=surfaceCell(state);colors.put(state,color);}
                rgb=color&0xffffff;light=color>>>24;
                if(light<32 && rgb>STOP){
                    // Interior faces are never water terminals. Keep boundary
                    // candidates independent of neighbouring section load order.
                    if(ix==0||ix==15||iy==0||iy==15||iz==0||iz==15||
                            section.getBlockState(ix-1,iy,iz).is(net.minecraft.world.level.block.Blocks.WATER)||
                            section.getBlockState(ix+1,iy,iz).is(net.minecraft.world.level.block.Blocks.WATER)||
                            section.getBlockState(ix,iy-1,iz).is(net.minecraft.world.level.block.Blocks.WATER)||
                            section.getBlockState(ix,iy+1,iz).is(net.minecraft.world.level.block.Blocks.WATER)||
                            section.getBlockState(ix,iy,iz-1).is(net.minecraft.world.level.block.Blocks.WATER)||
                            section.getBlockState(ix,iy,iz+1).is(net.minecraft.world.level.block.Blocks.WATER))
                        faces.put(level,pos.set(x*16+ix,y*16+iy,z*16+iz),state,brick.position()/4);
                }
                if((light==FILTER || light==FILTER+16) && block!=null)light+=block.get(ix,iy,iz);
                int output=state.getLightEmission();
                if(output>=10 && !state.is(net.minecraft.world.level.block.Blocks.LAVA))
                    sources.offer(ix,iy,iz,output,(top.ceroxe.mcvulkanrt.lighting.EmissionMaterials.block(state).rgb()&0xffffff)
                            |(state.getBlock() instanceof net.minecraft.world.level.block.BaseTorchBlock?PracticalLights.TORCH_PAYLOAD:0),false);
                // Only an illuminated filter touching open space can scatter light out into the room.
                // Never register it with the native emitter list or count it as primary emission.
                if(light>=FILTER && light<64 && (light&15)>=9 &&
                        (ix>0 && section.getBlockState(ix-1,iy,iz).isAir() || ix<15 && section.getBlockState(ix+1,iy,iz).isAir() ||
                         iy>0 && section.getBlockState(ix,iy-1,iz).isAir() || iy<15 && section.getBlockState(ix,iy+1,iz).isAir() ||
                         iz>0 && section.getBlockState(ix,iy,iz-1).isAir() || iz<15 && section.getBlockState(ix,iy,iz+1).isAir() ||
                         (ix==0 || ix==15 || iy==0 || iy==15 || iz==0 || iz==15) && hasOpenNeighbour(level,pos,x*16+ix,y*16+iy,z*16+iz))){
                    int colour=state.getBlock() instanceof net.minecraft.world.level.block.StainedGlassPaneBlock pane?
                            pane.getColor().getTextureDiffuseColor():((net.minecraft.world.level.block.StainedGlassBlock)state.getBlock()).getColor().getTextureDiffuseColor();
                    sources.offer(ix,iy,iz,light&15,colour&0xffffff,true);
                }
                if(state.is(net.minecraft.world.level.block.Blocks.LAVA)){
                    var above=iy<15?section.getBlockState(ix,iy+1,iz):chunk.getBlockState(pos.set(x*16+ix,y*16+16,z*16+iz));
                    if(above.isAir())pool.add(ix,iz);
                }
            }else if(chunk!=null){
                // Sky data is implicit in empty sections above the last materialized light layer.
                int skyLevel=sky!=null?sky.get(ix,iy,iz):implicitSky[iz*16+ix];
                light=(skyLevel<<4)|(block==null?0:block.get(ix,iy,iz));
            }
            brick.putInt((rgb>>>16&255)|(rgb&0xff00)|((rgb&255)<<16)|(light<<24));
        }
        pool.finishLayer(iy);
        }
        brick.flip();enc.writeToTexture(texture,brick,0,0,slot%PLANE*16,slot/PLANE*256,16,256);
        faces.upload(enc,slot);
    }
    private static int surfaceCell(BlockState state) {
        // Preserve STOP for ordinary bounce and visibility rays. Only the water
        // resolve can cross this tag; waterlogged solids keep their own shape.
        if(state.is(net.minecraft.world.level.block.Blocks.WATER))return 65<<24 | STOP;
        var emission=top.ceroxe.mcvulkanrt.lighting.EmissionMaterials.block(state);
        if(emission.level()==0){
            var block=state.getBlock();
            var dye=block instanceof net.minecraft.world.level.block.StainedGlassBlock glass ? glass.getColor()
                    : block instanceof net.minecraft.world.level.block.StainedGlassPaneBlock pane ? pane.getColor() : null;
            if(dye!=null){
                int rgb=dye.getTextureDiffuseColor();
                double width=OpticalBlockMaterials.isPane(state)?2./16.:1.;
                return (width==1.?FILTER:FILTER+16)<<24 | transmission(rgb>>16,width)<<16 | transmission(rgb>>8,width)<<8 | transmission(rgb,width);
            }
        }
        if(state.isSolidRender())return meanSurfaceColor(state) | emission.level()<<24;
        if(emission.level()>0)return Math.max(2,emission.rgb()) | (128+emission.level())<<24;
        // Cache a conservative envelope for partial opaque shapes. A staircase, rail or
        // bottom slab must not cast a solid cube's silhouette across a large luminous pool.
        var shape=state.getOcclusionShape();
        if(shape.isEmpty())return STOP;
        var box=shape.bounds();
        int lo=lowerBound(box.minX)|(lowerBound(box.minY)<<4)|(lowerBound(box.minZ)<<8);
        int hi=upperBound(box.maxX)|(upperBound(box.maxY)<<4)|(upperBound(box.maxZ)<<8);
        return lo==0 && hi==4095?STOP:PARTIAL_OCCLUDER<<24|lo|hi<<12;
    }
    private static boolean hasOpenNeighbour(ClientLevel level,BlockPos.MutableBlockPos pos,int x,int y,int z){
        for(var dir:FACES)if(level.getBlockState(pos.set(x+dir.getStepX(),y+dir.getStepY(),z+dir.getStepZ())).isAir())return true;
        return false;
    }
    private static final net.minecraft.core.Direction[] FACES=net.minecraft.core.Direction.values();
    private static int lowerBound(double x){return (int)Math.clamp(Math.floor(x*15),0,15);}
    private static int upperBound(double x){return (int)Math.clamp(Math.ceil(x*15),0,15);}
    private static int transmission(int channel,double width){
        return (int)Math.round(255*Math.pow(TerrainOptics.stainedUnitTransmission(channel&255),width));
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
        if(faces!=null){faces.close();faces=null;}
        world=null;colors.clear();Arrays.fill(owners,ABSENT);Arrays.fill(dirty,false);cursor=0;lightAnchor=ABSENT;
        nearby.clear();FramedMapLight.clear();SectionIrradiance.close();
    }
}

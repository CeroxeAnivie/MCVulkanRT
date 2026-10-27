package top.ceroxe.mcvulkanrt.renderer;

import java.util.*;
import java.nio.ByteBuffer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.*;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.rt.renderer.api.*;

/** Physical block/fluid volumes. Native section surface meshes are never declared closed. */
public final class MediumScene {
    private static final long BASE=1L<<50;
    private static final Map<BlockPos,Long> changes=new HashMap<>();
    private static long changeSequence;
    public static void changed(BlockPos pos) {
        int x=pos.getX()>>4,y=pos.getY()>>4,z=pos.getZ()>>4;
        for(int dy=-1;dy<=1;dy++) for(int dz=-1;dz<=1;dz++) for(int dx=-1;dx<=1;dx++)
            changes.put(new BlockPos((x+dx)*16,(y+dy)*16,(z+dz)*16),++changeSequence);
    }
    public static void clearChanges() {changes.clear();changeSequence=0;}
    private record Definition(EnvironmentState.Medium medium,float roughness,float transmission) {}
    private record Shape(Definition definition,float nw,float sw,float se,float ne) {}
    private static final Map<Block,Definition> definitions=new IdentityHashMap<>();
    private static final Set<Block> nonDielectrics=Collections.newSetFromMap(new IdentityHashMap<>());
    private static final class SharedShape {
        final long id;int references;
        SharedShape(long id) {this.id=id;}
    }
    private record Entry(LevelChunkSection section,long changed,List<Long> ids) {}
    private final Map<BlockPos,Entry> retained=new HashMap<>();
    private final Map<Shape,SharedShape> shapes=new HashMap<>();
    private final Map<Long,SharedShape> instanceShapes=new HashMap<>();
    private final Set<BlockPos> wanted=new HashSet<>();
    private long next=BASE;
    private int count;
    int count() {return count;}
    boolean synchronize(TerrainFrame frame,SceneTransaction.Builder transaction) {
        if(ShadowShaders.mediaDisabled()) return false;
        var level=Minecraft.getInstance().level;
        if(level==null) return false;
        if(retained.isEmpty()) waterDefinition=waterDefinition(frame);
        wanted.clear();
        for(var section:frame.sections()) wanted.add(new BlockPos(section.x(),section.y(),section.z()));
        var camera=Minecraft.getInstance().gameRenderer.mainCamera().position();
        int cx=(int)Math.floor(camera.x/16)*16,cy=(int)Math.floor(camera.y/16)*16,cz=(int)Math.floor(camera.z/16)*16;
        // Include full interior cells even where vanilla has no exposed fluid surface to submit.
        for(int dy=-1;dy<=1;dy++) for(int dz=-1;dz<=1;dz++) for(int dx=-1;dx<=1;dx++)
            wanted.add(new BlockPos(cx+dx*16,cy+dy*16,cz+dz*16));
        boolean dirty=false;count=0;
        for(var origin:wanted) {
            if(!level.hasChunk(origin.getX()>>4,origin.getZ()>>4) || level.isOutsideBuildHeight(origin.getY())) continue;
            var chunk=level.getChunk(origin.getX()>>4,origin.getZ()>>4);
            var section=chunk.getSection(chunk.getSectionIndex(origin.getY()));
            long revision=changes.getOrDefault(origin,0L);
            var old=retained.get(origin);
            if(old!=null && old.section==section && old.changed==revision) {count+=old.ids.size();continue;}
            if(old!=null) for(long id:old.ids) remove(id,transaction);
            List<Long> ids=new ArrayList<>();
            if(section.maybeHas(MediumScene::candidate)) build(level,section,origin,ids,transaction);
            retained.put(origin,new Entry(section,revision,ids));count+=ids.size();dirty=true;
        }
        for(var iterator=retained.entrySet().iterator();iterator.hasNext();) {
            var old=iterator.next();
            if(wanted.contains(old.getKey()) && level.hasChunk(old.getKey().getX()>>4,old.getKey().getZ()>>4)) continue;
            for(long id:old.getValue().ids) remove(id,transaction);
            iterator.remove();dirty=true;
        }
        // Drop revisions for sections no longer owned or wanted; future admission scans afresh.
        changes.keySet().removeIf(key->!wanted.contains(key)&&!retained.containsKey(key));
        for(var iterator=shapes.entrySet().iterator();iterator.hasNext();) {
            var shared=iterator.next().getValue();
            if(shared.references!=0) continue;
            transaction.removeMesh(shared.id).removeMaterial(shared.id);iterator.remove();dirty=true;
        }
        return dirty;
    }
    private void remove(long id,SceneTransaction.Builder transaction) {
        transaction.removeInstance(id);
        var shared=instanceShapes.remove(id);if(shared!=null) shared.references--;
    }
    private static boolean candidate(BlockState state) {
        var fluid = state.getFluidState();
        return fluid.is(FluidTags.WATER) || fluid.is(FluidTags.LAVA) || glass(state)!=null;
    }
    private static Definition glass(BlockState state) {
        var block=state.getBlock();
        if(nonDielectrics.contains(block)) return null;
        var cached=definitions.get(block);if(cached!=null) return cached;
        String name=BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
        boolean dielectric=name.contains("glass") || name.equals("ice") || name.equals("frosted_ice")
                || name.matches("frosted_ice_[0-3]");
        if(name.equals("packed_ice") || name.equals("blue_ice")) dielectric=false;
        if(!dielectric) {nonDielectrics.add(block);return null;}
        int color=state.getBlock() instanceof StainedGlassBlock stained?stained.getColor().getTextureDiffuseColor()
                :state.getBlock() instanceof StainedGlassPaneBlock pane?pane.getColor().getTextureDiffuseColor():0xffffffff;
        float r=((color>>>16)&255)/255f,g=((color>>>8)&255)/255f,b=(color&255)/255f;
        boolean ice=name.contains("ice"),tinted=name.equals("tinted_glass");
        float a=.7f,base=tinted?1.5f:.002f;
        var medium=EnvironmentState.Medium.builder().absorption(a*(1-r)+base,a*(1-g)+base,a*(1-b)+base)
                .scattering(ice?.02f:0,ice?.02f:0,ice?.02f:0).density(1)
                .indexOfRefraction(ice?1.31f:1.52f).build();
        var definition=new Definition(medium,ice?.09f:.045f,ice?.78f:.98f);definitions.put(block,definition);return definition;
    }
    private static final Definition WATER=new Definition(EnvironmentState.Medium.builder()
            .absorption(.04f,.015f,.008f).scattering(.012f,.018f,.02f).density(1)
            .indexOfRefraction(1.333f).phaseAnisotropy(.2f).build(),.035f,.995f);
    /** Lava is a distinct hot, absorbing liquid, not tinted water or glass. */
    private static final Definition LAVA=new Definition(EnvironmentState.Medium.builder()
            .absorption(.08f,.34f,.8f).scattering(.025f,.012f,.004f).emission(1.2f,.16f,.015f)
            .density(1).indexOfRefraction(1.335f).phaseAnisotropy(.05f).build(),.12f,.92f);
    private Definition waterDefinition=WATER;
    private void build(ClientLevel level,LevelChunkSection section,BlockPos origin,List<Long> ids,SceneTransaction.Builder transaction) {
        Shape[] grid=new Shape[4096];
        var position=new BlockPos.MutableBlockPos();
        for(int y=0;y<16;y++) for(int z=0;z<16;z++) for(int x=0;x<16;x++) {
            var state=section.getBlockState(x,y,z);
            position.set(origin.getX()+x,origin.getY()+y,origin.getZ()+z);
            var definition=glass(state);
            if(definition!=null) {
                var shape=state.getShape(level,position);
                if(shape==Shapes.block()) grid[x|z<<4|y<<8]=new Shape(definition,1,1,1,1);
                else for(var box:shape.toAabbs()) addBox(origin,x,y,z,box,definition,ids,transaction);
            }
            var fluid=state.getFluidState();
            if(!fluid.is(FluidTags.WATER) && !fluid.is(FluidTags.LAVA)) continue;
            Fluid type=fluid.getType();
            Definition fluidDefinition=fluid.is(FluidTags.LAVA) ? LAVA : waterDefinition;
            float h=height(level,type,position);
            if(state.getBlock() instanceof LiquidBlock) {
                float n=height(level,type,position.north()),s=height(level,type,position.south());
                float e=height(level,type,position.east()),w=height(level,type,position.west());
                grid[x|z<<4|y<<8]=new Shape(fluidDefinition,
                        corner(level,type,position.north().west(),h,n,w),corner(level,type,position.south().west(),h,s,w),
                        corner(level,type,position.south().east(),h,s,e),corner(level,type,position.north().east(),h,n,e));
            } else {
                // Fluid-logged shapes use disjoint native voxel boxes, excluding solid occupancy.
                var water=Shapes.join(Shapes.box(0,0,0,1,h,1),state.getShape(level,position),BooleanOp.ONLY_FIRST);
                for(var box:water.toAabbs()) addBox(origin,x,y,z,box,fluidDefinition,ids,transaction);
            }
        }
        for(int y=0;y<16;y++) for(int z=0;z<16;z++) for(int x=0;x<16;x++) {
            int index=x|z<<4|y<<8;var shape=grid[index];if(shape==null) continue;
            boolean flat=shape.nw==shape.sw&&shape.nw==shape.se&&shape.nw==shape.ne;
            int endX=x+1,endZ=z+1,endY=y+1;
            if(flat) {
                while(endX<16&&shape.equals(grid[endX|z<<4|y<<8])) endX++;
                outer:while(endZ<16) {
                    for(int xx=x;xx<endX;xx++) if(!shape.equals(grid[xx|endZ<<4|y<<8])) break outer;
                    endZ++;
                }
                if(shape.nw==1) outer:while(endY<16) {
                    for(int zz=z;zz<endZ;zz++) for(int xx=x;xx<endX;xx++) if(!shape.equals(grid[xx|zz<<4|endY<<8])) break outer;
                    endY++;
                }
            }
            for(int yy=y;yy<endY;yy++) for(int zz=z;zz<endZ;zz++) for(int xx=x;xx<endX;xx++) grid[xx|zz<<4|yy<<8]=null;
            add(origin.getX()+x,origin.getY()+y,origin.getZ()+z,endX-x,endY-y,endZ-z,shape,ids,transaction);
        }
    }
    private void addBox(BlockPos origin,int x,int y,int z,AABB box,Definition definition,List<Long> ids,SceneTransaction.Builder transaction) {
        add(origin.getX()+x+box.minX,origin.getY()+y+box.minY,origin.getZ()+z+box.minZ,
                box.maxX-box.minX,box.maxY-box.minY,box.maxZ-box.minZ,new Shape(definition,1,1,1,1),ids,transaction);
    }
    private void add(double x,double y,double z,double sx,double sy,double sz,Shape shape,List<Long> ids,SceneTransaction.Builder transaction) {
        var shared=shapes.get(shape);
        if(shared==null) {
            shared=new SharedShape(++next);shapes.put(shape,shared);long mesh=shared.id;
            transaction.upsert(MaterialAsset.builder(mesh).doubleSided(true).transmission(shape.definition.transmission)
                    .roughness(shape.definition.roughness).indexOfRefraction(shape.definition.medium.indexOfRefraction()).build());
            transaction.upsert(prism(mesh,mesh,shape.nw,shape.sw,shape.se,shape.ne));
        }
        long mesh=shared.id;
        long id=++next;
        shared.references++;instanceShapes.put(id,shared);
        // Overlap adjacent cell closures beyond the ray-offset band. Equal-IOR crossings
        // then preserve one medium instead of creating a fictitious air interface at a shared cap.
        double overlap=.0025;
        transaction.upsert(SceneInstance.builder(id,mesh).visibilityMask(8)
                .transform(new AffineTransform(new float[]{(float)(sx+2*overlap),0,0,(float)(x-overlap),0,(float)(sy+2*overlap),0,(float)(y-overlap),0,0,(float)(sz+2*overlap),(float)(z-overlap)}))
                .mediumBoundary(MediumBoundaryState.builder(shape.definition.medium)
                        .priority(shape.definition==waterDefinition || shape.definition==LAVA ? 1 : 2).build()).build());
        ids.add(id);
    }
    static MeshAsset prism(long id,long material,float nw,float sw,float se,float ne) {
        return MeshAsset.triangles(id,new float[]{0,0,0,1,0,0,1,0,1,0,0,1,0,nw,0,1,ne,0,1,se,1,0,sw,1},
                new int[]{0,1,2,0,2,3,4,7,6,4,6,5,0,4,5,0,5,1,1,5,6,1,6,2,2,6,7,2,7,3,3,7,4,3,4,0},material);
    }
    private static float height(ClientLevel level,Fluid type,BlockPos pos) {
        var state=level.getBlockState(pos);var fluid=state.getFluidState();
        if(type.isSame(fluid.getType())) return type.isSame(level.getFluidState(pos.above()).getType())?1:fluid.getOwnHeight();
        return state.isSolid()?-1:0;
    }
    private static float corner(ClientLevel level,Fluid type,BlockPos diagonal,float self,float a,float b) {
        if(self>=1||a>=1||b>=1) return 1;
        float diagonalHeight=a>0||b>0?height(level,type,diagonal):-1;
        if(diagonalHeight>=1) return 1;
        float sum=0,weight=0;
        for(float value:new float[]{self,a,b,diagonalHeight}) if(value>=0) {float w=value>=.8f?10:1;sum+=value*w;weight+=w;}
        return sum/weight;
    }
    /** Preserve the tint already authored by Minecraft's biome-aware water mesh. */
    private static Definition waterDefinition(TerrainFrame frame) {
        double red=0,green=0,blue=0;long samples=0;
        for(var section:frame.sections()) {
            if(section.mesh().layer!=net.minecraft.client.renderer.chunk.ChunkSectionLayer.TRANSLUCENT) continue;
            ByteBuffer vertices=section.mesh().vertices();
            for(int i=0;i<section.mesh().vertexCount;i++) {
                int color=vertices.getInt(i*28+12), alpha=(color>>>24)&255;
                if(alpha==0) continue;
                red+=(color&255)/255.0;green+=((color>>>8)&255)/255.0;blue+=((color>>>16)&255)/255.0;samples++;
            }
        }
        if(samples==0) return WATER;
        float r=(float)(red/samples),g=(float)(green/samples),b=(float)(blue/samples);
        float exR=.012f+.042f*(1-r),exG=.012f+.042f*(1-g),exB=.012f+.042f*(1-b);
        var medium=EnvironmentState.Medium.builder().absorption(exR,exG,exB)
                .scattering(exR*.2f,exG*.2f,exB*.2f).density(1).indexOfRefraction(1.333f).phaseAnisotropy(.2f).build();
        return new Definition(medium,.035f,.995f);
    }
    void reset() {retained.clear();shapes.clear();instanceShapes.clear();wanted.clear();waterDefinition=WATER;next=BASE;count=0;}
}

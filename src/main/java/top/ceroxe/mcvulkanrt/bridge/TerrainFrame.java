package top.ceroxe.mcvulkanrt.bridge;

import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

public record TerrainFrame(long sequence,boolean complete,List<Section> sections,SceneDelta sceneDelta,OpticalSections optics){
    public TerrainFrame(long sequence,boolean complete,List<Section> sections){this(sequence,complete,sections,null);}
    public TerrainFrame(long sequence,boolean complete,List<Section> sections,SceneDelta delta){this(sequence,complete,sections,delta,OpticalSections.EMPTY);}
    public TerrainFrame{if(!(sections instanceof ResidentSections.Snapshot))sections=List.copyOf(sections);}
    public record Section(TerrainMesh mesh,int x,int y,int z,float visibility){
        public Location location(){return new Location(x,y,z,mesh.layer);}
    }
    /** Native slot/layer owns identity across immutable mesh replacements. */
    public record Location(int x,int y,int z,ChunkSectionLayer layer){
        public long sectionKey(){return net.minecraft.core.SectionPos.asLong(x>>4,y>>4,z>>4);}
        @Override public int hashCode(){
            int h=x*73856093^y*19349663^z*83492791^layer.ordinal()*0x9e3779b9;
            return h^(h>>>16);
        }
    }
    /** A consumer missing a publication falls back to the complete immutable snapshot. */
    public record SceneDelta(Object owner,long revision,long previousRevision,List<Section> upserts,List<Location> removals,
            Map<Long,ViewAreaDepartures.Ticket> rotations){
        public SceneDelta(Object owner,long revision,long previousRevision,List<Section> upserts,List<Location> removals){
            this(owner,revision,previousRevision,upserts,removals,Map.of());
        }
        public SceneDelta{upserts=List.copyOf(upserts);removals=List.copyOf(removals);rotations=Map.copyOf(rotations);}
    }
    public record OpticalSection(int x,int y,int z,List<OpticalMediumMesh> media){
        public OpticalSection{media=List.copyOf(media);}
        public long key(){return net.minecraft.core.SectionPos.asLong(x>>4,y>>4,z>>4);}
    }
    /** Only sections containing optical geometry are copied on an optical publication. */
    public record OpticalSections(Object owner,long revision,long previousRevision,List<OpticalSection> resident,
            List<OpticalSection> upserts,List<Long> removals,Map<Long,ViewAreaDepartures.Ticket> rotations){
        public OpticalSections(Object owner,long revision,long previousRevision,List<OpticalSection> resident,
                List<OpticalSection> upserts,List<Long> removals){this(owner,revision,previousRevision,resident,upserts,removals,Map.of());}
        static final OpticalSections EMPTY=new OpticalSections(new Object(),0,0,List.of(),List.of(),List.of());
        public OpticalSections{resident=List.copyOf(resident);upserts=List.copyOf(upserts);removals=List.copyOf(removals);rotations=Map.copyOf(rotations);}
    }
}

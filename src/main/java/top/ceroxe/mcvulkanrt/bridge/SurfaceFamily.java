package top.ceroxe.mcvulkanrt.bridge;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.resources.Identifier;

/** Defaults for block textures without an authored surface map. Never infer a metal from its colour. */
enum SurfaceFamily {
    COMPOSITE(.72f), OVERLAY(.72f), FROZEN(.72f), CLEAR(.18f), FLUID(.72f),
    ROCK(.83f,.25f), DRESSED_STONE(.43f,.11f), CERAMIC(.72f,.16f), GLAZE(.29f),
    EARTH(.94f,.30f), DAMP(.57f,.15f), FIBRE(.96f,.13f), LIVING_GROUND(.9f,.22f),
    LEAF(.70f), PLANT(.79f), ORGANIC(.78f), WOOD(.68f,.26f), MINERAL_MATRIX(.78f,.30f),
    METAL(.29f,0,.94f), COPPER(.38f,0,.88f), TARNISHED(.50f,0,.58f), PATINA(.74f,.10f,.12f),
    CRYSTAL(.32f), LIGHT_FIXTURE(.72f), RESINOUS(.39f);

    final float roughness, relief, metal;
    SurfaceFamily(float r) {this(r,0,0);}
    SurfaceFamily(float r,float relief) {this(r,relief,0);}
    SurfaceFamily(float r,float relief,float m) {this.roughness=r;this.relief=relief;this.metal=m;}
    private static final Map<String,SurfaceFamily> BLOCKS=load();

    // Climate, visibility and light intensity belong to the receiver, not to a sprite.
    // Codes 230..254 distinguish material lobes from legacy displacement, foliage and emission.
    int rasterLayer(){return switch(this){
        case COMPOSITE -> 230; case ROCK, MINERAL_MATRIX -> 231; case DRESSED_STONE -> 232;
        case EARTH,LIVING_GROUND -> 233; case FIBRE -> 234; case WOOD -> 235; case CERAMIC -> 236;
        case GLAZE -> 237; case DAMP -> 238; case ORGANIC -> 239; case PLANT -> 240;
        case CRYSTAL -> 241; case RESINOUS -> 242;
        case METAL -> 247; case COPPER -> 248; case TARNISHED -> 249; case PATINA -> 250;
        // Foliage, frozen substrates, blended media and emitters have dedicated paths.
        default -> 0;
    };}

    private static Map<String,SurfaceFamily> load(){
        var map=new HashMap<String,SurfaceFamily>();
        try(var stream=SurfaceFamily.class.getResourceAsStream("/assets/mcvulkanrt/block-surfaces.txt")){
            if(stream==null)throw new IllegalStateException("Missing block surface definitions");
            var in=new BufferedReader(new InputStreamReader(stream,StandardCharsets.UTF_8));
            for(String line;(line=in.readLine())!=null;){
                if(line.isBlank() || line.startsWith("#"))continue;
                var fields=line.split("\\s+");var family=valueOf(fields[0]);
                for(int i=1;i<fields.length;i++)if(map.put(fields[i],family)!=null)
                    throw new IllegalStateException("Duplicate block surface: "+fields[i]);
            }
        }catch(IOException e){throw new UncheckedIOException(e);}
        return Map.copyOf(map);
    }
    static SurfaceFamily block(String name){return BLOCKS.getOrDefault(name,COMPOSITE);}
    static SurfaceFamily sprite(Identifier id){
        return id.getNamespace().equals("minecraft") && id.getPath().startsWith("block/")?block(id.getPath().substring(6)):COMPOSITE;
    }
    static SurfaceFamily texture(Identifier id){
        if(id==null || !id.getNamespace().equals("minecraft"))return COMPOSITE;
        String path=id.getPath();
        if(!path.startsWith("textures/") || !path.endsWith(".png"))return COMPOSITE;
        path=path.substring(9,path.length()-4);
        if(path.startsWith("block/"))return block(path.substring(6));
        if(path.startsWith("entity/equipment/")){
            String name=path.substring(path.lastIndexOf('/')+1);
            return switch(name){
                case "gold","iron","chainmail","netherite" -> METAL;
                case "copper" -> COPPER;
                case "diamond" -> CRYSTAL;
                case "leather","leather_overlay","saddle" -> ORGANIC;
                default -> path.startsWith("entity/equipment/llama_body/")?FIBRE:COMPOSITE;
            };
        }
        if(path.startsWith("entity/banner/") || path.startsWith("painting/"))return FIBRE;
        if(path.startsWith("entity/decorated_pot/"))return CERAMIC;
        if(path.startsWith("entity/boat/") || path.startsWith("entity/chest_boat/") || path.equals("entity/armorstand/armorstand"))return WOOD;
        if(path.startsWith("entity/copper_golem/") && !path.contains("_eyes")){
            if(path.endsWith("_oxidized") || path.endsWith("_weathered"))return PATINA;
            return path.endsWith("_exposed")?TARNISHED:COPPER;
        }
        // Mixed sprites (e.g. tools with a wooden handle, shields, mob eyes and trim overlays)
        // keep their colour/alpha instead of assigning one metallic return to every texel.
        return switch(path){
            case "entity/bell/bell_body","item/iron_ingot","item/gold_ingot","item/iron_nugget","item/gold_nugget","item/netherite_ingot","item/bucket" -> METAL;
            case "item/copper_ingot","item/copper_nugget" -> COPPER;
            case "item/amethyst_shard","item/diamond","item/emerald","item/quartz" -> CRYSTAL;
            default -> COMPOSITE;
        };
    }
    static boolean classified(String name){return BLOCKS.containsKey(name);}
}

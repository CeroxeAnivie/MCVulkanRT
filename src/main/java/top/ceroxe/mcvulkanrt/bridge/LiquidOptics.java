package top.ceroxe.mcvulkanrt.bridge;

import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import top.ceroxe.rt.renderer.api.Medium;
import top.ceroxe.rt.renderer.api.Rgb;

/** Optical profiles for lava and explicitly registered fluids. */
public final class LiquidOptics {
    public record Profile(Medium medium,boolean emissive,float roughness){
        public Profile(Medium medium,boolean emissive){this(medium,emissive,.09f);}
        public Profile{if(!(roughness>=0&&roughness<.5f))throw new IllegalArgumentException("Liquid roughness must be in [0, 0.5)");}
    }
    public static final Profile LAVA=new Profile(new Medium(new Rgb(5.5f,5.5f,5.5f),1.45f),true);
    private static final ConcurrentHashMap<Fluid,Profile> PROFILES=new ConcurrentHashMap<>();
    private LiquidOptics(){}
    /** Mods can supply actual optical coefficients for their own stationary/flowing fluid types. */
    public static void register(Fluid fluid,Medium medium,boolean emissive){
        register(fluid,medium,emissive,.09f);
    }
    public static void register(Fluid fluid,Medium medium,boolean emissive,float roughness){
        PROFILES.put(java.util.Objects.requireNonNull(fluid),new Profile(java.util.Objects.requireNonNull(medium),emissive,roughness));
    }
    public static Profile profile(FluidState state){
        if(state.isEmpty()||state.is(FluidTags.WATER))return null;
        var explicit=PROFILES.get(state.getType());if(explicit!=null)return explicit;
        if(state.is(FluidTags.LAVA))return LAVA;
        // An unregistered optical model must keep its native appearance.
        return null;
    }
}

package top.ceroxe.mcvulkanrt.bridge;

import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import top.ceroxe.rt.renderer.api.Medium;
import top.ceroxe.rt.renderer.api.Rgb;

/** Host profiles; biome tint stays native, while optical depth uses a consistent fluid interior. */
public final class LiquidOptics {
    public record Profile(Medium medium,boolean emissive,float roughness){
        public Profile(Medium medium,boolean emissive){this(medium,emissive,.09f);}
        public Profile{if(!(roughness>=0&&roughness<.5f))throw new IllegalArgumentException("Liquid roughness must be in [0, 0.5)");}
    }
    public static final Profile WATER=new Profile(new Medium(new Rgb(.065f,.022f,.012f),1.333f),false);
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
    // Cache only the last sample on each compilation/render thread; biome blending can produce many colors.
    private static final class Sample { int tint=-1; Profile water; }
    private static final ThreadLocal<Sample> LAST=ThreadLocal.withInitial(Sample::new);
    public static Profile at(FluidState state,net.minecraft.client.renderer.block.BlockAndTintGetter level,net.minecraft.core.BlockPos pos){
        Profile base=profile(state);
        if(base!=WATER)return base; // Registered media keep their authored coefficients.
        int tint=net.minecraft.client.renderer.BiomeColors.getAverageWaterColor(level,pos)&0xffffff;
        var sample=LAST.get();if(sample.tint==tint)return sample.water;
        float r=((tint>>>16)&255)/255f,g=((tint>>>8)&255)/255f,b=(tint&255)/255f;
        // Estimate suspended matter from the blended water tint. Warm cyan stays clear,
        // inland blue has intermediate visibility, and muted swamp water loses contrast fastest.
        float turbidity=Math.clamp((1f-b)+.65f*Math.max(0f,b-g),0f,1f);
        float sediment=.021f+.15f*turbidity;
        Rgb extinction=new Rgb(sediment+.13f*(1f-r)*(1f-r),
                sediment+.055f*(1f-g)*(1f-g),sediment+.09f*(1f-b)*(1f-b));
        // Biome appearance presets; surface roughness is independent of absorption at render time.
        float roughness=.055f+.20f*(1-b);
        sample.water=new Profile(new Medium(extinction,base.medium().indexOfRefraction()),false,roughness);
        sample.tint=tint;return sample.water;
    }
    public static Profile profile(FluidState state){
        if(state.isEmpty())return null;
        var explicit=PROFILES.get(state.getType());if(explicit!=null)return explicit;
        if(state.is(FluidTags.WATER))return WATER;
        if(state.is(FluidTags.LAVA))return LAVA;
        // An unregistered optical model must keep its native appearance.
        return null;
    }
}

package top.ceroxe.mcvulkanrt.benchmark;

import java.util.Optional;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.*;
import net.minecraft.resources.Identifier;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;

/** Test-only ABBA blocks: same world, camera, RT dispatch and presentation path. */
public final class ShadowPathComparison {
    public static final boolean ENABLED=ComponentTiming.ENABLED&&Boolean.getBoolean("mcvulkanrt.shadowPathAB");
    private static final int BLOCK=Math.max(4,Integer.getInteger("mcvulkanrt.shadowPathABBlockFrames",32));
    private static final RenderPipeline BEFORE=RenderPipeline.builder()
        .withLocation(Identifier.fromNamespaceAndPath("mcvulkanrt","benchmark/shadow_before"))
        .withVertexShader(Identifier.fromNamespaceAndPath("mcvulkanrt", "core/screenquad"))
        .withFragmentShader(Identifier.fromNamespaceAndPath("mcvulkanrt","core/shadow_reconstruct_before"))
        .withBindGroupLayout(BindGroupLayout.builder().withSampler("InSampler").withSampler("DepthSampler").build())
        .withColorTargetState(new ColorTargetState(Optional.empty(),GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL))
        .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false).build();
    private static int draw,current,phase;
    private static boolean rendered;
    private ShadowPathComparison(){}
    public static void startFrame(){if(ENABLED)rendered=false;}
    public static int variant(){return ENABLED?current:0;}
    public static String suffix(){return ENABLED?(current==0?".before":".after"):"";}
    public static RenderPipeline pipeline(RenderPipeline after){
        if(!ENABLED)return after;
        int block=(draw/BLOCK)&3;phase=draw%BLOCK;draw++;
        current=block==1||block==2?1:0;rendered=true;
        return current==0?BEFORE:after;
    }
    public static void recordFrame(long nanos){
        if(ENABLED&&rendered)ComponentTiming.addNanos("ab.frameIntervalAll"+suffix(),nanos);
        // Exclude two transition frames from wall-time attribution, never from the suite's raw CSV.
        if(ENABLED&&rendered&&phase>=2)ComponentTiming.addNanos("ab.frameInterval"+suffix(),nanos);
    }
}

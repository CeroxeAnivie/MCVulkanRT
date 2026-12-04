package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.ShaderType;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import top.ceroxe.rt.renderer.api.MaterialAsset;

/** Surface coverage of a world draw. Screen composition effects stay in their original pass. */
public record PipelineSurface(MaterialAsset.BlendMode mode, float cutoff, MaterialAsset.AlphaTestSource testSource) {
    private static final WeakHashMap<RenderPipeline, PipelineSurface> CACHE = new WeakHashMap<>();
    private static final List<String> STANDARD=List.of("core/terrain","core/block","core/entity","core/item","core/particle");
    private static final Map<String,String> PROGRAMS=new HashMap<>();

    public PipelineSurface(MaterialAsset.BlendMode mode,float cutoff){
        this(mode,cutoff,cutoff>0?MaterialAsset.AlphaTestSource.FRAGMENT:MaterialAsset.AlphaTestSource.BLEND_MODE);
    }

    public static synchronized void reload() {
        CACHE.clear();
        PROGRAMS.clear();
        var client=Minecraft.getInstance();
        if(client!=null)for(var name:STANDARD){
            var program=client.getShaderManager().getShader(Identifier.withDefaultNamespace(name),ShaderType.FRAGMENT);
            if(program!=null)PROGRAMS.put(program,name);
        }
        for (var pipeline : RenderPipelines.getStaticPipelines()) CACHE.put(pipeline, describe(pipeline));
    }

    public static synchronized PipelineSurface of(RenderPipeline pipeline) {
        if (!CACHE.containsKey(pipeline)) CACHE.put(pipeline, describe(pipeline));
        return CACHE.get(pipeline);
    }

    private static PipelineSurface describe(RenderPipeline pipeline) {
        var targets = pipeline.getColorTargetStates();
        if (targets == null || targets.length != 1 || targets[0] == null) return null;
        var blend = targets[0].blendFunction().orElse(null);
        if (blend != null && !blend.color().equals(BlendFunction.TRANSLUCENT.color())) return null;
        var shader = pipeline.getFragmentShader();
        var defines = pipeline.getShaderDefines();
        if (defines.flags().contains("DISSOLVE") || defines.values().containsKey("DISSOLVE")) return null;
        String shaderPath = shader.getPath();
        if(!shader.getNamespace().equals("minecraft") || !STANDARD.contains(shaderPath)){
            if(PROGRAMS.isEmpty())return null;
            shaderPath=PROGRAMS.get(Minecraft.getInstance().getShaderManager().getShader(shader,ShaderType.FRAGMENT));
            if(shaderPath==null)return null;
        }
        float cutoff = switch (shaderPath) {
            case "core/terrain", "core/block", "core/entity", "core/item" -> 0;
            case "core/particle" -> .1f;
            default -> -1;
        };
        if (cutoff < 0) return null;
        String define = defines.values().get("ALPHA_CUTOUT");
        if (define != null) {
            try { cutoff = Float.parseFloat(define); }
            catch (NumberFormatException expression) { return null; }
            if (!Float.isFinite(cutoff) || cutoff < 0 || cutoff > 1) return null;
        }
        var mode = blend != null ? MaterialAsset.BlendMode.TRANSLUCENT : cutoff > 0
                ? MaterialAsset.BlendMode.MASKED : MaterialAsset.BlendMode.OPAQUE;
        if(cutoff>0 && (shaderPath.equals("core/entity") || shaderPath.equals("core/item")))
            return new PipelineSurface(mode,cutoff,MaterialAsset.AlphaTestSource.COLOR_TEXTURE);
        return new PipelineSurface(mode, cutoff);
    }

    public MaterialAsset.Builder apply(MaterialAsset.Builder builder) {
        return builder.blendMode(mode).alphaCutoff(cutoff).alphaTestSource(testSource);
    }

    public static byte[] opaquePixels(byte[] source) {
        byte[] result=source;
        for(int i=3;i<source.length;i+=4)if(source[i]!=(byte)255){
            if(result==source)result=source.clone();
            result[i]=(byte)255;
        }
        return result;
    }
}

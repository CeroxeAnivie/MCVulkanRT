package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.OutputTarget;
import net.minecraft.resources.Identifier;

/** Add incident light in the native material draw, including non-depth-writing pattern layers. */
public final class ModelDiffuseReceiver {
    private static final Identifier SHADER=Identifier.fromNamespaceAndPath("mcvulkanrt","core/model_receiver");
    private static final BindGroupLayout FIELD=BindGroupLayout.builder().withSampler("HistorySampler").withSampler("SceneSampler")
            .withUniform("BounceFrame", UniformType.UNIFORM_BUFFER).withUniform("AtmosphereFrame",UniformType.UNIFORM_BUFFER).build();
    private static final Map<RenderPipeline,RenderPipeline> variants=new IdentityHashMap<>();
    static {
        // Only the installed vanilla entity pipelines with a packaged shader variant. Leave
        // custom shaders, outlines, emissive eyes, glint and dissolve passes alone.
        for(var source:new RenderPipeline[]{RenderPipelines.ENTITY_SOLID,RenderPipelines.ENTITY_SOLID_Z_OFFSET_FORWARD,
                RenderPipelines.ENTITY_CUTOUT_CULL,RenderPipelines.ENTITY_CUTOUT,RenderPipelines.ENTITY_CUTOUT_Z_OFFSET,
                RenderPipelines.ENTITY_TRANSLUCENT,RenderPipelines.ENTITY_TRANSLUCENT_CULL,RenderPipelines.BANNER_PATTERN,
                RenderPipelines.ARMOR_CUTOUT_NO_CULL,RenderPipelines.ARMOR_DECAL_CUTOUT_NO_CULL,RenderPipelines.ARMOR_TRANSLUCENT}){
            var builder=RenderPipeline.builder().withLocation(Identifier.fromNamespaceAndPath("mcvulkanrt",source.getLocation().getPath()+"_receiver"))
                    .withVertexShader(SHADER).withFragmentShader(SHADER).withPrimitiveTopology(source.getPrimitiveTopology())
                    .withVertexBinding(0,source.getVertexFormatBinding(0)).withCull(source.isCull()).withPolygonMode(source.getPolygonMode())
                    .withDepthStencilState(source.getDepthStencilState()).withColorTargetState(source.getColorTargetState());
            source.getBindGroupLayouts().forEach(builder::withBindGroupLayout);
            source.getShaderDefines().flags().forEach(builder::withShaderDefine);
            source.getShaderDefines().values().forEach((name,value)->builder.withShaderDefine(name,Float.parseFloat(value)));
            variants.put(source,builder.withBindGroupLayout(FIELD).build());
        }
    }

    static RenderPipeline variant(RenderPipeline source){return variants.get(source);}

    public static void bind(RenderPass pass,RenderPipeline source,OutputTarget target){
        var selected=FeatureGeometry.worldFrame() && WorldAtmosphere.localLightFrame()!=null
                && (target==OutputTarget.MAIN_TARGET || target==OutputTarget.ITEM_ENTITY_TARGET) ? variant(source):null;
        if(selected==null){pass.setPipeline(source);return;}
        pass.setPipeline(selected);
        pass.setUniform("AtmosphereFrame",WorldAtmosphere.atmosphereFrame());
        pass.setUniform("BounceFrame",WorldAtmosphere.localLightFrame());
        var cache=RenderSystem.getSamplerCache();
        pass.bindTexture("HistorySampler",WorldBounceField.view(),cache.getClampToEdge(FilterMode.NEAREST));
        pass.bindTexture("SceneSampler",SectionIrradiance.view(),cache.getClampToEdge(FilterMode.LINEAR));
    }
    private ModelDiffuseReceiver(){}
}

package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderPassDescriptor;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.joml.Vector4f;
import org.joml.Vector4fc;

/** Captures the appearance of the exact raster receiver during the existing opaque draw. */
public final class TerrainDiffuseReceiver {
    private static final Identifier SHADER = id("core/terrain_diffuse_receiver");
    private static final RenderPipeline SOLID = variant(RenderPipelines.SOLID_TERRAIN, false);
    private static final RenderPipeline CUTOUT = variant(RenderPipelines.CUTOUT_TERRAIN, true);
    private static final Vector4fc CLEAR = new Vector4f();
    private static GpuTexture texture;
    private static GpuTextureView view;
    private static boolean active;

    private TerrainDiffuseReceiver() {}

    public static void beginFrame() { active = false; }

    public static RenderPass beginOpaque(CommandEncoder encoder, Supplier<String> label, GpuTextureView color,
            Optional<Vector4fc> clear, GpuTextureView depth, OptionalDouble clearDepth) {
        int width = color.getWidth(0), height = color.getHeight(0);
        if (view == null || view.getWidth(0) != width || view.getHeight(0) != height) {
            close();
            var device = RenderSystem.getDevice();
            texture = device.createTexture(() -> "MCVulkanRT raster diffuse receiver", GpuTexture.USAGE_RENDER_ATTACHMENT
                    | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA8_UNORM, width, height, 1, 1);
            view = device.createTextureView(texture);
        }
        active = true;
        return encoder.createRenderPass(RenderPassDescriptor.create(label).withColorAttachment(color, clear)
                .withColorAttachment(view, Optional.of(CLEAR)).withDepthAttachment(depth, clearDepth)
                .withRenderArea(new RenderPass.RenderArea(0, 0, width, height)));
    }

    public static RenderPipeline pipeline(RenderPipeline original) {
        if (!active) return original;
        if (original == RenderPipelines.SOLID_TERRAIN) return SOLID;
        if (original == RenderPipelines.CUTOUT_TERRAIN) return CUTOUT;
        return original;
    }

    private static RenderPipeline variant(RenderPipeline original, boolean cutout) {
        var builder = RenderPipeline.builder().withLocation(id("pipeline/terrain_diffuse_receiver_" + (cutout ? "cutout" : "solid")))
                .withVertexShader(SHADER).withFragmentShader(SHADER)
                .withPrimitiveTopology(original.getPrimitiveTopology()).withCull(original.isCull())
                .withDepthStencilState(original.getDepthStencilState())
                .withColorTargetState(original.getColorTargetState())
                .withColorTargetState(1, new ColorTargetState(Optional.empty(), GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_ALL))
                .withVertexBinding(0, original.getVertexFormatBinding(0));
        original.getBindGroupLayouts().forEach(builder::withBindGroupLayout);
        if (cutout) builder.withShaderDefine("ALPHA_CUTOUT", .5f);
        return builder.build();
    }

    private static Identifier id(String path) { return Identifier.fromNamespaceAndPath("mcvulkanrt", path); }
    static GpuTextureView current() { return active ? view : null; }

    public static void close() {
        active = false;
        if (view != null) { view.close(); view = null; }
        if (texture != null) { texture.close(); texture = null; }
    }
}

package top.ceroxe.mcvulkanrt.renderer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import top.ceroxe.rt.renderer.api.BindingKey;
import top.ceroxe.rt.renderer.api.BindingLayout;
import top.ceroxe.rt.renderer.api.BindingLayoutEntry;
import top.ceroxe.rt.renderer.api.BindingType;
import top.ceroxe.rt.renderer.api.FrameOutputFormat;
import top.ceroxe.rt.renderer.api.RayTracingPipelineState;
import top.ceroxe.rt.renderer.api.RayTracingShaderGroup;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.RendererPreset;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.ShaderModule;
import top.ceroxe.rt.renderer.api.ShaderProgram;
import top.ceroxe.rt.renderer.api.ShaderReflection;
import top.ceroxe.rt.renderer.api.ShaderStage;

/**
 * Built-in executable RT provider used by the isolated client smoke path.
 *
 * <p>The modules are precompiled from the generic captured-buffer ABI and consume the actual
 * captured vertex/index ranges and TLAS instances. This is deliberately a provider, not a
 * fallback image: if a module, descriptor contract, or captured resource is missing, the normal
 * fail-closed assembler rejects the frame.</p>
 */
public final class RendererApiBuiltinRuntimeProvider implements RendererApiRuntimeProvider {
    /** Upper bound for one frame's compact metadata table; descriptors remain scalar. */
    private static final int MAX_DRAW_RECORDS = 1 << 18;
    private final RendererApiRtRuntimeProvider delegate;

    public RendererApiBuiltinRuntimeProvider() {
        BindingLayout layout = layout();
        ShaderModule raygen = module("raygen", ShaderStage.RAY_GENERATION,
                "mcvulkanrt/rtpack/captured.rgen.spv", visible(layout, ShaderStage.RAY_GENERATION));
        ShaderModule miss = module("miss", ShaderStage.RAY_MISS,
                "mcvulkanrt/rtpack/captured.rmiss.spv", List.of());
        ShaderModule hit = module("closest-hit", ShaderStage.RAY_CLOSEST_HIT,
                "mcvulkanrt/rtpack/captured.rchit.spv", visible(layout, ShaderStage.RAY_CLOSEST_HIT));
        ShaderProgram program = new ShaderProgram(new RenderResourceId(0x4d43525401L), ResourceVersion.initial(),
                ShaderProgram.Kind.RAY_TRACING, List.of(raygen, miss, hit), layout, 0);
        RayTracingPipelineState pipeline = new RayTracingPipelineState(program, List.of(
                RayTracingShaderGroup.general(raygen), RayTracingShaderGroup.general(miss),
                RayTracingShaderGroup.triangles(hit, null)), 1);
        RendererApiRtShaderProvider.ResolvedPipeline resolved = new RendererApiRtShaderProvider.ResolvedPipeline(
                pipeline, layout, key(0), key(1),
                new RayTracingGeometryMapper.PositionBinding(0, "Position", 0),
                Map.of(), Map.of(), Set.of(),
                Optional.of(new RendererApiRtShaderProvider.ResolvedPipeline.GeometryBinding(
                        key(3), key(4), key(5))), 0);
        RendererApiRtShaderProvider shaders = captured -> captured.shaders().executable()
                ? Optional.of(resolved) : Optional.empty();
        RendererApiRtCapturedResolvers.FrameDataSpec frameData =
                new RendererApiRtCapturedResolvers.FrameDataSpec(key(2), 0x7fff_0000L,
                        RendererApiRtFramePayloads.CAMERA_STATE_V1_BYTES, RendererApiRtFramePayloads::cameraStateV1);
        RendererApiRtCapturedResolvers.GeometryDataSpec geometryData =
                new RendererApiRtCapturedResolvers.GeometryDataSpec(key(5), 0x7ffe_0000L, MAX_DRAW_RECORDS,
                        0x7ffa_0000L, 0x7ffb_0000L);
        RendererApiRtCapturedResolvers.FrameSpec frame = new RendererApiRtCapturedResolvers.FrameSpec(
                0x7ffd_0000L, 3, FrameOutputFormat.SDR_RGBA8, Map.of(), () -> true,
                Optional.of(frameData), Optional.of(geometryData));
        RendererApiRtCompletionTracker completionTracker = new RendererApiRtCompletionTracker();
        frame = frame.withPreviousTraceComplete(completionTracker);
        delegate = new RendererApiRtRuntimeProvider(RendererPreset.MANAGED_GPU_PRESENTATION, shaders,
                RendererApiRtCapturedResolvers.drawInputs(new RendererApiRtCapturedResolvers.TransformSpec(
                        "*", 0L, RendererApiRtCapturedResolvers.MatrixEncoding.COLUMN_MAJOR_4X4,
                        RendererApiRtCapturedResolvers.ByteOrderMode.LITTLE_ENDIAN, 0xff, 0, false, false),
                        List.of(
                                new RendererApiRtCapturedResolvers.TranslationSpec("DynamicTransforms", 80L,
                                        RendererApiRtCapturedResolvers.TranslationEncoding.FLOAT3,
                                        RendererApiRtCapturedResolvers.ByteOrderMode.LITTLE_ENDIAN),
                                new RendererApiRtCapturedResolvers.TranslationSpec("ChunkSection", 80L,
                                        RendererApiRtCapturedResolvers.TranslationEncoding.INT3,
                                        RendererApiRtCapturedResolvers.ByteOrderMode.LITTLE_ENDIAN))),
                RendererApiRtCapturedResolvers.frameInputs(frame), new RendererApiBuiltinGeneratedGeometry(completionTracker),
                new RendererApiOpenGlFrameConsumer(),
                262_144, 131_072, 0x7ffc_0000L, completionTracker);
    }

    @Override
    public RuntimePlan create() {
        return delegate.create();
    }

    private static BindingLayout layout() {
        ArrayList<BindingLayoutEntry> entries = new ArrayList<>();
        entries.add(entry(0, BindingType.READ_WRITE_STORAGE_TEXTURE, 1, ShaderStage.RAY_GENERATION));
        entries.add(entry(1, BindingType.ACCELERATION_STRUCTURE, 1, ShaderStage.RAY_GENERATION));
        entries.add(entry(2, BindingType.READ_ONLY_STORAGE_BUFFER, 1, ShaderStage.RAY_GENERATION));
        entries.add(entry(3, BindingType.READ_ONLY_STORAGE_BUFFER, 1, ShaderStage.RAY_CLOSEST_HIT));
        entries.add(entry(4, BindingType.READ_ONLY_STORAGE_BUFFER, 1, ShaderStage.RAY_CLOSEST_HIT));
        entries.add(entry(5, BindingType.READ_ONLY_STORAGE_BUFFER, 1, ShaderStage.RAY_CLOSEST_HIT));
        return new BindingLayout(entries);
    }

    private static BindingLayoutEntry entry(int binding, BindingType type, int count, ShaderStage stage) {
        return new BindingLayoutEntry(key(binding), type, count, Set.of(stage), false);
    }

    private static BindingKey key(int binding) {
        return new BindingKey(0, binding);
    }

    private static List<BindingLayoutEntry> visible(BindingLayout layout, ShaderStage stage) {
        return layout.entries().stream().filter(value -> value.visibleStages().contains(stage)).toList();
    }

    private static ShaderModule module(String name, ShaderStage stage, String resource,
            List<BindingLayoutEntry> reflection) {
        byte[] bytes;
        try (InputStream stream = RendererApiBuiltinRuntimeProvider.class.getClassLoader()
                .getResourceAsStream(resource)) {
            if (stream == null) throw new IllegalStateException("missing built-in RT module: " + resource);
            bytes = stream.readAllBytes();
        } catch (IOException failure) {
            throw new IllegalStateException("failed to read built-in RT module: " + resource, failure);
        }
        if (bytes.length < 20 || (bytes.length & 3) != 0
                || ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt() != 0x07230203) {
            throw new IllegalStateException("invalid built-in RT SPIR-V module: " + resource);
        }
        return new ShaderModule(new RenderResourceId(0x4d43525410L + name.hashCode()), ResourceVersion.initial(),
                stage, "main", ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder()),
                new ShaderReflection(reflection, 0));
    }
}

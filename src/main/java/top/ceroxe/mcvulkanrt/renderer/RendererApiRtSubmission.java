package top.ceroxe.mcvulkanrt.renderer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import top.ceroxe.rt.renderer.api.AccelerationStructureInstance;
import top.ceroxe.rt.renderer.api.AccelerationStructureResource;
import top.ceroxe.rt.renderer.api.BindBindingSetCommand;
import top.ceroxe.rt.renderer.api.BindRayTracingPipelineCommand;
import top.ceroxe.rt.renderer.api.BindingKey;
import top.ceroxe.rt.renderer.api.BindingLayout;
import top.ceroxe.rt.renderer.api.BindingLayoutEntry;
import top.ceroxe.rt.renderer.api.BindingSet;
import top.ceroxe.rt.renderer.api.BindingType;
import top.ceroxe.rt.renderer.api.BuildBottomLevelAccelerationStructureCommand;
import top.ceroxe.rt.renderer.api.BuildTopLevelAccelerationStructureCommand;
import top.ceroxe.rt.renderer.api.CopyBufferCommand;
import top.ceroxe.rt.renderer.api.CopyBufferToTextureCommand;
import top.ceroxe.rt.renderer.api.CopyTextureRegionCommand;
import top.ceroxe.rt.renderer.api.CopyTextureToBufferCommand;
import top.ceroxe.rt.renderer.api.DestroyAccelerationStructureCommand;
import top.ceroxe.rt.renderer.api.ResourceGenerationKey;
import top.ceroxe.rt.renderer.api.RayTracingPipelineState;
import top.ceroxe.rt.renderer.api.RenderCommandTransaction;
import top.ceroxe.rt.renderer.api.RenderCommand;
import top.ceroxe.rt.renderer.api.WriteBufferCommand;
import top.ceroxe.rt.renderer.api.WriteTextureCommand;
import top.ceroxe.rt.renderer.api.TextureView;
import top.ceroxe.rt.renderer.api.TextureUsage;
import top.ceroxe.rt.renderer.api.TraceRaysCommand;

/**
 * Immutable, explicit RT command bundle. It owns no Minecraft data and never manufactures shader
 * modules. The caller supplies validated SPIR-V pipeline state, exact SBT groups, geometry builds,
 * TLAS instances, and all non-reserved bindings.
 */
public final class RendererApiRtSubmission {
    private final long sequence;
    private final RayTracingPipelineState pipeline;
    private final BindingLayout layout;
    private final BindingKey outputBinding;
    private final BindingKey accelerationStructureBinding;
    private final TextureView output;
    private final AccelerationStructureResource tlas;
    private final Optional<BuildTopLevelAccelerationStructureCommand> tlasBuild;
    private final List<BuildBottomLevelAccelerationStructureCommand> blasBuilds;
    private final List<AccelerationStructureResource> retirements;
    private final List<RenderCommand> preTraceCommands;
    private final List<AccelerationStructureInstance> instances;
    private final Map<BindingKey, List<BindingSet.Value>> staticBindings;
    private final int width;
    private final int height;
    private final int depth;

    public RendererApiRtSubmission(long sequence, RayTracingPipelineState pipeline, BindingLayout layout,
            BindingKey outputBinding, BindingKey accelerationStructureBinding, TextureView output,
            AccelerationStructureResource tlas,
            List<? extends BuildBottomLevelAccelerationStructureCommand> blasBuilds,
            List<? extends AccelerationStructureInstance> instances,
            Map<BindingKey, ? extends List<? extends BindingSet.Value>> staticBindings,
            int width, int height, int depth) {
        this(sequence, pipeline, layout, outputBinding, accelerationStructureBinding, output, tlas,
                Optional.of(new BuildTopLevelAccelerationStructureCommand(tlas,
                        top.ceroxe.rt.renderer.api.AccelerationStructureBuildMode.BUILD,
                        copyInstances(instances))),
                blasBuilds, instances, staticBindings, width, height, depth, List.of(), List.of());
    }

    /**
     * Creates a submission with an already validated TLAS build plan. Keeping the build command
     * here preserves UPDATE versus BUILD and prevents a later assembly helper from silently
     * rebuilding an in-flight acceleration structure.
     */
    public RendererApiRtSubmission(long sequence, RayTracingPipelineState pipeline, BindingLayout layout,
            BindingKey outputBinding, BindingKey accelerationStructureBinding, TextureView output,
            AccelerationStructureResource tlas, BuildTopLevelAccelerationStructureCommand tlasBuild,
            List<? extends BuildBottomLevelAccelerationStructureCommand> blasBuilds,
            List<? extends AccelerationStructureInstance> instances,
            Map<BindingKey, ? extends List<? extends BindingSet.Value>> staticBindings,
            int width, int height, int depth) {
        this(sequence, pipeline, layout, outputBinding, accelerationStructureBinding, output, tlas,
                Optional.of(Objects.requireNonNull(tlasBuild, "tlasBuild")), blasBuilds, instances,
                staticBindings, width, height, depth, List.of(), List.of());
    }

    /**
     * Creates a submission with an optional TLAS build. A missing build is meaningful: the
     * provider's bounded TLAS planner proved that the instance list is unchanged.
     */
    public RendererApiRtSubmission(long sequence, RayTracingPipelineState pipeline, BindingLayout layout,
            BindingKey outputBinding, BindingKey accelerationStructureBinding, TextureView output,
            AccelerationStructureResource tlas,
            Optional<? extends BuildTopLevelAccelerationStructureCommand> tlasBuild,
            List<? extends BuildBottomLevelAccelerationStructureCommand> blasBuilds,
            List<? extends AccelerationStructureInstance> instances,
            Map<BindingKey, ? extends List<? extends BindingSet.Value>> staticBindings,
            int width, int height, int depth) {
        this(sequence, pipeline, layout, outputBinding, accelerationStructureBinding, output, tlas,
                tlasBuild, blasBuilds, instances, staticBindings, width, height, depth, List.of(), List.of());
    }

    /**
     * Creates a submission with predecessor AS resources that are known to be idle.  Retirement
     * is encoded after the trace commands so a replacement never destroys a resource still used
     * by the current dispatch.  The assembler must only pass predecessors after completion
     * evidence for the prior trace has been received.
     */
    public RendererApiRtSubmission(long sequence, RayTracingPipelineState pipeline, BindingLayout layout,
            BindingKey outputBinding, BindingKey accelerationStructureBinding, TextureView output,
            AccelerationStructureResource tlas,
            Optional<? extends BuildTopLevelAccelerationStructureCommand> tlasBuild,
            List<? extends BuildBottomLevelAccelerationStructureCommand> blasBuilds,
            List<? extends AccelerationStructureInstance> instances,
            Map<BindingKey, ? extends List<? extends BindingSet.Value>> staticBindings,
            int width, int height, int depth,
            List<? extends AccelerationStructureResource> retirements) {
        this(sequence, pipeline, layout, outputBinding, accelerationStructureBinding, output, tlas, tlasBuild,
                blasBuilds, instances, staticBindings, width, height, depth, retirements, List.of());
    }

    /**
     * Creates a submission with provider-owned writes and copies required before the trace reads
     * them. The commands are deliberately constrained to setup work: pipeline, binding, tracing,
     * AS construction, and retirement remain owned by this class so their ordering cannot drift.
     */
    public RendererApiRtSubmission(long sequence, RayTracingPipelineState pipeline, BindingLayout layout,
            BindingKey outputBinding, BindingKey accelerationStructureBinding, TextureView output,
            AccelerationStructureResource tlas,
            Optional<? extends BuildTopLevelAccelerationStructureCommand> tlasBuild,
            List<? extends BuildBottomLevelAccelerationStructureCommand> blasBuilds,
            List<? extends AccelerationStructureInstance> instances,
            Map<BindingKey, ? extends List<? extends BindingSet.Value>> staticBindings,
            int width, int height, int depth,
            List<? extends AccelerationStructureResource> retirements,
            List<? extends RenderCommand> preTraceCommands) {
        if (sequence < 0L) throw new IllegalArgumentException("RT sequence must not be negative");
        this.sequence = sequence;
        this.pipeline = Objects.requireNonNull(pipeline, "pipeline");
        this.layout = Objects.requireNonNull(layout, "layout");
        if (!pipeline.program().bindingLayout().entries().equals(layout.entries())) {
            throw new IllegalArgumentException("RT pipeline and binding layout differ");
        }
        this.outputBinding = Objects.requireNonNull(outputBinding, "outputBinding");
        this.accelerationStructureBinding = Objects.requireNonNull(accelerationStructureBinding,
                "accelerationStructureBinding");
        if (outputBinding.equals(accelerationStructureBinding)) {
            throw new IllegalArgumentException("RT output and TLAS bindings must differ");
        }
        requireBinding(layout, outputBinding, BindingType.READ_WRITE_STORAGE_TEXTURE);
        requireBinding(layout, accelerationStructureBinding, BindingType.ACCELERATION_STRUCTURE);
        this.output = Objects.requireNonNull(output, "output");
        if (!output.texture().usage().contains(TextureUsage.STORAGE_READ_WRITE)) {
            throw new IllegalArgumentException("RT output does not declare STORAGE_READ_WRITE usage");
        }
        this.tlas = Objects.requireNonNull(tlas, "tlas");
        if (tlas.kind() != top.ceroxe.rt.renderer.api.AccelerationStructureKind.TOP_LEVEL) {
            throw new IllegalArgumentException("trace binding must reference a top-level AS");
        }
        if (width <= 0 || height <= 0 || depth <= 0) throw new IllegalArgumentException("invalid trace extent");
        if (width > output.texture().width() || height > output.texture().height()
                || depth > output.texture().depth()) {
            throw new IllegalArgumentException("trace extent exceeds RT output texture");
        }
        this.width = width;
        this.height = height;
        this.depth = depth;
        this.tlasBuild = Optional.ofNullable(tlasBuild).orElseThrow(() ->
                new NullPointerException("tlasBuild")).map(value -> {
                    if (!value.destination().equals(tlas) || !value.instances().equals(instances)) {
                        throw new IllegalArgumentException("TLAS build plan does not match the submission");
                    }
                    if (value.mode() == top.ceroxe.rt.renderer.api.AccelerationStructureBuildMode.UPDATE
                            && !tlas.allowUpdate()) {
                        throw new IllegalArgumentException("TLAS UPDATE requires an update-capable resource");
                    }
                    return value;
                });
        this.blasBuilds = List.copyOf(Objects.requireNonNull(blasBuilds, "blasBuilds"));
        HashSet<top.ceroxe.rt.renderer.api.RenderResourceId> buildIds = new HashSet<>();
        for (BuildBottomLevelAccelerationStructureCommand build : this.blasBuilds) {
            Objects.requireNonNull(build, "blas build");
            if (!buildIds.add(build.destination().id())) {
                throw new IllegalArgumentException("duplicate BLAS destination in RT submission");
            }
            if (build.destination().kind() != top.ceroxe.rt.renderer.api.AccelerationStructureKind.BOTTOM_LEVEL) {
                throw new IllegalArgumentException("BLAS command destination is not bottom-level");
            }
            if (build.mode() == top.ceroxe.rt.renderer.api.AccelerationStructureBuildMode.UPDATE
                    && !build.destination().allowUpdate()) {
                throw new IllegalArgumentException("BLAS UPDATE requires an update-capable resource");
            }
        }
        this.instances = List.copyOf(Objects.requireNonNull(instances, "instances"));
        if (instances.isEmpty()) throw new IllegalArgumentException("RT submission requires at least one TLAS instance");
        HashSet<top.ceroxe.rt.renderer.api.RenderResourceId> retirementIds = new HashSet<>();
        ArrayList<AccelerationStructureResource> retired = new ArrayList<>();
        for (AccelerationStructureResource retirement : Objects.requireNonNull(retirements, "retirements")) {
            Objects.requireNonNull(retirement, "retirement");
            if (!retirementIds.add(retirement.id())) {
                throw new IllegalArgumentException("duplicate AS retirement: " + retirement.id());
            }
            if (retirement.equals(tlas)) {
                throw new IllegalArgumentException("submission cannot retire its active TLAS");
            }
            for (AccelerationStructureInstance instance : instances) {
                if (instance.bottomLevel().equals(retirement)) {
                    throw new IllegalArgumentException("submission cannot retire an active BLAS");
                }
            }
            retired.add(retirement);
        }
        this.retirements = List.copyOf(retired);
        this.preTraceCommands = copySetupCommands(preTraceCommands);
        this.staticBindings = copyBindings(staticBindings, outputBinding, accelerationStructureBinding, layout);
    }

    /**
     * Builds the exact command order required by the generic API.
     *
     * <p>The transaction's provisional sequence is the captured frame identity. A
     * {@link RendererApiSession} replaces it with its session-owned command sequence immediately
     * before submission; {@link #sequence()} remains the Minecraft frame identity used by frame
     * assembly and composition.</p>
     */
    public RenderCommandTransaction commands() {
        ArrayList<top.ceroxe.rt.renderer.api.RenderCommand> commands = new ArrayList<>(blasBuilds.size() + 4);
        // Provider-owned vertex/index bytes must be resident before an AS build reads them.
        commands.addAll(preTraceCommands);
        commands.addAll(blasBuilds);
        tlasBuild.ifPresent(commands::add);
        commands.add(new BindRayTracingPipelineCommand(pipeline));
        Map<BindingKey, List<BindingSet.Value>> values = new HashMap<>(staticBindings);
        values.put(outputBinding, List.of(new BindingSet.TextureValue(output,
                BindingType.READ_WRITE_STORAGE_TEXTURE)));
        values.put(accelerationStructureBinding, List.of(new BindingSet.AccelerationStructureValue(tlas)));
        commands.add(BindBindingSetCommand.fixed(new BindingSet(layout, values)));
        commands.add(new TraceRaysCommand(output, width, height, depth));
        retirements.forEach(value -> commands.add(new DestroyAccelerationStructureCommand(value)));
        return new RenderCommandTransaction(sequence, commands);
    }

    /**
     * Returns storage generations that must already be GPU-ready before this trace can be
     * admitted. Writes in {@link #preTraceCommands()} are intentionally removed: the generic API
     * orders those writes before the trace inside one command transaction and makes them locally
     * readable without a cross-submission fence.
     */
    public Set<ResourceGenerationKey> requiredReadableGenerations() {
        HashSet<ResourceGenerationKey> required = new HashSet<>();
        HashSet<ResourceGenerationKey> locallyWritten = new HashSet<>();
        for (List<BindingSet.Value> values : staticBindings.values()) {
            for (BindingSet.Value value : values) {
                switch (value) {
                    case BindingSet.BufferValue buffer -> required.add(ResourceGenerationKey.of(buffer.buffer()));
                    case BindingSet.TextureValue texture -> required.add(
                            ResourceGenerationKey.of(texture.view().texture()));
                    case BindingSet.CombinedImageSamplerValue combined -> required.add(
                            ResourceGenerationKey.of(combined.view().texture()));
                    case BindingSet.SamplerValue ignoredSampler -> {
                    }
                    case BindingSet.AccelerationStructureValue ignoredAccelerationStructure -> {
                    }
                }
            }
        }
        for (BuildBottomLevelAccelerationStructureCommand build : blasBuilds) {
            for (var geometry : build.geometries()) {
                required.add(ResourceGenerationKey.of(geometry.vertices().resource()));
                geometry.indices().ifPresent(indices -> required.add(ResourceGenerationKey.of(indices.resource())));
            }
        }
        for (RenderCommand command : preTraceCommands) {
            switch (command) {
                case WriteBufferCommand write -> locallyWritten.add(
                        ResourceGenerationKey.of(write.destination().resource()));
                case WriteTextureCommand write -> locallyWritten.add(
                        ResourceGenerationKey.of(write.destination().resource()));
                case CopyBufferCommand copy -> {
                    required.add(ResourceGenerationKey.of(copy.source().resource()));
                    locallyWritten.add(ResourceGenerationKey.of(copy.destination().resource()));
                }
                case CopyTextureRegionCommand copy -> {
                    required.add(ResourceGenerationKey.of(copy.source().resource()));
                    locallyWritten.add(ResourceGenerationKey.of(copy.destination().resource()));
                }
                case CopyBufferToTextureCommand copy -> {
                    required.add(ResourceGenerationKey.of(copy.source().resource()));
                    locallyWritten.add(ResourceGenerationKey.of(copy.destination().resource()));
                }
                case CopyTextureToBufferCommand copy -> {
                    required.add(ResourceGenerationKey.of(copy.source().resource()));
                    locallyWritten.add(ResourceGenerationKey.of(copy.destination().resource()));
                }
                default -> {
                }
            }
        }
        required.removeAll(locallyWritten);
        return Set.copyOf(required);
    }

    public long sequence() { return sequence; }

    public TextureView output() { return output; }

    public AccelerationStructureResource tlas() { return tlas; }

    public Optional<BuildTopLevelAccelerationStructureCommand> tlasBuild() { return tlasBuild; }

    public List<AccelerationStructureResource> retirements() { return retirements; }

    public List<RenderCommand> preTraceCommands() { return preTraceCommands; }

    public int width() { return width; }

    public int height() { return height; }

    public int depth() { return depth; }

    private static void requireBinding(BindingLayout layout, BindingKey key, BindingType type) {
        BindingLayoutEntry entry = layout.require(key);
        if (entry.arrayCount() != 1 || entry.type() != type) {
            throw new IllegalArgumentException("reserved RT binding has wrong type or array count: " + key);
        }
    }

    private static List<AccelerationStructureInstance> copyInstances(
            List<? extends AccelerationStructureInstance> instances) {
        Objects.requireNonNull(instances, "instances");
        return new ArrayList<AccelerationStructureInstance>(instances);
    }

    private static Map<BindingKey, List<BindingSet.Value>> copyBindings(
            Map<BindingKey, ? extends List<? extends BindingSet.Value>> source,
            BindingKey output, BindingKey tlas, BindingLayout layout) {
        Objects.requireNonNull(source, "staticBindings");
        Map<BindingKey, List<BindingSet.Value>> copied = new HashMap<>();
        for (Map.Entry<BindingKey, ? extends List<? extends BindingSet.Value>> entry : source.entrySet()) {
            BindingKey key = Objects.requireNonNull(entry.getKey(), "static binding key");
            if (key.equals(output) || key.equals(tlas)) throw new IllegalArgumentException("reserved binding supplied twice");
            BindingLayoutEntry declaration = layout.require(key);
            List<? extends BindingSet.Value> values = Objects.requireNonNull(entry.getValue(), "static binding values");
            if (values.size() != declaration.arrayCount()) throw new IllegalArgumentException("static binding array mismatch: " + key);
            List<BindingSet.Value> checkedValues = values.stream().map(value -> Objects.requireNonNull(value,
                    "static binding value")).toList();
            for (BindingSet.Value value : checkedValues) {
                if (value.type() != declaration.type()) {
                    throw new IllegalArgumentException("static binding type mismatch: " + key);
                }
            }
            copied.put(key, checkedValues);
        }
        for (BindingLayoutEntry declaration : layout.entries()) {
            if (!declaration.key().equals(output) && !declaration.key().equals(tlas)
                    && !copied.containsKey(declaration.key())) {
                throw new IllegalArgumentException("RT binding is not supplied: " + declaration.key());
            }
        }
        return Map.copyOf(copied);
    }

    private static List<RenderCommand> copySetupCommands(List<? extends RenderCommand> source) {
        Objects.requireNonNull(source, "preTraceCommands");
        ArrayList<RenderCommand> result = new ArrayList<>(source.size());
        for (RenderCommand command : source) {
            RenderCommand checked = Objects.requireNonNull(command, "pre-trace command");
            if (checked instanceof BindRayTracingPipelineCommand || checked instanceof BindBindingSetCommand
                    || checked instanceof TraceRaysCommand
                    || checked instanceof BuildBottomLevelAccelerationStructureCommand
                    || checked instanceof BuildTopLevelAccelerationStructureCommand
                    || checked instanceof DestroyAccelerationStructureCommand) {
                throw new IllegalArgumentException("pre-trace command changes RT submission ordering: "
                        + checked.getClass().getSimpleName());
            }
            result.add(checked);
        }
        return List.copyOf(result);
    }
}

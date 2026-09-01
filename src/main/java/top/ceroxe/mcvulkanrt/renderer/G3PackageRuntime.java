package top.ceroxe.mcvulkanrt.renderer;

import com.mojang.blaze3d.opengl.GlTextureView;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.client.Minecraft;
import com.mojang.blaze3d.pipeline.RenderTarget;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.bridge.SemanticCaptureCoordinator;
import top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceRetirement;
import top.ceroxe.rt.renderer.api.AccelerationStructureBuildMode;
import top.ceroxe.rt.renderer.api.AccelerationStructureInstance;
import top.ceroxe.rt.renderer.api.AccelerationStructureKind;
import top.ceroxe.rt.renderer.api.AccelerationStructureResource;
import top.ceroxe.rt.renderer.api.AffineTransform3x4;
import top.ceroxe.rt.renderer.api.BindBindingSetCommand;
import top.ceroxe.rt.renderer.api.BindRayTracingPipelineCommand;
import top.ceroxe.rt.renderer.api.BindingKey;
import top.ceroxe.rt.renderer.api.BindingLayout;
import top.ceroxe.rt.renderer.api.BindingLayoutEntry;
import top.ceroxe.rt.renderer.api.BindingSet;
import top.ceroxe.rt.renderer.api.BindingType;
import top.ceroxe.rt.renderer.api.ByteRange;
import top.ceroxe.rt.renderer.api.BuildTopLevelAccelerationStructureCommand;
import top.ceroxe.rt.renderer.api.ClearColorCommand;
import top.ceroxe.rt.renderer.api.ClearColorValue;
import top.ceroxe.rt.renderer.api.CommandExecutionEvidence;
import top.ceroxe.rt.renderer.api.CpuFrame;
import top.ceroxe.rt.renderer.api.DestroyAccelerationStructureCommand;
import top.ceroxe.rt.renderer.api.RayTracingPipelineState;
import top.ceroxe.rt.renderer.api.RayTracingShaderGroup;
import top.ceroxe.rt.renderer.api.RenderCommand;
import top.ceroxe.rt.renderer.api.RenderCommandTransaction;
import top.ceroxe.rt.renderer.api.RenderResource;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.RenderResourceTransaction;
import top.ceroxe.rt.renderer.api.ResourceGenerationKey;
import top.ceroxe.rt.renderer.api.Renderer;
import top.ceroxe.rt.renderer.api.RendererBootstrap;
import top.ceroxe.rt.renderer.api.RendererPreset;
import top.ceroxe.rt.renderer.api.ResourceData;
import top.ceroxe.rt.renderer.api.ResourceSlice;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.ShaderModule;
import top.ceroxe.rt.renderer.api.ShaderProgram;
import top.ceroxe.rt.renderer.api.ShaderReflection;
import top.ceroxe.rt.renderer.api.ShaderStage;
import top.ceroxe.rt.renderer.api.TextureView;
import top.ceroxe.rt.renderer.api.TraceRaysCommand;
import top.ceroxe.rt.renderer.api.WriteBufferCommand;

/**
 * Stage-6 runtime. One bounded worker consumes the latest complete G2 package and one bounded
 * CPU frame is retained for the real Minecraft present boundary. No Minecraft object crosses the
 * package/admission boundary.
 */
public final class G3PackageRuntime implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G3");
    private static final G3PackageRuntime INSTANCE = new G3PackageRuntime();
    private static final long MAX_UPLOAD_BYTES = 256L << 20;
    private final AtomicReference<CpuFrame> latestFrame = new AtomicReference<>();
    private final AtomicReference<SemanticFramePackage> pending = new AtomicReference<>();
    private volatile long lastPackageId;
    private volatile long acceptedFrames;
    private volatile long visibleFrames;
    private volatile long rejectedFrames;
    private volatile long outputProducedFrames;
    private volatile long activeBlas;
    private volatile long activeTlasInstances;
    private volatile long retiredAccelerationStructures;
    private volatile long rejectionLogSuppressed;
    private long rejectionWarnings;
    private volatile String failure;
    private volatile boolean running;
    private Thread worker;
    private Renderer renderer;
    private RendererApiResourceTable persistentResources;
    private RtAccelerationStructurePlanner persistentPlanner;
    private long resourceRevision;
    private final SemanticResourceRetirement retirementLedger = new SemanticResourceRetirement(4096);
    private long commandSequence;
    private long tlasOrdinal;
    private AccelerationStructureResource previousTlas;
    private ByteBuffer upload;
    private boolean outputPublished;
    /** Resident backend-derived topology index buffers, bounded by the planner scene. */
    private final Map<RenderResourceId, top.ceroxe.rt.renderer.api.BufferResource> derivedIndices = new HashMap<>();

    private G3PackageRuntime() {
    }

    public static void install() {
        if (!Boolean.getBoolean("mcvulkanrt.rt.enabled")) {
            LOGGER.info("RendererAPI runtime dormant; set mcvulkanrt.rt.enabled=true to request RT takeover");
            return;
        }
        INSTANCE.start();
    }

    public static G3PackageRuntime current() {
        return INSTANCE;
    }

    private synchronized void start() {
        if (running) return;
        try {
            renderer = RendererBootstrap.open("vulkan-rt", RendererPreset.CPU_READBACK.configuration());
            if (renderer.status() != Renderer.Status.READY) throw new IllegalStateException("renderer is not ready: "
                    + renderer.health());
            persistentResources = new RendererApiResourceTable(G3FullDrawPackageAdmission.DEFAULT_LIMITS.maxResources());
            persistentPlanner = new RtAccelerationStructurePlanner(
                    G3FullDrawPackageAdmission.DEFAULT_LIMITS.maxGeometries());
            running = true;
            worker = new Thread(this::run, "MCVulkanRT-G3-PackageRuntime");
            worker.setDaemon(true);
            worker.setPriority(Thread.MIN_PRIORITY);
            worker.start();
            LOGGER.info("RendererAPI runtime active source=G2 SemanticFramePackage only boundedFrames=1");
        } catch (RuntimeException error) {
            failure = "runtime startup failed: " + error.getMessage();
            LOGGER.warn("RendererAPI runtime unavailable: {}", failure);
            close();
        }
    }

    private void run() {
        while (running && !Thread.currentThread().isInterrupted()) {
            try {
                SemanticFramePackage packageValue = SemanticCaptureCoordinator.get().latestPackage();
                if (packageValue != null && packageValue.packageId() != lastPackageId) {
                    lastPackageId = packageValue.packageId();
                    pending.set(packageValue);
                }
                SemanticFramePackage next = pending.getAndSet(null);
                if (next != null) execute(next);
                Thread.sleep(4L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (Throwable error) {
                failure = "G3 package execution failed closed: " + error.getClass().getSimpleName() + ": "
                        + error.getMessage();
                logBoundedFailure(failure);
            }
        }
    }

    private void execute(SemanticFramePackage source) throws Exception {
        Map<top.ceroxe.mcvulkanrt.semantic.SemanticResourceId,
                top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame.ResourceFact> metadata =
                RendererApiPackageProjection.resourceFacts(source);
        if (!metadata.isEmpty()) {
            RendererApiResourceTable metadataTable = persistentResources.snapshotAll();
            try {
                metadataTable.mergeSemanticSnapshots(metadata);
                persistentResources.replaceWith(metadataTable);
            } catch (RuntimeException metadataFailure) {
                logBoundedFailure("G3 resource metadata rejected: " + metadataFailure.getMessage());
            }
        }
        G3FullDrawPackageAdmission.Admission admission = G3FullDrawPackageAdmission.admit(source,
                G3FullDrawPackageAdmission.DEFAULT_LIMITS, persistentResources, persistentPlanner);
        if (!admission.accepted()) {
            G3GraphicsPackageAdmission.Admission graphics = G3GraphicsPackageAdmission.admit(source,
                    G3FullDrawPackageAdmission.DEFAULT_LIMITS, persistentResources);
            if (graphics.accepted()) {
                executeGraphics(source, graphics);
                return;
            }
            rejectedFrames++;
            logBoundedFailure("G3 package execution failed closed: rt=" + admission.rejection()
                    + " graphics=" + graphics.rejection());
            return;
        }
        List<top.ceroxe.rt.renderer.api.BufferResource> buffers = new ArrayList<>();
        Map<RenderResourceId, top.ceroxe.rt.renderer.api.BufferResource> unique = new HashMap<>();
        Set<RenderResourceId> usedDerivedIndices = new HashSet<>();
        List<top.ceroxe.rt.renderer.api.BufferResource> newDerivedIndices = new ArrayList<>();
        ArrayList<RenderCommand> commands = new ArrayList<>();
        commands.add(new ClearColorCommand(new ResourceSlice.TextureSlice(admission.output().texture(),
                admission.output().range()), new ClearColorValue(0.0f, 0.0f, 0.0f, 1.0f)));
        ArrayList<AccelerationStructureInstance> instances = new ArrayList<>();
        ArrayList<top.ceroxe.rt.renderer.api.BuildBottomLevelAccelerationStructureCommand> builds = new ArrayList<>();
        Set<RenderResourceId> buildIds = new HashSet<>();
        Set<RenderResourceId> instanceIds = new HashSet<>();
        Set<WriteKey> writes = new HashSet<>();
        for (G3FullDrawPackageAdmission.DrawPlan draw : admission.draws()) {
            var mapped = draw.geometry();
            var vertex = admission.resources().buffer(mapped.key().vertexBuffer());
            if (unique.putIfAbsent(vertex.id(), vertex) == null) buffers.add(vertex);
            ResourceSlice.BufferSlice sourceSlice = mapped.shaderGeometry().vertices();
            WriteKey vertexKey = new WriteKey(vertex.id(), sourceSlice.range().offsetBytes(),
                    sourceSlice.range().lengthBytes(), mapped.key().vertexContentVersion());
            if (writes.add(vertexKey)) {
                commands.add(new WriteBufferCommand(new ResourceSlice.BufferSlice(vertex,
                        new ByteRange(sourceSlice.range().offsetBytes(), sourceSlice.range().lengthBytes())),
                        new ResourceData(read(admission, mapped.key().vertexBuffer(), sourceSlice.range().offsetBytes(),
                                sourceSlice.range().lengthBytes()))));
            }
            mapped.geometry().indices().ifPresent(indexSlice -> {
                try {
                    if (mapped.derivedIndex().isPresent()) {
                        var derived = mapped.derivedIndex().orElseThrow();
                        usedDerivedIndices.add(derived.resource().id());
                        if (unique.putIfAbsent(derived.resource().id(), derived.resource()) == null) buffers.add(derived.resource());
                        if (!derivedIndices.containsKey(derived.resource().id())) {
                            newDerivedIndices.add(derived.resource());
                            WriteKey indexKey = new WriteKey(derived.resource().id(), 0L,
                                    derived.bytes().remaining(), derived.contentVersion());
                            if (writes.add(indexKey)) {
                                commands.add(new WriteBufferCommand(derived.slice(), new ResourceData(derived.bytes())));
                            }
                        }
                        return;
                    }
                    var index = admission.resources().buffer(mapped.key().indexBuffer());
                    if (unique.putIfAbsent(index.id(), index) == null) buffers.add(index);
                    WriteKey indexKey = new WriteKey(index.id(), indexSlice.range().offsetBytes(),
                            indexSlice.range().lengthBytes(), mapped.key().indexContentVersion());
                    if (writes.add(indexKey)) {
                        commands.add(new WriteBufferCommand(indexSlice,
                                new ResourceData(read(admission, mapped.key().indexBuffer(), indexSlice.range().offsetBytes(),
                                        indexSlice.range().lengthBytes()))));
                    }
                } catch (RuntimeException failure) {
                    throw failure;
                }
            });
            draw.build().ifPresent(build -> {
                if (buildIds.add(build.destination().id())) builds.add(build);
            });
            if (instanceIds.add(draw.blas().resource().id())) {
                instances.add(new AccelerationStructureInstance(draw.blas().resource(), AffineTransform3x4.identity(),
                        instances.size(), 0xff, 0, true, false));
            }
        }
        AccelerationStructureResource tlas = new AccelerationStructureResource(
                new RenderResourceId(0x6f10_0000_0000_0000L | (++tlasOrdinal & 0x0000_ffff_ffff_ffffL)),
                ResourceVersion.initial(), AccelerationStructureKind.TOP_LEVEL, true);
        BuildTopLevelAccelerationStructureCommand tlasBuild = new BuildTopLevelAccelerationStructureCommand(tlas,
                AccelerationStructureBuildMode.BUILD, instances);
        commands.addAll(builds);
        commands.add(tlasBuild);
        RayTracingPipelineState pipeline = pipeline();
        BindingSet bindings = new BindingSet(pipeline.program().bindingLayout(), Map.of(
                new BindingKey(0, 0), List.of(new BindingSet.TextureValue(admission.output(),
                        BindingType.READ_WRITE_STORAGE_TEXTURE)),
                new BindingKey(0, 1), List.of(new BindingSet.AccelerationStructureValue(tlas))));
        commands.add(new BindRayTracingPipelineCommand(pipeline));
        commands.add(BindBindingSetCommand.fixed(bindings));
        commands.add(new TraceRaysCommand(admission.output(), source.submitIndex() >= 0 ? sourceDimensions(admission)[0] : 1,
                sourceDimensions(admission)[1], 1));
        List<top.ceroxe.rt.renderer.api.BufferResource> changedBuffers = new ArrayList<>();
        List<top.ceroxe.rt.renderer.api.TextureResource> changedTextures = new ArrayList<>();
        for (RenderResource changed : admission.resources().changedResources().values()) {
            if (changed instanceof top.ceroxe.rt.renderer.api.BufferResource buffer) changedBuffers.add(buffer);
            else if (changed instanceof top.ceroxe.rt.renderer.api.TextureResource texture) changedTextures.add(texture);
        }
        for (top.ceroxe.rt.renderer.api.BufferResource derived : newDerivedIndices) {
            if (changedBuffers.stream().noneMatch(existing -> existing.id().equals(derived.id()))) {
                changedBuffers.add(derived);
            }
        }
        if (!outputPublished) changedTextures.add(admission.output().texture());
        var resources = new RenderResourceTransaction(++resourceRevision, changedBuffers,
                changedTextures, List.of());
        var resourceBatch = admission.resources().changedResources();
        var resourceEvidence = renderer.submitResources(resources);
        if (resourceEvidence.outcome() != top.ceroxe.rt.renderer.api.ResourceTransactionEvidence.Outcome.ACCEPTED) {
            persistentPlanner.rollback();
            throw new IllegalStateException("resource transaction rejected: " + resourceEvidence.detail());
        }
        admission.resources().acknowledgeChangedResources(resourceBatch);
        outputPublished = true;
        CommandExecutionEvidence recorded = renderer.submitCommands(new RenderCommandTransaction(++commandSequence, commands));
        if (!recorded.outcome().accepted()) {
            persistentPlanner.rollback();
            throw new IllegalStateException("RT command rejected: " + recorded.detail());
        }
        CommandExecutionEvidence completed = await(commandSequence);
        if (!completed.outcome().outputProduced()) {
            persistentPlanner.rollback();
            throw new IllegalStateException("RT output not produced: " + completed.detail());
        }

        // Retire the predecessor only after the replacement TLAS has produced output.  Keeping
        // cleanup in a second transaction preserves the last accepted scene if the RT command
        // is rejected and lets the API dependency registry validate TLAS -> BLAS ordering.
        ArrayList<AccelerationStructureResource> retireAs = new ArrayList<>();
        if (previousTlas != null) retireAs.add(previousTlas);
        for (G3FullDrawPackageAdmission.DrawPlan draw : admission.draws()) {
            draw.blas().predecessor().ifPresent(retireAs::add);
        }
        retireAs.addAll(admission.retiredBlas());
        deduplicateAccelerationStructures(retireAs);
        if (!retireAs.isEmpty()) {
            ArrayList<RenderCommand> cleanup = new ArrayList<>(retireAs.size());
            for (AccelerationStructureResource resource : retireAs) {
                cleanup.add(new DestroyAccelerationStructureCommand(resource));
            }
            long cleanupSequence = ++commandSequence;
            CommandExecutionEvidence cleanupRecorded = renderer.submitCommands(
                    new RenderCommandTransaction(cleanupSequence, cleanup));
            if (!cleanupRecorded.outcome().accepted()) {
                persistentPlanner.rollback();
                throw new IllegalStateException("AS retirement command rejected: " + cleanupRecorded.detail());
            }
            CommandExecutionEvidence cleanupCompleted = awaitCompletion(cleanupSequence);
            if (cleanupCompleted.outcome() != CommandExecutionEvidence.Outcome.GPU_COMPLETED) {
                persistentPlanner.rollback();
                throw new IllegalStateException("AS retirement did not complete: " + cleanupCompleted.detail());
            }
        }
        List<ResourceGenerationKey> staleDerived = new ArrayList<>();
        for (Map.Entry<RenderResourceId, top.ceroxe.rt.renderer.api.BufferResource> entry : derivedIndices.entrySet()) {
            if (!usedDerivedIndices.contains(entry.getKey())) staleDerived.add(ResourceGenerationKey.of(entry.getValue()));
        }
        if (!staleDerived.isEmpty()) {
            var derivedRetirement = renderer.submitResources(new RenderResourceTransaction(++resourceRevision,
                    List.of(), List.of(), staleDerived));
            if (derivedRetirement.outcome() != top.ceroxe.rt.renderer.api.ResourceTransactionEvidence.Outcome.ACCEPTED) {
                persistentPlanner.rollback();
                throw new IllegalStateException("derived index retirement rejected: " + derivedRetirement.detail());
            }
        }
        persistentPlanner.commit();
        previousTlas = tlas;
        activeBlas = persistentPlanner.size();
        activeTlasInstances = instances.size();
        retiredAccelerationStructures += retireAs.size();
        persistentResources.replaceWith(admission.resources());
        if (!admission.closedResources().isEmpty()) {
            for (var id : admission.closedResources()) persistentResources.closeIfPresent(id);
            Map<top.ceroxe.mcvulkanrt.semantic.SemanticResourceId,
                    top.ceroxe.rt.renderer.api.ResourceGenerationKey> retirements = persistentResources.changedRetirements();
            if (!retirements.isEmpty()) {
                for (var entry : retirements.entrySet()) {
                    retirementLedger.request(entry.getKey().value(), entry.getValue().version().value());
                }
                var retirementEvidence = renderer.submitResources(new RenderResourceTransaction(++resourceRevision,
                        List.of(), List.of(), retirements.values()));
                if (retirementEvidence.outcome() != top.ceroxe.rt.renderer.api.ResourceTransactionEvidence.Outcome.ACCEPTED) {
                    throw new IllegalStateException("resource retirement rejected: " + retirementEvidence.detail());
                }
                for (var entry : retirements.entrySet()) {
                    if (!retirementLedger.acknowledge(entry.getKey().value(), entry.getValue().version().value())) {
                        throw new IllegalStateException("resource retirement consumer acknowledgement missing: " + entry.getKey());
                    }
                }
                persistentResources.acknowledgeChangedRetirements(retirements);
            }
        }
        for (top.ceroxe.rt.renderer.api.BufferResource derived : newDerivedIndices) {
            derivedIndices.put(derived.id(), derived);
        }
        for (ResourceGenerationKey retirement : staleDerived) derivedIndices.remove(retirement.id());
        CpuFrame frame = awaitCpuFrame();
        latestFrame.set(frame);
        acceptedFrames++;
        outputProducedFrames++;
        LOGGER.info("RendererAPI RT frame accepted sequence={} output=OUTPUT_PRODUCED draws={} blas={} tlasInstances={}",
                source.submitIndex(), admission.draws().size(), builds.size(), instances.size());
    }

    /** Executes a complete package through the generic graphics lane exactly once. */
    private void executeGraphics(SemanticFramePackage source,
            G3GraphicsPackageAdmission.Admission admission) throws Exception {
        List<top.ceroxe.rt.renderer.api.BufferResource> buffers = new ArrayList<>();
        Map<RenderResourceId, top.ceroxe.rt.renderer.api.BufferResource> unique = new HashMap<>();
        Set<WriteKey> writes = new HashSet<>();
        ArrayList<RenderCommand> commands = new ArrayList<>();
        for (SemanticWorldFrame.Draw draw : admission.draws()) {
            for (SemanticWorldFrame.BufferBinding vertex : draw.vertexBuffers()) {
                appendGraphicsBufferUpload(admission, vertex.resource(), vertex.offset(), vertex.length(),
                        unique, buffers, writes, commands);
            }
            if (draw.indexed()) {
                appendGraphicsBufferUpload(admission, draw.indexBuffer(), draw.indexOffset(), draw.indexLength(),
                        unique, buffers, writes, commands);
            }
            for (SemanticWorldFrame.UniformBinding uniform : draw.uniforms()) {
                appendGraphicsBufferUpload(admission, uniform.resource(), uniform.offset(), uniform.length(),
                        unique, buffers, writes, commands);
            }
            if (!draw.textures().isEmpty()) {
                throw new IllegalArgumentException("graphics texture upload requires an exact texture-write witness");
            }
        }
        commands.addAll(G3GraphicsCommandBuilder.build(admission));
        List<top.ceroxe.rt.renderer.api.BufferResource> changedBuffers = new ArrayList<>();
        List<top.ceroxe.rt.renderer.api.TextureResource> changedTextures = new ArrayList<>();
        for (RenderResource changed : admission.resources().changedResources().values()) {
            if (changed instanceof top.ceroxe.rt.renderer.api.BufferResource buffer) changedBuffers.add(buffer);
            else if (changed instanceof top.ceroxe.rt.renderer.api.TextureResource texture) changedTextures.add(texture);
        }
        if (!outputPublished) changedTextures.add(admission.output().texture());
        var resourceBatch = admission.resources().changedResources();
        var resourceEvidence = renderer.submitResources(new RenderResourceTransaction(++resourceRevision,
                changedBuffers, changedTextures, List.of()));
        if (resourceEvidence.outcome() != top.ceroxe.rt.renderer.api.ResourceTransactionEvidence.Outcome.ACCEPTED) {
            throw new IllegalStateException("graphics resource transaction rejected: " + resourceEvidence.detail());
        }
        admission.resources().acknowledgeChangedResources(resourceBatch);
        outputPublished = true;
        CommandExecutionEvidence recorded = renderer.submitCommands(new RenderCommandTransaction(++commandSequence, commands));
        if (!recorded.outcome().accepted()) {
            throw new IllegalStateException("graphics command rejected: " + recorded.detail());
        }
        CommandExecutionEvidence completed = await(commandSequence);
        if (!completed.outcome().outputProduced()) {
            throw new IllegalStateException("graphics output not produced: " + completed.detail());
        }
        persistentResources.replaceWith(admission.resources());
        for (var id : admission.closedResources()) persistentResources.closeIfPresent(id);
        CpuFrame frame = awaitCpuFrame();
        latestFrame.set(frame);
        acceptedFrames++;
        outputProducedFrames++;
        LOGGER.info("RendererAPI graphics frame accepted sequence={} output=OUTPUT_PRODUCED draws={} buffers={}",
                source.submitIndex(), admission.draws().size(), buffers.size());
    }

    private void appendGraphicsBufferUpload(G3GraphicsPackageAdmission.Admission admission,
            top.ceroxe.mcvulkanrt.semantic.SemanticResourceId resource, long offset, long length,
            Map<RenderResourceId, top.ceroxe.rt.renderer.api.BufferResource> unique,
            List<top.ceroxe.rt.renderer.api.BufferResource> buffers, Set<WriteKey> writes,
            List<RenderCommand> commands) {
        var buffer = admission.resources().buffer(resource);
        if (unique.putIfAbsent(buffer.id(), buffer) == null) buffers.add(buffer);
        WriteKey key = new WriteKey(buffer.id(), offset, length, admission.resources().contentVersion(resource));
        boolean owned = admission.assets().hasKnownContent(new SemanticContentSlice(resource, 0, offset, length));
        if (owned && writes.add(key)) {
            ByteBuffer payload = read(admission.assets(), resource, offset, length);
            commands.add(new WriteBufferCommand(new ResourceSlice.BufferSlice(buffer, new ByteRange(offset, length)),
                    new ResourceData(payload)));
        }
    }

    private int[] sourceDimensions(G3FullDrawPackageAdmission.Admission admission) {
        return new int[]{admission.frame().width(), admission.frame().height()};
    }

    private ByteBuffer read(G3FullDrawPackageAdmission.Admission admission,
            top.ceroxe.mcvulkanrt.semantic.SemanticResourceId resource, long offset, long length) {
        return read(admission.assets(), resource, offset, length);
    }

    private ByteBuffer read(top.ceroxe.mcvulkanrt.semantic.SemanticAssetView assets,
            top.ceroxe.mcvulkanrt.semantic.SemanticResourceId resource, long offset, long length) {
        if (length <= 0L || length > MAX_UPLOAD_BYTES || length > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("G3 upload exceeds bounded package limit");
        }
        ByteBuffer bytes = ByteBuffer.allocateDirect(Math.toIntExact(length)).order(ByteOrder.nativeOrder());
        assets.readKnown(new SemanticContentSlice(resource, 0, offset, length), bytes);
        return bytes.flip();
    }

    private CommandExecutionEvidence await(long sequence) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        CommandExecutionEvidence latest;
        do {
            latest = renderer.commandExecutionEvidence(sequence).orElseThrow();
            if (latest.outcome() == CommandExecutionEvidence.Outcome.OUTPUT_PRODUCED) return latest;
            if (latest.outcome() == CommandExecutionEvidence.Outcome.REJECTED
                    || latest.outcome() == CommandExecutionEvidence.Outcome.BLOCKED) return latest;
            Thread.sleep(1L);
        } while (System.nanoTime() < deadline);
        throw new IllegalStateException("RT command timed out: " + latest.detail());
    }

    private CommandExecutionEvidence awaitCompletion(long sequence) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        CommandExecutionEvidence latest;
        do {
            latest = renderer.commandExecutionEvidence(sequence).orElseThrow();
            if (latest.outcome() == CommandExecutionEvidence.Outcome.GPU_COMPLETED
                    || latest.outcome() == CommandExecutionEvidence.Outcome.OUTPUT_PRODUCED
                    || latest.outcome() == CommandExecutionEvidence.Outcome.REJECTED
                    || latest.outcome() == CommandExecutionEvidence.Outcome.BLOCKED) return latest;
            Thread.sleep(1L);
        } while (System.nanoTime() < deadline);
        throw new IllegalStateException("AS retirement command timed out: " + latest.detail());
    }

    private static void deduplicateAccelerationStructures(List<AccelerationStructureResource> resources) {
        Set<RenderResourceId> seen = new HashSet<>();
        resources.removeIf(resource -> !seen.add(resource.id()));
    }

    private CpuFrame awaitCpuFrame() throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        CpuFrame frame;
        do {
            frame = renderer.pollLatestCpuFrame().orElse(null);
            if (frame != null) return frame;
            Thread.sleep(1L);
        } while (System.nanoTime() < deadline);
        throw new IllegalStateException("CPU frame readback timed out");
    }

    /** Uploads exactly one completed RT frame at Minecraft's real present boundary. */
    public void hostPresent() {
        CpuFrame frame = latestFrame.getAndSet(null);
        if (frame == null) return;
        Minecraft minecraft = Minecraft.getInstance();
        RenderTarget target = minecraft == null || minecraft.gameRenderer == null ? null
                : minecraft.gameRenderer.mainRenderTarget();
        GpuTextureView view = target == null ? null : target.getColorTextureView();
        if (!(view instanceof GlTextureView glView) || target.width != frame.width() || target.height != frame.height()) {
            failure = "RT frame cannot be presented to exact Minecraft RGBA8 target";
            return;
        }
        long bytes = (long) frame.width() * frame.height() * 4L;
        if (bytes > MAX_UPLOAD_BYTES) throw new IllegalStateException("host upload exceeds bounded limit");
        if (upload == null || upload.capacity() < bytes) upload = MemoryUtil.memAlloc(Math.toIntExact(bytes));
        upload.clear();
        ByteBuffer source = frame.pixelsRgba8();
        int rowBytes = frame.width() * 4;
        for (int row = frame.height() - 1; row >= 0; row--) {
            ByteBuffer rowView = source.duplicate();
            rowView.position(row * rowBytes).limit((row + 1) * rowBytes);
            upload.put(rowView);
        }
        upload.flip();
        int previous = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        int alignment = GL11C.glGetInteger(GL11C.GL_UNPACK_ALIGNMENT);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, glView.glId());
        GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, 1);
        GL11C.glTexSubImage2D(GL11C.GL_TEXTURE_2D, 0, 0, 0, frame.width(), frame.height(),
                GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, upload);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, alignment);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, previous);
        visibleFrames++;
        LOGGER.info("RendererAPI RT frame visible sequence={} output=OUTPUT_PRODUCED presentedFrames={}",
                frame.frameSequence(), visibleFrames);
    }

    public boolean active() { return running; }
    public String failure() { return failure; }
    public long acceptedFrames() { return acceptedFrames; }
    public long visibleFrames() { return visibleFrames; }
    public long rejectedFrames() { return rejectedFrames; }
    public long outputProducedFrames() { return outputProducedFrames; }
    public long activeBlas() { return activeBlas; }
    public long activeTlasInstances() { return activeTlasInstances; }
    public long retiredAccelerationStructures() { return retiredAccelerationStructures; }

    /** Keep repeated invalid package diagnostics bounded so a persistent unsupported draw cannot
     * create an unbounded logger queue or retain every rejection string. */
    private void logBoundedFailure(String message) {
        long count = ++rejectionWarnings;
        if (count <= 4L || (count & 63L) == 0L) {
            LOGGER.warn("{} rejectionCount={} suppressed={}", message, count, rejectionLogSuppressed);
        } else {
            rejectionLogSuppressed++;
        }
    }

    @Override public synchronized void close() {
        running = false;
        if (worker != null) worker.interrupt();
        if (renderer != null) {
            LOGGER.info("RendererAPI RT aggregate accepted={} outputProduced={} visible={} rejected={} activeBlas={}"
                    + " tlasInstances={} retiredAS={}", acceptedFrames, outputProducedFrames, visibleFrames,
                    rejectedFrames, activeBlas, activeTlasInstances, retiredAccelerationStructures);
            renderer.close();
            renderer = null;
        }
        if (persistentPlanner != null) {
            persistentPlanner.close();
            persistentPlanner = null;
        }
        persistentResources = null;
        derivedIndices.clear();
        previousTlas = null;
        tlasOrdinal = 0L;
        outputPublished = false;
        rejectedFrames = 0L;
        outputProducedFrames = 0L;
        activeBlas = 0L;
        activeTlasInstances = 0L;
        retiredAccelerationStructures = 0L;
        rejectionWarnings = 0L;
        rejectionLogSuppressed = 0L;
        if (upload != null) {
            MemoryUtil.memFree(upload);
            upload = null;
        }
        latestFrame.set(null);
        pending.set(null);
    }

    private static RayTracingPipelineState pipeline() {
        BindingLayoutEntry output = new BindingLayoutEntry(new BindingKey(0, 0),
                BindingType.READ_WRITE_STORAGE_TEXTURE, 1, Set.of(ShaderStage.RAY_GENERATION), false);
        BindingLayoutEntry scene = new BindingLayoutEntry(new BindingKey(0, 1),
                BindingType.ACCELERATION_STRUCTURE, 1, Set.of(ShaderStage.RAY_GENERATION), false);
        ShaderModule raygen = module(0x7600L, ShaderStage.RAY_GENERATION, Shaderc.shaderc_raygen_shader,
                "#version 460\n#extension GL_EXT_ray_tracing : require\nlayout(set=0,binding=0,rgba8) uniform image2D outputImage;\nlayout(set=0,binding=1) uniform accelerationStructureEXT scene;\nlayout(location=0) rayPayloadEXT vec3 payload; void main(){ vec2 uv=(vec2(gl_LaunchIDEXT.xy)+vec2(0.5))/vec2(gl_LaunchSizeEXT.xy); vec3 d=normalize(vec3(uv*2.0-1.0,-1.0)); payload=vec3(0.0); traceRayEXT(scene,gl_RayFlagsOpaqueEXT,0xff,0,0,0,vec3(0.0),0.001,d,100.0,0); imageStore(outputImage,ivec2(gl_LaunchIDEXT.xy),vec4(payload,1.0)); }",
                List.of(output, scene));
        ShaderModule miss = module(0x7601L, ShaderStage.RAY_MISS, Shaderc.shaderc_miss_shader,
                "#version 460\n#extension GL_EXT_ray_tracing : require\nlayout(location=0) rayPayloadInEXT vec3 payload; void main(){ payload=vec3(0.0,0.0,1.0); }",
                List.of());
        ShaderModule hit = module(0x7602L, ShaderStage.RAY_CLOSEST_HIT, Shaderc.shaderc_closesthit_shader,
                "#version 460\n#extension GL_EXT_ray_tracing : require\nlayout(location=0) rayPayloadInEXT vec3 payload; hitAttributeEXT vec2 a; void main(){ payload=vec3(1.0,0.0,0.0); }",
                List.of());
        ShaderProgram program = new ShaderProgram(new RenderResourceId(0x7603L), ResourceVersion.initial(),
                ShaderProgram.Kind.RAY_TRACING, List.of(raygen, miss, hit),
                new BindingLayout(List.of(output, scene)), 0);
        return new RayTracingPipelineState(program, List.of(RayTracingShaderGroup.general(raygen),
                RayTracingShaderGroup.general(miss), RayTracingShaderGroup.triangles(hit, null)), 1);
    }

    private record WriteKey(RenderResourceId resource, long offset, long length, long contentVersion) {
    }

    private static ShaderModule module(long id, ShaderStage stage, int kind, String source,
            List<BindingLayoutEntry> bindings) {
        long compiler = Shaderc.shaderc_compiler_initialize();
        long options = Shaderc.shaderc_compile_options_initialize();
        if (compiler == 0L || options == 0L) throw new IllegalStateException("shaderc initialization failed");
        long result = 0L;
        ByteBuffer sourceBytes = MemoryUtil.memUTF8(source, false);
        ByteBuffer fileBytes = MemoryUtil.memUTF8("mcvulkanrt-g3-runtime.glsl", true);
        ByteBuffer entryBytes = MemoryUtil.memUTF8("main", true);
        try {
            Shaderc.shaderc_compile_options_set_source_language(options, Shaderc.shaderc_source_language_glsl);
            Shaderc.shaderc_compile_options_set_target_env(options, Shaderc.shaderc_target_env_vulkan,
                    Shaderc.shaderc_env_version_vulkan_1_2);
            result = Shaderc.shaderc_compile_into_spv(compiler, sourceBytes, kind, fileBytes, entryBytes, options);
            if (result == 0L || Shaderc.shaderc_result_get_compilation_status(result)
                    != Shaderc.shaderc_compilation_status_success) {
                throw new IllegalStateException("shaderc compilation failed: "
                        + (result == 0L ? "null" : Shaderc.shaderc_result_get_error_message(result)));
            }
            ByteBuffer spirv = Shaderc.shaderc_result_get_bytes(result, Shaderc.shaderc_result_get_length(result))
                    .duplicate().order(ByteOrder.nativeOrder());
            return new ShaderModule(new RenderResourceId(id), ResourceVersion.initial(), stage, "main", spirv,
                    new ShaderReflection(bindings, 0));
        } finally {
            if (result != 0L) Shaderc.shaderc_result_release(result);
            MemoryUtil.memFree(entryBytes);
            MemoryUtil.memFree(fileBytes);
            MemoryUtil.memFree(sourceBytes);
            Shaderc.shaderc_compile_options_release(options);
            Shaderc.shaderc_compiler_release(compiler);
        }
    }
}

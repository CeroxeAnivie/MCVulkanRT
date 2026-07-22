package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor;
import top.ceroxe.mcvulkanrt.bridge.material.MinecraftMaterialAssetRegistry;
import top.ceroxe.mcvulkanrt.bridge.runtime.MinecraftRendererBridge;
import top.ceroxe.mcvulkanrt.bridge.runtime.CompiledSectionFacts;
import top.ceroxe.mcvulkanrt.bridge.runtime.CompiledSectionTracker;
import top.ceroxe.mcvulkanrt.bridge.runtime.FrameFacts;
import top.ceroxe.mcvulkanrt.bridge.runtime.SceneAssetIdAllocator;
import top.ceroxe.mcvulkanrt.bridge.runtime.SceneDelta;
import top.ceroxe.mcvulkanrt.bridge.runtime.SceneDeltaAccumulator;
import top.ceroxe.mcvulkanrt.bridge.runtime.SceneAssetStagingLedger;
import top.ceroxe.mcvulkanrt.bridge.runtime.SceneAssetResidencyLedger;
import top.ceroxe.mcvulkanrt.bridge.runtime.SectionAssetConversion;
import top.ceroxe.mcvulkanrt.diagnostics.RuntimeProbe;
import top.ceroxe.mcvulkanrt.renderer.api.RayTracingRenderer;
import top.ceroxe.mcvulkanrt.renderer.api.RayTracingRendererConfig;
import top.ceroxe.mcvulkanrt.renderer.api.RendererBootstrap;
import top.ceroxe.mcvulkanrt.renderer.api.SceneTransaction;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Minecraft/Fabric 与 renderer core 之间的稳定边界。
 *
 * <p>RT backend 不能直接长满 Minecraft 类依赖。世界提取必须收束在 bridge
 * 之后，这样后续即使替换脆弱的 Mixin hook 点，也不会污染 Vulkan memory、
 * queue、scene cache 等底层模块。</p>
 */
public final class MinecraftBridge {
    private final Path configDir;
    private final RuntimeProbe runtimeProbe;
    private final SceneDeltaAccumulator pendingScene = new SceneDeltaAccumulator();
    private final SceneAssetStagingLedger stagedAssets = new SceneAssetStagingLedger();
    private final SceneAssetResidencyLedger residentAssets = new SceneAssetResidencyLedger();
    private final SceneAssetIdAllocator assetIds = new SceneAssetIdAllocator();
    private final CompiledSectionTracker compiledSections = new CompiledSectionTracker(assetIds);
    private final MinecraftMaterialAssetRegistry materialAssets =
            new MinecraftMaterialAssetRegistry(assetIds);
    private final MinecraftCompiledSectionDecoder sectionDecoder =
            new MinecraftCompiledSectionDecoder(materialAssets);
    private MinecraftRendererBridge rendererBridge;
    private FrameFacts pendingFrame;

    public MinecraftBridge(Path configDir, RuntimeProbe runtimeProbe) {
        this.configDir = Objects.requireNonNull(configDir, "configDir");
        this.runtimeProbe = Objects.requireNonNull(runtimeProbe, "runtimeProbe");
        VanillaMaterialExtractor.install();
    }

    public Path configDir() {
        return configDir;
    }

    public RuntimeProbe runtimeProbe() {
        return runtimeProbe;
    }

    /**
     * Lazily opens the standalone Vulkan provider. Construction is intentionally deferred until a
     * real Minecraft frame/scene path needs it: the CFR frame lifecycle configures and acquires the
     * surface inside {@code Minecraft.renderFrame}, while provider probing is safe during client
     * bootstrap but native session creation is needless before that boundary.
     */
    public synchronized MinecraftRendererBridge rendererBridge() {
        if (rendererBridge == null) {
            RayTracingRenderer renderer = RendererBootstrap.open(
                    "vulkan-rt",
                    RayTracingRendererConfig.defaults()
            );
            rendererBridge = new MinecraftRendererBridge(renderer);
        }
        return rendererBridge;
    }

    /** Returns whether the provider owner has been opened without creating native resources. */
    public synchronized boolean rendererOpened() {
        return rendererBridge != null;
    }

    /** Queues immutable Minecraft facts; no renderer revision is consumed by this call. */
    public synchronized void observeSceneDelta(SceneDelta delta) {
        SceneDelta filtered = stagedAssets.filter(Objects.requireNonNull(delta, "delta"));
        if (filtered.hasChanges()) {
            pendingScene.merge(filtered, residentAssets);
        }
    }

    /** Replaces an unsubmitted camera frame without consuming renderer ordering. */
    public synchronized void observeFrame(FrameFacts frame) {
        pendingFrame = Objects.requireNonNull(frame, "frame");
    }

    /**
     * Captures Minecraft's per-section appearance transition into stable renderer instances.
     * Only changed, accepted, geometry-bearing sections allocate immutable API values; the full
     * frustum can therefore be scanned every frame without rebuilding meshes or the TLAS.
     */
    public synchronized int observeSectionVisibilities(
            Iterable<SectionRenderDispatcher.RenderSection> visibleSections,
            long now
    ) {
        Objects.requireNonNull(visibleSections, "visibleSections");
        ArrayList<top.ceroxe.mcvulkanrt.renderer.api.SceneInstance> updates = null;
        for (SectionRenderDispatcher.RenderSection section : visibleSections) {
            if (section == null) {
                continue;
            }
            long sectionNode = section.getSectionNode();
            CompiledSectionTracker.VisibilityUpdate update = compiledSections.observeVisibility(
                    SectionPos.x(sectionNode),
                    SectionPos.y(sectionNode),
                    SectionPos.z(sectionNode),
                    section.getVisibility(now)
            );
            if (update == null) {
                continue;
            }
            if (updates == null) {
                updates = new ArrayList<>();
            }
            updates.add(SectionAssetConversion.instance(update));
        }
        if (updates == null) {
            return 0;
        }
        observeSceneDelta(new SceneDelta(
                false,
                new SceneTransaction.Upserts(
                        List.of(), List.of(), List.of(), updates, List.of()
                ),
                SceneTransaction.Removals.empty()
        ));
        return updates.size();
    }

    /** Reserves the only generation that a scheduled Minecraft section compiler may publish. */
    public synchronized CompiledSectionTracker.Ticket requestSectionCompilation(
            int sectionX,
            int sectionY,
            int sectionZ
    ) {
        return compiledSections.request(sectionX, sectionY, sectionZ);
    }

    /**
     * Accepts one completed immutable section result without publishing a renderer revision.
     * Late/cancelled generations collapse to {@link CompiledSectionTracker.Outcome#STALE} and
     * cannot mutate the pending scene batch.
     */
    public synchronized CompiledSectionTracker.Outcome observeCompiledSection(
            CompiledSectionTracker.Ticket ticket,
            CompiledSectionFacts facts
    ) {
        CompiledSectionTracker.Admission admission = compiledSections.complete(ticket, facts);
        SceneDelta delta = SectionAssetConversion.delta(admission);
        if (delta.hasChanges()) {
            observeSceneDelta(delta);
        }
        return admission.outcome();
    }

    /**
     * Decodes a successful Minecraft compiler result only while its ticket is still current.
     * The second generation check in {@link #observeCompiledSection(CompiledSectionTracker.Ticket,
     * CompiledSectionFacts)} closes the reset/recompile race that can occur during array decoding.
     */
    public CompiledSectionTracker.Outcome observeCompiledSection(
            CompiledSectionTracker.Ticket ticket,
            SectionRenderTrace trace
    ) {
        synchronized (this) {
            if (!compiledSections.isCurrent(ticket)) {
                return CompiledSectionTracker.Outcome.STALE;
            }
        }
        CompiledSectionFacts facts = sectionDecoder.decode(ticket, trace);
        return observeCompiledSection(ticket, facts);
    }

    /** Stages exact same-id texture replacements reported by Minecraft's animation owner. */
    public synchronized int observeTextureGenerations(int[] vanillaTextureIds) {
        int replacements = 0;
        for (var texture : materialAssets.refreshTextures(vanillaTextureIds)) {
            observeSceneDelta(new SceneDelta(
                    false,
                    new SceneTransaction.Upserts(
                            java.util.List.of(texture),
                            java.util.List.of(),
                            java.util.List.of(),
                            java.util.List.of(),
                            java.util.List.of()
                    ),
                    SceneTransaction.Removals.empty()
            ));
            replacements++;
        }
        return replacements;
    }

    /** Retires exactly the section identities owned by one authoritatively unloaded chunk. */
    public synchronized int observeChunkRemoved(int chunkX, int chunkZ) {
        var retirements = compiledSections.retireChunk(chunkX, chunkZ);
        if (!retirements.isEmpty()) {
            observeSceneDelta(SectionAssetConversion.retirements(retirements));
        }
        return retirements.size();
    }

    /**
     * Invalidates all scene facts derived from an older Minecraft resource generation.
     * Publication remains deferred to the normal render-thread transaction boundary.
     */
    public synchronized void stageRendererSceneReset() {
        compiledSections.resetWorld();
        stagedAssets.clear();
        pendingScene.reset();
        pendingFrame = null;
    }

    /**
     * Publishes the currently coalesced facts on the render-thread transaction boundary.
     *
     * @return the accepted revision, or {@code -1} when no provider has been opened and no facts
     *         were present
     */
    public synchronized long publishPendingScene() {
        if (!pendingScene.hasPendingChanges()) {
            return rendererBridge == null ? -1L : rendererBridge.snapshot().acceptedSceneRevision();
        }
        if (rendererBridge == null) {
            rendererBridge();
        }
        SceneDeltaAccumulator.PendingBatch pending = pendingScene.snapshotPending();
        long accepted = rendererBridge.apply(pending.delta());
        residentAssets.accept(pending.delta());
        pendingScene.acknowledge(pending);
        return accepted;
    }

    /**
     * Submits the newest complete frame only after a scene generation has been accepted.
     * Backpressure leaves the exact immutable value pending for the next render boundary.
     */
    public synchronized long publishPendingFrame() {
        if (pendingFrame == null || rendererBridge == null
                || rendererBridge.snapshot().acceptedSceneRevision() < 0L) {
            return -1L;
        }
        FrameFacts submitted = pendingFrame;
        long sequence = rendererBridge.submit(submitted);
        if (pendingFrame == submitted) {
            pendingFrame = null;
        }
        return sequence;
    }

    /**
     * Publishes an empty reset generation for a new ClientLevel while preserving monotonic bridge
     * clocks. A world switch is not allowed to reuse revision zero: doing so would let an old async
     * section result masquerade as a new world's geometry.
     */
    public synchronized long resetRendererSceneIfOpened() {
        stageRendererSceneReset();
        if (rendererBridge == null) {
            return -1L;
        }
        // Reset is a real scene transaction, not a local bookkeeping operation. Keep the
        // immutable batch resident until the renderer accepts it; a rejected submission must be
        // retryable or an old world's asynchronous work can survive into the next world.
        SceneDeltaAccumulator.PendingBatch pending = pendingScene.snapshotPending();
        long accepted = rendererBridge.apply(pending.delta());
        residentAssets.accept(pending.delta());
        pendingScene.acknowledge(pending);
        return accepted;
    }

    public synchronized void closeRenderer() {
        compiledSections.resetWorld();
        stagedAssets.clear();
        residentAssets.clear();
        pendingFrame = null;
        if (rendererBridge == null) {
            pendingScene.drain();
            return;
        }
        pendingScene.drain();
        rendererBridge.close();
        rendererBridge = null;
    }
}

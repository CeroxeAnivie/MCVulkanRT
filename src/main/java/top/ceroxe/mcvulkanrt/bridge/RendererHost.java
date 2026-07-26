package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.SectionUpdateRenderState;
import net.minecraft.core.SectionPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.bridge.section.SectionResourceIds;
import top.ceroxe.mcvulkanrt.bridge.section.SectionTaskDispatcher;
import top.ceroxe.mcvulkanrt.bridge.presentation.MinecraftVulkanFrameConsumer;
import top.ceroxe.mcvulkanrt.mixin.SectionRenderSectionAccessor;
import top.ceroxe.rt.renderer.api.AffineTransform;
import top.ceroxe.rt.renderer.api.CameraState;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.RayTracingRenderer;
import top.ceroxe.rt.renderer.api.RayTracingRendererConfig;
import top.ceroxe.rt.renderer.api.RendererDiagnostics;
import top.ceroxe.rt.renderer.api.RendererBootstrap;
import top.ceroxe.rt.renderer.api.SceneInstance;
import top.ceroxe.rt.renderer.api.SceneTransaction;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Single render-thread owner of RTAPI revisions and Minecraft section workers.
 *
 * <p>Scene publication happens at the renderer pre-frame boundary. Section work
 * scheduled while rendering frame N can therefore only become visible in frame
 * N+1, after its immutable completion has crossed the main-thread queue.</p>
 */
final class RendererHost implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT");
    private static final long FALLBACK_MATERIAL_ID = 1L;
    private static final int MAX_SECTION_MUTATIONS_PER_REVISION = 4;
    private static final long MAX_SECTION_UPLOAD_BYTES_PER_REVISION = 8L * 1024L * 1024L;
    private static final long PROGRESS_LOG_INTERVAL_NANOS = 5_000_000_000L;
    private static final MaterialAsset FALLBACK_MATERIAL = MaterialAsset.builder(FALLBACK_MATERIAL_ID)
            .baseColorRgba8(0xFFFF_FFFF)
            .roughness(1.0F)
            .metallic(0.0F)
            .build();

    private final Thread ownerThread = Thread.currentThread();
    private final SectionTaskDispatcher sectionDispatcher = new SectionTaskDispatcher();
    private final SectionResourceIds resourceIds = new SectionResourceIds();
    private final RendererTimeline timeline = new RendererTimeline();
    private final Map<Long, SectionTaskDispatcher.CompletedUpdate> pendingSectionUpdates =
            new LinkedHashMap<>();
    private final Set<Long> residentSections = new HashSet<>();

    private RayTracingRenderer renderer;
    private MinecraftVulkanFrameConsumer frameConsumer;
    private boolean levelTransition;
    private boolean worldActive;
    private boolean sceneResetPending;
    private boolean closed;
    private long nextProgressLogNanos;
    private int latestSectionBatchSize;
    private long latestSectionBatchUploadBytes;
    private boolean latestSceneAdmissionDeferred;

    void beginLevelTransition(ClientLevel nextLevel) {
        requireOwnerThread();
        requireOpen();
        if (levelTransition) {
            throw new IllegalStateException("nested Minecraft level transitions are not supported");
        }
        levelTransition = true;
        worldActive = nextLevel != null;
        sectionDispatcher.resetWorld(worldActive);
        discardSectionPublicationState();
        sceneResetPending = true;
    }

    void endLevelTransition() {
        requireOwnerThread();
        requireOpen();
        if (!levelTransition) {
            throw new IllegalStateException("Minecraft level transition ended without a matching start");
        }
        levelTransition = false;
    }

    void onAllChanged() {
        requireOwnerThread();
        requireOpen();
        // LevelExtractor.setLevel invokes allChanged internally. The enclosing transition
        // already performed the one required world reset.
        if (levelTransition) {
            return;
        }
        sectionDispatcher.resetWorld(worldActive);
        discardSectionPublicationState();
        sceneResetPending = true;
    }

    void scheduleSectionUpdates(
            List<SectionUpdateRenderState> updates,
            SectionCompiler compiler,
            CameraRenderState camera,
            ViewArea viewArea
    ) {
        requireOwnerThread();
        requireOpen();
        if (!worldActive) {
            return;
        }
        sectionDispatcher.schedule(updates, compiler, camera, viewArea);
    }

    void invalidateSection(long sectionNode) {
        requireOpen();
        // ViewArea rotation is a render-thread operation in 26.2. Keep the assertion here:
        // accepting an off-thread invalidation would break completed-result ordering.
        requireOwnerThread();
        if (worldActive) {
            sectionDispatcher.invalidate(sectionNode);
        }
    }

    void beginFrame() {
        requireOwnerThread();
        requireOpen();
        collectCompletedSections();
        if (!publishPendingReset()) {
            return;
        }
        publishCompletedSections();
    }

    void submitFrame(CameraRenderState camera, int width, int height) {
        requireOwnerThread();
        requireOpen();
        if (!worldActive || sceneResetPending || width <= 0 || height <= 0) {
            return;
        }
        java.util.Optional<CameraState> adaptedCamera = MinecraftCameraAdapter.adapt(camera);
        if (adaptedCamera.isEmpty()) {
            return;
        }
        RayTracingRenderer activeRenderer = renderer();
        CameraState cameraState = adaptedCamera.orElseThrow();
        boolean frameAccepted = timeline.trySubmit(activeRenderer, width, height, cameraState);
        logProgressIfDue(activeRenderer, frameAccepted);
    }

    void presentLatestFrame(RenderTarget target) {
        requireOwnerThread();
        requireOpen();
        if (!worldActive || sceneResetPending || frameConsumer == null) {
            return;
        }
        frameConsumer.presentLatest(target);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        requireOwnerThread();
        closed = true;
        Throwable failure = null;
        try {
            sectionDispatcher.close();
        } catch (Throwable dispatcherFailure) {
            failure = dispatcherFailure;
        }
        if (frameConsumer != null) {
            try {
                frameConsumer.close();
            } catch (Throwable consumerFailure) {
                if (failure == null) {
                    failure = consumerFailure;
                } else {
                    failure.addSuppressed(consumerFailure);
                }
            } finally {
                frameConsumer = null;
            }
        }
        if (renderer != null) {
            try {
                renderer.close();
            } catch (Throwable rendererFailure) {
                if (failure == null) {
                    failure = rendererFailure;
                } else {
                    failure.addSuppressed(rendererFailure);
                }
            } finally {
                renderer = null;
            }
        }
        if (failure != null) {
            throw new IllegalStateException("MCVulkanRT shutdown failed", failure);
        }
    }

    private boolean publishPendingReset() {
        if (!sceneResetPending) {
            return true;
        }
        if (renderer == null && !worldActive) {
            sceneResetPending = false;
            return true;
        }
        SceneTransaction.Builder transaction = SceneTransaction
                .builder(nextSceneRevision())
                .resetScene();
        if (worldActive) {
            transaction.upsert(FALLBACK_MATERIAL);
        }
        if (!timeline.tryApply(renderer(), transaction.build())) {
            return false;
        }
        sceneResetPending = false;
        return true;
    }

    private void collectCompletedSections() {
        List<SectionTaskDispatcher.CompletedUpdate> updates = sectionDispatcher.drainCompletedUpdates();
        if (!worldActive) {
            pendingSectionUpdates.clear();
            return;
        }
        for (SectionTaskDispatcher.CompletedUpdate update : updates) {
            // A rejected scene generation may coexist with newer worker completions.
            // Retaining only the newest desired state per Section bounds memory by the
            // active Section set and lets a reset/removal supersede a stale build.
            pendingSectionUpdates.remove(update.sectionNode());
            pendingSectionUpdates.put(update.sectionNode(), update);
        }
    }

    private void publishCompletedSections() {
        if (!worldActive || pendingSectionUpdates.isEmpty()) {
            return;
        }
        // A scene generation must cross frame admission before the next generation
        // may replace it. This keeps continuous world ingestion from starving the
        // frame timeline while BLAS/TLAS work converges asynchronously.
        if (!timeline.acceptedSceneHasSubmittedFrame()) {
            return;
        }

        List<SectionTaskDispatcher.CompletedUpdate> updates = selectSectionPublicationBatch();
        SceneTransaction.Builder transaction = SceneTransaction.builder(nextSceneRevision());
        boolean changed = false;
        for (SectionTaskDispatcher.CompletedUpdate update : updates) {
            if (update instanceof SectionTaskDispatcher.BuiltSection built && !built.payload().isEmpty()) {
                SectionResourceIds.Ids ids = resourceIds.getOrCreate(built.sectionNode());
                transaction.upsert(built.payload().toMeshAsset(ids.meshId()));
                transaction.upsert(SceneInstance.builder(ids.instanceId(), ids.meshId())
                        .transform(sectionTransform(built.sectionNode()))
                        .build());
                changed = true;
            } else if (residentSections.contains(update.sectionNode())) {
                SectionResourceIds.Ids ids = resourceIds.get(update.sectionNode());
                if (ids == null) {
                    throw new IllegalStateException(
                            "resident Section has no RT resource identity: " + update.sectionNode()
                    );
                }
                transaction.removeInstance(ids.instanceId());
                transaction.removeMesh(ids.meshId());
                changed = true;
            }
        }
        latestSectionBatchSize = updates.size();
        latestSectionBatchUploadBytes = estimatedUploadBytes(updates);
        latestSceneAdmissionDeferred = false;
        if (changed) {
            if (!timeline.tryApply(renderer(), transaction.build())) {
                latestSceneAdmissionDeferred = true;
                return;
            }
        }

        // Commit bridge-owned residency before invoking Minecraft callbacks. If a
        // metadata publication itself fails, retrying the already accepted RT revision
        // would violate the API timeline and would hide the actual invariant failure.
        for (SectionTaskDispatcher.CompletedUpdate update : updates) {
            if (update instanceof SectionTaskDispatcher.BuiltSection built && !built.payload().isEmpty()) {
                residentSections.add(update.sectionNode());
            } else {
                residentSections.remove(update.sectionNode());
                resourceIds.remove(update.sectionNode());
            }
        }
        for (SectionTaskDispatcher.CompletedUpdate update : updates) {
            // Only erase the exact desired state that was committed. This conditional
            // form preserves a newer completion if collection policy ever changes to
            // overlap publication with another producer.
            pendingSectionUpdates.remove(update.sectionNode(), update);
            if (update instanceof SectionTaskDispatcher.BuiltSection built) {
                publishSectionMetadata(built);
            }
        }
    }

    private List<SectionTaskDispatcher.CompletedUpdate> selectSectionPublicationBatch() {
        ArrayList<SectionTaskDispatcher.CompletedUpdate> selected =
                new ArrayList<>(MAX_SECTION_MUTATIONS_PER_REVISION);
        long uploadBytes = 0L;
        for (SectionTaskDispatcher.CompletedUpdate update : pendingSectionUpdates.values()) {
            if (selected.size() == MAX_SECTION_MUTATIONS_PER_REVISION) {
                break;
            }
            long updateBytes = estimatedUploadBytes(update);
            long candidateBytes = Math.addExact(uploadBytes, updateBytes);
            // An individually oversized Section must still make progress. Once one
            // update is selected, preserve completion order instead of skipping it
            // and allowing younger desired states to overtake it.
            if (!selected.isEmpty() && candidateBytes > MAX_SECTION_UPLOAD_BYTES_PER_REVISION) {
                break;
            }
            selected.add(update);
            uploadBytes = candidateBytes;
            if (uploadBytes >= MAX_SECTION_UPLOAD_BYTES_PER_REVISION) {
                break;
            }
        }
        if (selected.isEmpty()) {
            throw new IllegalStateException("non-empty Section publication queue produced no batch");
        }
        return List.copyOf(selected);
    }

    private static long estimatedUploadBytes(List<SectionTaskDispatcher.CompletedUpdate> updates) {
        long bytes = 0L;
        for (SectionTaskDispatcher.CompletedUpdate update : updates) {
            bytes = Math.addExact(bytes, estimatedUploadBytes(update));
        }
        return bytes;
    }

    private static long estimatedUploadBytes(SectionTaskDispatcher.CompletedUpdate update) {
        if (update instanceof SectionTaskDispatcher.BuiltSection built && !built.payload().isEmpty()) {
            return built.payload().estimatedGpuUploadBytes();
        }
        return 0L;
    }

    private void logProgressIfDue(RayTracingRenderer activeRenderer, boolean frameAccepted) {
        long now = System.nanoTime();
        // nanoTime has an arbitrary origin and may wrap. Subtraction is the only
        // comparison form whose ordering remains correct across that wrap.
        if (nextProgressLogNanos != 0L && now - nextProgressLogNanos < 0L) {
            return;
        }
        nextProgressLogNanos = now + PROGRESS_LOG_INTERVAL_NANOS;
        RendererDiagnostics diagnostics = activeRenderer.diagnostics();
        LOGGER.info(
                "RT bridge progress: frameAccepted={}, sequence={}, sceneRevision={}, "
                        + "providerSubmitted={}, providerCompleted={}, pendingSections={}, "
                        + "residentSections={}, queuedSectionBuilds={}, latestBatchSections={}, "
                        + "latestBatchUploadBytes={}, sceneAdmissionDeferred={}",
                frameAccepted,
                timeline.acceptedFrameSequence(),
                timeline.acceptedSceneRevision(),
                diagnostics.latestSubmittedFrameSequence(),
                diagnostics.latestCompletedFrameSequence(),
                pendingSectionUpdates.size(),
                residentSections.size(),
                sectionDispatcher.queuedTaskCount(),
                latestSectionBatchSize,
                latestSectionBatchUploadBytes,
                latestSceneAdmissionDeferred
        );
    }

    private RayTracingRenderer renderer() {
        if (renderer == null) {
            RayTracingRendererConfig configuration = RayTracingRendererConfig.defaults()
                    .toBuilder()
                    .cpuFrameReadbackEnabled(false)
                    .build();
            renderer = RendererBootstrap.open(configuration);
            frameConsumer = MinecraftVulkanFrameConsumer.open(renderer);
            LOGGER.info("Opened RTRendererAPI backend for Minecraft 26.2");
        }
        return renderer;
    }

    private long nextSceneRevision() {
        return timeline.nextSceneRevision();
    }

    private void discardSectionPublicationState() {
        pendingSectionUpdates.clear();
        residentSections.clear();
        resourceIds.clear();
    }

    private static AffineTransform sectionTransform(long sectionNode) {
        SectionPos section = SectionPos.of(sectionNode);
        return new AffineTransform(new float[]{
                1.0F, 0.0F, 0.0F, section.minBlockX(),
                0.0F, 1.0F, 0.0F, section.minBlockY(),
                0.0F, 0.0F, 1.0F, section.minBlockZ()
        });
    }

    private static void publishSectionMetadata(SectionTaskDispatcher.BuiltSection built) {
        if (built.renderSection().getSectionNode() != built.sectionNode()) {
            throw new IllegalStateException("completed section target was reused before publication");
        }
        SectionMesh oldMesh = ((SectionRenderSectionAccessor) (Object) built.renderSection())
                .mcvulkanrt$setSectionMesh(built.sectionMesh());
        oldMesh.close();
    }

    private void requireOwnerThread() {
        if (Thread.currentThread() != ownerThread) {
            throw new IllegalStateException(
                    "MCVulkanRT main-thread operation ran on " + Thread.currentThread().getName()
            );
        }
    }

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("MCVulkanRT renderer host is closed");
        }
    }
}

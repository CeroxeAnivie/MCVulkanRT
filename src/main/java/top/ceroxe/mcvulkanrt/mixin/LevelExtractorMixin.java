package top.ceroxe.mcvulkanrt.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.SectionUpdateRenderState;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;
import top.ceroxe.mcvulkanrt.bridge.CompactSectionRenderRegion;
import top.ceroxe.mcvulkanrt.bridge.RtEntityCoverageCausalityRecorder;
import top.ceroxe.mcvulkanrt.bridge.RtStableEntitySubmission;
import top.ceroxe.mcvulkanrt.bridge.VanillaSkyRenderStateExtractor;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Set;

@Mixin(value = LevelExtractor.class, remap = false)
public abstract class LevelExtractorMixin {
    /*
     * A RenderSectionRegion clones Minecraft's palette containers.  Treating a
     * camera turn as authority to clone every missing RT source in one render
     * frame caused multi-gigabyte allocation bursts and stop-the-world GCs.
     * This is a persistent, primitive-keyed ingress queue: the worker receives
     * the same immutable vanilla region, but admission is bounded exactly like
     * UE's primitive gather/build budget.
     */
    @Unique
    private static final int MCVULKANRT_MAX_RAY_COVERAGE_ADMISSIONS_PER_FRAME = 32;

    @Unique
    private final Long2ObjectLinkedOpenHashMap<SectionKey> mcvulkanrt$pendingRayCoverageSections =
            new Long2ObjectLinkedOpenHashMap<>();

    @Unique
    private final LongOpenHashSet mcvulkanrt$alreadyScheduledSectionNodes = new LongOpenHashSet();

    @Shadow
    private ClientLevel level;

    @Shadow
    @Final
    private LevelRenderState levelRenderState;

    @Shadow
    @Final
    private LevelRenderer levelRenderer;

    @Shadow
    private SectionUpdateTracker sectionUpdateTracker;

    @Inject(
            method = "extract(Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/Camera;F)V",
            at = @At("HEAD"),
            remap = false
    )
    private void mcvulkanrt$beginDynamicFrameCollection(
            DeltaTracker deltaTracker,
            Camera camera,
            float deltaPartialTick,
            CallbackInfo callbackInfo
    ) {
        /*
         * Entity and particle render states are produced during extraction, not
         * during LevelRenderer submission. Opening the frame here matches
         * vanilla ownership and prevents the later renderer hook from clearing
         * already-captured dynamic facts.
         */
        RenderObservationHooks.dynamicFrameCollectionStart();
    }

    @Inject(
            method = "extract(Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/Camera;F)V",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$fillSkyRenderStateForRtReplacement(
            DeltaTracker deltaTracker,
            Camera camera,
            float deltaPartialTick,
            CallbackInfo callbackInfo
    ) {
        /*
         * RT replacement can cancel LevelRenderer before the vanilla SkyRenderer
         * is ever constructed. LevelExtractor then skips sky extraction forever,
         * even though all facts needed by RT are CPU environment attributes.
         */
        VanillaSkyRenderStateExtractor.fillMissingSkyState(
                level,
                deltaPartialTick,
                camera,
                levelRenderState.skyRenderState
        );
        for (SectionUpdateRenderState update : levelRenderState.sectionUpdateRenderStates) {
            RenderObservationHooks.ImmutableSourceAdmission admission =
                    RenderObservationHooks.levelExtractorSectionUpdateSource(
                            update.sectionNode(),
                            update.region(),
                            update.playerChanged()
                    );
            if (admission.retryRequired() && sectionUpdateTracker != null) {
                sectionUpdateTracker.setDirty(
                        net.minecraft.core.SectionPos.x(update.sectionNode()),
                        net.minecraft.core.SectionPos.y(update.sectionNode()),
                        net.minecraft.core.SectionPos.z(update.sectionNode()),
                        update.playerChanged()
                );
            }
        }
        RtStableEntitySubmission.submitFrustumExcludedEntities(
                level,
                levelRenderer,
                camera,
                camera.getCullFrustum(),
                deltaTracker,
                levelRenderState
        );
    }

    /**
     * Extends Minecraft's immutable-region production to the RT ray-coverage
     * contract.  Vanilla intentionally iterates only its occlusion-visible
     * sections; merely calling SectionUpdateTracker#setDirty for a resident
     * but occluded section therefore never creates a RenderSectionRegion and
     * leaves a permanent RT hole.  Create the region here, in the same
     * LevelExtractor frame and with the same dirty/neighbor guards that
     * vanilla uses, before the RT bridge consumes it asynchronously.
     */
    @Inject(
            method = "extract(Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/Camera;F)V",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$appendRayCoverageSectionSources(
            DeltaTracker deltaTracker,
            Camera camera,
            float deltaPartialTick,
            CallbackInfo callbackInfo
    ) {
        if (sectionUpdateTracker == null || level == null) {
            return;
        }
        Set<SectionKey> target = RenderObservationHooks.immutableSourceTargetSectionKeys();
        if (target.isEmpty()) {
            return;
        }
        ViewArea viewArea = levelRenderer.viewArea();
        if (viewArea == null) {
            return;
        }

        LongOpenHashSet alreadyScheduled = mcvulkanrt$alreadyScheduledSectionNodes;
        alreadyScheduled.clear();
        for (SectionUpdateRenderState update : levelRenderState.sectionUpdateRenderStates) {
            alreadyScheduled.add(update.sectionNode());
        }

        for (SectionKey key : target) {
            long node = net.minecraft.core.SectionPos.asLong(key.x(), key.y(), key.z());
            mcvulkanrt$pendingRayCoverageSections.putIfAbsent(node, key);
        }
        int admitted = 0;
        while (admitted < MCVULKANRT_MAX_RAY_COVERAGE_ADMISSIONS_PER_FRAME
                && !mcvulkanrt$pendingRayCoverageSections.isEmpty()) {
            long node = mcvulkanrt$pendingRayCoverageSections.firstLongKey();
            SectionKey key = mcvulkanrt$pendingRayCoverageSections.removeFirst();
            if (!target.contains(key) || !alreadyScheduled.add(node)) {
                continue;
            }
            SectionUpdateTracker.SectionDirtyState dirtyState = sectionUpdateTracker.getDirtyState(node);
            if (dirtyState == null || !dirtyState.isDirty()) {
                continue;
            }
            SectionRenderDispatcher.RenderSection section = viewArea.getRenderSectionAt(
                    new BlockPos(key.x() << 4, key.y() << 4, key.z() << 4)
            );
            if (section == null
                    || section.getSectionMesh() == CompiledSectionMesh.UNCOMPILED
                    && !sectionUpdateTracker.hasAllNeighbors(level, node)) {
                continue;
            }
            CompactSectionRenderRegion region = CompactSectionRenderRegion.capture(level, key);
            admitted++;
            // This is an RT-only coverage source and admission transfers the
            // dirty ticket into the immutable worker generation. Leaving the
            // Minecraft bit set would make a later camera turn build a second
            // 3x3x3 vanilla region for the same fact. A real later block edit
            // creates a new dirty ticket and therefore a new compact generation.
            RenderObservationHooks.ImmutableSourceAdmission admission =
                    RenderObservationHooks.levelExtractorSectionUpdateSource(
                            node,
                            region,
                            dirtyState.isDirtyFromPlayer()
                    );
            if (!admission.retryRequired()) {
                dirtyState.setNotDirty();
            } else {
                /* Preserve retry ownership without moving a later section ahead of it. */
                mcvulkanrt$pendingRayCoverageSections.put(node, key);
            }
        }
    }

    @Inject(
            method = "extract(Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/Camera;F)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/SectionUpdateTracker;repositionCamera(Lnet/minecraft/core/SectionPos;)V",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void mcvulkanrt$requestMissingRtSources(
            DeltaTracker deltaTracker,
            Camera camera,
            float deltaPartialTick,
            CallbackInfo callbackInfo
    ) {
        /*
         * Source recovery must run before vanilla scans visible sections for dirty work.  The old
         * anchor was getDirtyState() inside that scan, which made RT recovery conditional on the
         * scan already having an element.  Once movement reached an empty/temporarily unpublished
         * vanilla visible set, no request could call setDirty(), so successor geometry only retired
         * and never entered.  Camera reposition is the unconditional, once-per-extraction boundary
         * with a live tracker; running immediately after it also guarantees the dirty coordinates
         * are interpreted against the current camera window.
         */
        RenderObservationHooks.requestVisibleSectionsForImmutableSource(sectionUpdateTracker);
    }

    @Inject(
            method = "extractVisibleEntities(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/culling/Frustum;Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V",
            at = @At("HEAD"),
            remap = false
    )
    private void mcvulkanrt$recordEntityCoverageCausality(
            Camera camera,
            Frustum frustum,
            DeltaTracker deltaTracker,
            LevelRenderState output,
            CallbackInfo callbackInfo
    ) {
        RtEntityCoverageCausalityRecorder.observe(
                level.entitiesForRendering(),
                camera,
                frustum,
                levelRenderer,
                level
        );
    }

    @Inject(
            method = "applyFrustum(Lnet/minecraft/client/renderer/culling/Frustum;)V",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$publishCompletedVisibleSectionView(Frustum frustum, CallbackInfo callbackInfo) {
        RenderObservationHooks.frustumVisibleSectionsPublished(levelRenderer.visibleSections());
    }
}

package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.SectionUpdateRenderState;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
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
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;
import top.ceroxe.mcvulkanrt.bridge.RtEntityCoverageCausalityRecorder;
import top.ceroxe.mcvulkanrt.bridge.RtStableEntitySubmission;
import top.ceroxe.mcvulkanrt.bridge.VanillaSkyRenderStateExtractor;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.HashSet;
import java.util.Set;

@Mixin(value = LevelExtractor.class, remap = false)
public abstract class LevelExtractorMixin {
    @Unique
    private RenderRegionCache mcvulkanrt$frameRegionCache;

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
        /* Never retain immutable section copies beyond their extraction frame. */
        mcvulkanrt$frameRegionCache = null;
        /*
         * Entity and particle render states are produced during extraction, not
         * during LevelRenderer submission. Opening the frame here matches
         * vanilla ownership and prevents the later renderer hook from clearing
         * already-captured dynamic facts.
         */
        RenderObservationHooks.dynamicFrameCollectionStart();
    }

    @Redirect(
            method = "extract(Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/Camera;F)V",
            at = @At(
                    value = "NEW",
                    target = "()Lnet/minecraft/client/renderer/chunk/RenderRegionCache;"
            ),
            remap = false
    )
    private RenderRegionCache mcvulkanrt$captureFrameRegionCache() {
        /*
         * Vanilla and RT both need immutable SectionCopy neighborhoods in this
         * extraction frame. Sharing the cache preserves vanilla snapshot
         * semantics while ensuring overlapping visible/ray-coverage regions
         * copy each LevelChunkSection only once.
         */
        RenderRegionCache cache = new RenderRegionCache();
        mcvulkanrt$frameRegionCache = cache;
        return cache;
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
        RenderRegionCache cache = mcvulkanrt$frameRegionCache;
        mcvulkanrt$frameRegionCache = null;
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

        Set<Long> alreadyScheduled = new HashSet<>(levelRenderState.sectionUpdateRenderStates.size());
        for (SectionUpdateRenderState update : levelRenderState.sectionUpdateRenderStates) {
            alreadyScheduled.add(update.sectionNode());
        }

        if (cache == null) {
            /* Defensive fallback for a future vanilla branch that skips its cache. */
            cache = new RenderRegionCache();
        }
        for (SectionKey key : target) {
            long node = net.minecraft.core.SectionPos.asLong(key.x(), key.y(), key.z());
            if (!alreadyScheduled.add(node)) {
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
            RenderSectionRegion region = cache.createRegion(level, node);
            levelRenderState.sectionUpdateRenderStates.add(
                    new SectionUpdateRenderState(node, dirtyState.isDirtyFromPlayer(), region)
            );
            // The ordinary RETURN hook may already have iterated the vanilla
            // visible update list, so publish this appended immutable source
            // immediately instead of waiting an extra extraction frame.
            RenderObservationHooks.ImmutableSourceAdmission admission =
                    RenderObservationHooks.levelExtractorSectionUpdateSource(
                            node,
                            region,
                            dirtyState.isDirtyFromPlayer()
                    );
            if (!admission.retryRequired()) {
                dirtyState.setNotDirty();
            }
        }
    }

    @Inject(
            method = "extract(Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/Camera;F)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/SectionUpdateTracker;getDirtyState(J)Lnet/minecraft/client/SectionUpdateTracker$SectionDirtyState;",
                    shift = At.Shift.BEFORE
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
         * LevelExtractor creates immutable RenderSectionRegion instances only
         * for dirty sections. Once RT owns the raster frame, skipping its
         * compile scheduler must not turn a missing RT source into a permanent
         * hole after a turn or stream update.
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

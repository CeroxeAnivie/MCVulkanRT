package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.util.profiling.Profiler;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverTimeline;

/**
 * Captures RT model facts for nearby entities suppressed only by Minecraft's
 * raster frustum.
 *
 * <p>Vanilla's {@code LevelExtractor} owns the authoritative entity registry,
 * distance rule, section-readiness rule, animation extraction, and model
 * submit path. Its frustum is deliberately not part of RT scene ownership:
 * with a stationary camera a turn changes that list despite unchanged entity
 * lifetime. This bridge keeps every vanilla admission rule except that view
 * cull, then submits the missing states into the same stateless RT collector
 * used by the active world tail. This matters beyond model capture:
 * {@code EntityRenderDispatcher.submit()} appends flame and shadow nodes after
 * {@code EntityRenderer.submit()} returns. Passing a disposable
 * {@code SubmitNodeStorage} therefore still constructs a full raster feature
 * phase graph for each frustum-excluded entity. The RT collector accepts model
 * facts and discards unsupported feature nodes at their source, so no vanilla
 * phase or model state survives this method.</p>
 */
public final class RtStableEntitySubmission {
    private static final PoseStack SUBMIT_POSE_STACK = new PoseStack();
    private static long smokeWindowStartNanos;
    private static long smokeCandidates;
    private static long smokeFrustumOnlyCandidates;
    private static long smokeSubmitted;
    private static long smokeNanos;

    private RtStableEntitySubmission() {
    }

    public static void submitFrustumExcludedEntities(
            ClientLevel level,
            LevelRenderer levelRenderer,
            Camera camera,
            Frustum frustum,
            DeltaTracker deltaTracker,
            LevelRenderState levelRenderState
    ) {
        if (!RenderObservationHooks.capturesDynamicWorldFacts()) {
            return;
        }
        long started = System.nanoTime();
        EntityRenderDispatcher dispatcher = levelRenderer.entityRenderDispatcher();
        CameraRenderState cameraState = levelRenderState.cameraRenderState;
        double cameraX = camera.position().x();
        double cameraY = camera.position().y();
        double cameraZ = camera.position().z();
        LocalPlayer player = Minecraft.getInstance().player;
        int submitted = 0;
        try {
            for (Entity entity : level.entitiesForRendering()) {
                if (excludedByVanillaViewRules(entity, camera)
                        || !withinStableRtCoverage(entity, level, levelRenderer, player, cameraX, cameraY, cameraZ)) {
                    continue;
                }
                smokeCandidates++;
                if (visibleToVanillaRaster(entity, dispatcher, frustum, level, levelRenderer, player, cameraX, cameraY, cameraZ)) {
                    continue;
                }
                smokeFrustumOnlyCandidates++;
                if (entity.tickCount == 0) {
                    entity.xOld = entity.getX();
                    entity.yOld = entity.getY();
                    entity.zOld = entity.getZ();
                }
                float partialTick = deltaTracker.getGameTimeDeltaPartialTick(
                        !level.tickRateManager().isEntityFrozen(entity)
                );
                EntityRenderState state = dispatcher.extractEntity(entity, partialTick);
                dispatcher.submit(
                        state,
                        cameraState,
                        state.x - cameraX,
                        state.y - cameraY,
                        state.z - cameraZ,
                        SUBMIT_POSE_STACK,
                        RtModelCaptureSubmitCollector.INSTANCE
                );
                submitted++;
                smokeSubmitted++;
            }
        } finally {
            if (!SUBMIT_POSE_STACK.isEmpty()) {
                throw new IllegalStateException("stable RT entity submission leaked a PoseStack frame");
            }
            smokeNanos += System.nanoTime() - started;
            maybeLogSmokeWindow();
        }
        if (submitted == 0) {
            // A zero submit is normal when the camera frustum already contains every stable candidate.
            return;
        }
    }

    private static boolean withinStableRtCoverage(
            Entity entity,
            ClientLevel level,
            LevelRenderer levelRenderer,
            LocalPlayer player,
            double cameraX,
            double cameraY,
            double cameraZ
    ) {
        boolean passengerOfPlayer = player != null && entity.hasIndirectPassenger(player);
        if (!entity.shouldRender(cameraX, cameraY, cameraZ) && !passengerOfPlayer) {
            return false;
        }
        BlockPos blockPos = entity.blockPosition();
        return level.isOutsideBuildHeight(blockPos.getY())
                || RenderObservationHooks.dynamicEntityTerrainReady(
                        blockPos.getX() >> 4,
                        blockPos.getZ() >> 4,
                        levelRenderer.isSectionCompiledAndVisible(blockPos)
                );
    }

    private static boolean visibleToVanillaRaster(
            Entity entity,
            EntityRenderDispatcher dispatcher,
            Frustum frustum,
            ClientLevel level,
            LevelRenderer levelRenderer,
            LocalPlayer player,
            double cameraX,
            double cameraY,
            double cameraZ
    ) {
        boolean rendererVisible = dispatcher.shouldRender(entity, frustum, cameraX, cameraY, cameraZ)
                || player != null && entity.hasIndirectPassenger(player);
        if (!rendererVisible) {
            return false;
        }
        BlockPos blockPos = entity.blockPosition();
        return level.isOutsideBuildHeight(blockPos.getY())
                || levelRenderer.isSectionCompiledAndVisible(blockPos);
    }

    private static boolean excludedByVanillaViewRules(Entity entity, Camera camera) {
        Entity cameraEntity = camera.entity();
        if (entity == cameraEntity
                && !camera.isDetached()
                && (!(cameraEntity instanceof LivingEntity living) || !living.isSleeping())) {
            return true;
        }
        return entity instanceof LocalPlayer && cameraEntity != entity;
    }

    private static void maybeLogSmokeWindow() {
        long now = System.nanoTime();
        if (smokeWindowStartNanos == 0L) {
            smokeWindowStartNanos = now;
            return;
        }
        if (now - smokeWindowStartNanos < 1_000_000_000L) {
            return;
        }
        RtTakeoverTimeline.logSmokeAggregate(
                "stableEntitySubmission",
                "windowMs=" + (now - smokeWindowStartNanos) / 1_000_000L
                        + ", candidates=" + smokeCandidates
                        + ", frustumOnlyCandidates=" + smokeFrustumOnlyCandidates
                        + ", submitted=" + smokeSubmitted
                        + ", micros=" + smokeNanos / 1_000L
        );
        smokeWindowStartNanos = now;
        smokeCandidates = 0L;
        smokeFrustumOnlyCandidates = 0L;
        smokeSubmitted = 0L;
        smokeNanos = 0L;
    }
}

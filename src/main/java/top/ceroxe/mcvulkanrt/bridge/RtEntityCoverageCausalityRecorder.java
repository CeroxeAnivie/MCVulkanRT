package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverTimeline;

import java.util.HashSet;
import java.util.Set;

/**
 * Bounded smoke-only evidence recorder for the difference between Minecraft's
 * client entity registry and its raster frustum extraction set.
 *
 * <p>The RT scene must use entity lifetime and distance admission, not a view
 * cull list. This recorder establishes those facts directly at vanilla's
 * {@code LevelExtractor.extractVisibleEntities} boundary before a persistent
 * RT entity policy replaces the current frame-local handoff.</p>
 */
public final class RtEntityCoverageCausalityRecorder {
    private static final long WINDOW_NANOS = 1_000_000_000L;

    private static long nextSampleNanos;
    private static Set<Integer> previousStableCandidateIds = Set.of();

    private RtEntityCoverageCausalityRecorder() {
    }

    public static void observe(
            Iterable<Entity> entities,
            Camera camera,
            Frustum frustum,
            LevelRenderer levelRenderer,
            ClientLevel level
    ) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        long now = System.nanoTime();
        if (now < nextSampleNanos) {
            return;
        }
        nextSampleNanos = saturatedAdd(now, WINDOW_NANOS);

        EntityRenderDispatcher dispatcher = levelRenderer.entityRenderDispatcher();
        double cameraX = camera.position().x();
        double cameraY = camera.position().y();
        double cameraZ = camera.position().z();
        int registered = 0;
        int excludedVanillaView = 0;
        int distanceEligible = 0;
        int frustumEligible = 0;
        int sectionReady = 0;
        int stableRtCandidates = 0;
        int vanillaCandidates = 0;
        Set<Integer> stableIds = new HashSet<>();

        for (Entity entity : entities) {
            registered++;
            if (excludedByVanillaViewRules(entity, camera)) {
                excludedVanillaView++;
                continue;
            }
            if (!entity.shouldRender(cameraX, cameraY, cameraZ)) {
                continue;
            }
            distanceEligible++;
            BlockPos blockPos = entity.blockPosition();
            boolean ready = level.isOutsideBuildHeight(blockPos.getY())
                    || levelRenderer.isSectionCompiledAndVisible(blockPos);
            if (!ready) {
                continue;
            }
            sectionReady++;
            stableRtCandidates++;
            stableIds.add(entity.getId());
            if (dispatcher.shouldRender(entity, frustum, cameraX, cameraY, cameraZ)) {
                frustumEligible++;
                vanillaCandidates++;
            }
        }

        int added = differenceCount(stableIds, previousStableCandidateIds);
        int removed = differenceCount(previousStableCandidateIds, stableIds);
        previousStableCandidateIds = Set.copyOf(stableIds);
        RtTakeoverTimeline.logSmokeAggregate(
                "entityCoverageCausality",
                "registered=" + registered
                        + ", excludedVanillaView=" + excludedVanillaView
                        + ", distanceEligible=" + distanceEligible
                        + ", sectionReady=" + sectionReady
                        + ", stableRtCandidates=" + stableRtCandidates
                        + ", frustumEligible=" + frustumEligible
                        + ", vanillaCandidates=" + vanillaCandidates
                        + ", frustumOnlyExcluded=" + (stableRtCandidates - vanillaCandidates)
                        + ", stableIdDelta={added=" + added + ",removed=" + removed + '}'
        );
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

    private static int differenceCount(Set<Integer> left, Set<Integer> right) {
        int count = 0;
        for (int value : left) {
            if (!right.contains(value)) {
                count++;
            }
        }
        return count;
    }

    private static long saturatedAdd(long value, long increment) {
        return value > Long.MAX_VALUE - increment ? Long.MAX_VALUE : value + increment;
    }
}

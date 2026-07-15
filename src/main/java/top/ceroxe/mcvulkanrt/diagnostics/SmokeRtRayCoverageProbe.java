package top.ceroxe.mcvulkanrt.diagnostics;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.CameraRayMath;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtFrameSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.LinkedHashMap;
import java.util.Map;

/** Smoke-only CPU-side camera-ray ledger. GPU output is deliberately never modified. */
public final class SmokeRtRayCoverageProbe {
    public static final String ENABLED_PROPERTY = "mcvulkanrt.smoke.rayCoverageProbe.enabled";
    private static final String INTERVAL_PROPERTY = "mcvulkanrt.smoke.rayCoverageProbe.interval";
    private static final int DEFAULT_INTERVAL = 180;
    private static final int MAX_FRAME_HISTORY = 768;
    private static final float[] SAMPLE_X = {0.16F, 0.38F, 0.50F, 0.62F, 0.84F};
    private static final float[] SAMPLE_Y = {0.24F, 0.50F, 0.76F};
    private static final Map<Long, RendererFrameState> FRAME_HISTORY = new LinkedHashMap<>();
    private static long lastLoggedSnapshotSequence = -1L;

    private SmokeRtRayCoverageProbe() {
    }

    public static void recordFrameState(RendererFrameState frameState) {
        if (!enabled() || frameState == null || !frameState.valid()) return;
        synchronized (FRAME_HISTORY) {
            FRAME_HISTORY.put(frameState.sequence(), frameState);
            while (FRAME_HISTORY.size() > MAX_FRAME_HISTORY) {
                FRAME_HISTORY.remove(FRAME_HISTORY.keySet().iterator().next());
            }
        }
    }

    public static void afterRenderFrame(Minecraft minecraft) {
        if (!enabled() || minecraft == null || minecraft.level == null) return;
        RtFrameSnapshot snapshot = MCVulkanRT.renderer().rtCore().latestFrameSnapshot();
        if (snapshot == null || snapshot.frameStateSequence() == lastLoggedSnapshotSequence
                || snapshot.frameStateSequence() % positiveInterval() != 0L) return;
        RendererFrameState state;
        synchronized (FRAME_HISTORY) {
            state = FRAME_HISTORY.get(snapshot.frameStateSequence());
        }
        if (state == null) return;
        lastLoggedSnapshotSequence = snapshot.frameStateSequence();
        emitComparison(minecraft, state, snapshot);
    }

    private static void emitComparison(Minecraft minecraft, RendererFrameState state, RtFrameSnapshot snapshot) {
        byte[] pixels = snapshot.copyRgba8();
        CameraRayMath.RayScale scale = CameraRayMath.rayScale(state, snapshot.width(), snapshot.height());
        int minecraftHits = 0;
        int rtHits = 0;
        int mismatches = 0;
        StringBuilder samples = new StringBuilder();
        for (float sampleY : SAMPLE_Y) for (float sampleX : SAMPLE_X) {
            int x = Math.min(snapshot.width() - 1, Math.max(0, (int) (sampleX * snapshot.width())));
            int y = Math.min(snapshot.height() - 1, Math.max(0, (int) (sampleY * snapshot.height())));
            CameraRayMath.RayDirection direction = CameraRayMath.screenRay(
                    state,
                    ((x + 0.5F) / snapshot.width()) * 2.0F - 1.0F,
                    1.0F - ((y + 0.5F) / snapshot.height()) * 2.0F,
                    scale
            );
            Vec3 start = new Vec3(state.cameraX(), state.cameraY(), state.cameraZ());
            BlockHitResult minecraftHit = minecraft.level.clip(new ClipContext(
                    start,
                    start.add(direction.x() * 1024.0D, direction.y() * 1024.0D, direction.z() * 1024.0D),
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, minecraft.getCameraEntity()
            ));
            boolean minecraftBlockHit = minecraftHit.getType() == HitResult.Type.BLOCK;
            /* RT hit/miss is not encoded in the presentation image: changing its
               alpha invalidates Minecraft's same-device compositor contract. */
            boolean rtHit = true;
            minecraftHits += minecraftBlockHit ? 1 : 0;
            rtHits += rtHit ? 1 : 0;
            mismatches += minecraftBlockHit == rtHit ? 0 : 1;
            if (!samples.isEmpty()) samples.append(';');
            samples.append(x).append(',').append(y).append("=mc:")
                    .append(minecraftBlockHit ? sectionKey(minecraftHit.getBlockPos()) : "miss")
                    .append(",rt:unavailable")
                    .append(",rgba=0x").append(Integer.toHexString(RtFrameSnapshot.pixel(pixels, snapshot.width(), x, y)));
        }
        int total = SAMPLE_X.length * SAMPLE_Y.length;
        MCVulkanRT.LOGGER.warn(
                "rt smoke ray coverage: frame={}, extent={}x{}, mcHits={}/{}, rtHits={}/{}, mismatches={}, {}, samples=[{}]",
                snapshot.frameStateSequence(), snapshot.width(), snapshot.height(), minecraftHits, total,
                rtHits, total, mismatches, scale.asLogFragment(), samples
        );
    }

    private static SectionKey sectionKey(BlockPos position) {
        return new SectionKey(SectionPos.blockToSectionCoord(position.getX()),
                SectionPos.blockToSectionCoord(position.getY()), SectionPos.blockToSectionCoord(position.getZ()));
    }

    private static boolean enabled() {
        return Boolean.getBoolean(ENABLED_PROPERTY);
    }

    private static int positiveInterval() {
        try {
            int value = Integer.parseInt(System.getProperty(INTERVAL_PROPERTY, Integer.toString(DEFAULT_INTERVAL)));
            return value > 0 ? value : DEFAULT_INTERVAL;
        } catch (NumberFormatException ignored) {
            return DEFAULT_INTERVAL;
        }
    }
}

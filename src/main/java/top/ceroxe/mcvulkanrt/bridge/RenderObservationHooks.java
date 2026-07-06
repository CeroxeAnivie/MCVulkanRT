package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.core.BlockPos;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.RendererTelemetry;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Mixin 到 renderer core 的窄桥。
 *
 * <p>所有异常都在这里吞掉并限流记录。观测层绝不能因为我们的诊断逻辑让 Minecraft
 * 原渲染路径崩溃；真正要失败的只应该是未来显式启用的 Vulkan RT backend。</p>
 */
public final class RenderObservationHooks {
    private static final long ERROR_LOG_INTERVAL = 64L;
    private static final AtomicLong hookErrors = new AtomicLong();
    private static final AtomicLong levelFrameStates = new AtomicLong();
    private static final ChunkSectionExtractor CHUNK_SECTION_EXTRACTOR = new ChunkSectionExtractor();

    private RenderObservationHooks() {
    }

    public static void frameStart(boolean tick) {
        invokeCore("frameStart", renderer -> renderer.onObservedFrameStart(tick));
    }

    public static void frameEnd() {
        invokeCore("frameEnd", renderer -> renderer.onObservedFrameEnd());
    }

    public static void gameLevelRenderStart() {
        invoke("gameLevelRenderStart", RendererTelemetry::onGameLevelRenderStart);
    }

    public static void gameLevelRenderEnd() {
        invoke("gameLevelRenderEnd", RendererTelemetry::onGameLevelRenderEnd);
    }

    public static void levelRendererStart(boolean renderBlockOutline, boolean renderBlockEntities) {
        invoke("levelRendererStart", telemetry -> telemetry.onLevelRendererStart(renderBlockOutline, renderBlockEntities));
    }

    public static void levelRendererFrameState(
            CameraRenderState cameraRenderState,
            Matrix4fc projectionMatrix,
            int targetWidth,
            int targetHeight,
            boolean renderBlockOutline,
            boolean renderBlockEntities
    ) {
        long sequence = levelFrameStates.incrementAndGet();
        if (cameraRenderState == null || projectionMatrix == null || targetWidth <= 0 || targetHeight <= 0) {
            invokeCore("levelRendererFrameState.unavailable", renderer ->
                    renderer.onObservedLevelFrameState(RendererFrameState.unavailable(sequence))
            );
            return;
        }

        Vec3 cameraPos = cameraRenderState.pos;
        if (cameraPos == null) {
            invokeCore("levelRendererFrameState.missingCamera", renderer ->
                    renderer.onObservedLevelFrameState(RendererFrameState.unavailable(sequence))
            );
            return;
        }

        RendererFrameState frameState = new RendererFrameState(
                sequence,
                true,
                targetWidth,
                targetHeight,
                cameraPos.x,
                cameraPos.y,
                cameraPos.z,
                cameraRenderState.xRot,
                cameraRenderState.yRot,
                projectionMatrix.m00(),
                projectionMatrix.m11(),
                projectionMatrix.m22(),
                projectionMatrix.m23(),
                projectionMatrix.m32(),
                projectionMatrix.m33(),
                renderBlockOutline,
                renderBlockEntities
        );
        invokeCore("levelRendererFrameState", renderer -> renderer.onObservedLevelFrameState(frameState));
    }

    public static void levelRendererEnd(RenderTarget mainRenderTarget) {
        invoke("levelRendererEnd", RendererTelemetry::onLevelRendererEnd);
        invokeCore("levelRendererPresentation", renderer -> renderer.onObservedLevelRendererEnd(mainRenderTarget));
    }

    public static boolean tryReplaceLevelRender(RenderTarget mainRenderTarget) {
        try {
            return MCVulkanRT.renderer().tryReplaceLevelRender(mainRenderTarget);
        } catch (RuntimeException | LinkageError throwable) {
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                MCVulkanRT.LOGGER.warn("observation hook failed: hook=levelRendererReplacement, failures={}", count, throwable);
            }
            return false;
        }
    }

    public static void sectionDirtyWithNeighbors(int sectionX, int sectionY, int sectionZ) {
        invoke("sectionDirtyWithNeighbors", telemetry -> telemetry.onSectionDirtyWithNeighbors(sectionX, sectionY, sectionZ));
    }

    public static void sectionRangeDirty(int sectionMinX, int sectionMinY, int sectionMinZ,
                                         int sectionMaxX, int sectionMaxY, int sectionMaxZ) {
        invoke("sectionRangeDirty", telemetry -> telemetry.onSectionRangeDirty(
                sectionMinX,
                sectionMinY,
                sectionMinZ,
                sectionMaxX,
                sectionMaxY,
                sectionMaxZ
        ));
    }

    public static void blockStateChanged(BlockPos pos, boolean changed) {
        if (pos == null) {
            return;
        }
        invoke("blockStateChanged", telemetry -> telemetry.onBlockMutation(pos.getX(), pos.getY(), pos.getZ(), changed));
    }

    public static void chunkPacketReplaced(ChunkPos pos) {
        if (pos == null) {
            return;
        }
        invoke("chunkPacketReplaced", telemetry -> telemetry.onChunkPacketReplacement(pos.x(), pos.z()));
    }

    public static void chunkPacketReplaced(LevelChunk chunk) {
        if (chunk == null) {
            return;
        }

        ChunkPos pos = chunk.getPos();
        chunkPacketReplaced(pos);
        invoke("chunkSnapshotReplaced", telemetry -> {
            ChunkSnapshot snapshot = CHUNK_SECTION_EXTRACTOR.extract(chunk);
            telemetry.onChunkSnapshotReplacement(snapshot);
        });
    }

    public static void chunkDropped(ChunkPos pos) {
        if (pos == null) {
            return;
        }
        invoke("chunkDropped", telemetry -> telemetry.onChunkUnload(pos.x(), pos.z()));
    }

    private static void invoke(String hookName, TelemetryCall call) {
        try {
            call.accept(MCVulkanRT.renderer().telemetry());
        } catch (RuntimeException | LinkageError throwable) {
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                MCVulkanRT.LOGGER.warn("observation hook failed: hook={}, failures={}", hookName, count, throwable);
            }
        }
    }

    private static void invokeCore(String hookName, CoreCall call) {
        try {
            call.accept(MCVulkanRT.renderer());
        } catch (RuntimeException | LinkageError throwable) {
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                MCVulkanRT.LOGGER.warn("observation hook failed: hook={}, failures={}", hookName, count, throwable);
            }
        }
    }

    @FunctionalInterface
    private interface TelemetryCall {
        void accept(RendererTelemetry telemetry);
    }

    @FunctionalInterface
    private interface CoreCall {
        void accept(top.ceroxe.mcvulkanrt.renderer.RendererCore renderer);
    }
}

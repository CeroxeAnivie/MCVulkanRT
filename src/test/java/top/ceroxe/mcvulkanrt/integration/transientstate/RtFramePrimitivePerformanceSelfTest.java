package top.ceroxe.mcvulkanrt.integration.transientstate;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.function.IntFunction;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.joml.Matrix4f;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSpriteDefinition;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetTestResources;

import static top.ceroxe.mcvulkanrt.integration.transientstate.RtFramePrimitiveTestFixtures.*;

/** Allocation, tail-latency and retained-owner gate for the mixed 0x31 compiler workload. */
public final class RtFramePrimitivePerformanceSelfTest {
    private static final long FRAME_MASK = RtTransientFramePrimitiveCompiler.KIND_MASK;
    private static final int WARMUP_FRAMES = 5_000;
    private static final int MEASURED_FRAMES = 20_000;
    private static final long MAX_ALLOCATED_BYTES_PER_FRAME = 4_608L;

    private RtFramePrimitivePerformanceSelfTest() {
    }

    public static void main(String[] args) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        RtAssetResourceGeneration resources = RtAssetTestResources.cubeWithTextureLogicalKeys(
                GENERATION, SPRITE_KEY_A, SHADOW_KEY, BREAKING_0
        );
        RtActorSpriteDefinition sprite = sprite(GENERATION, SPRITE_A);
        IntFunction<RtActorSpriteDefinition> sprites = id -> id == SPRITE_A ? sprite : null;
        RtTransientFrameOwner owner = mixedOwner();
        RtTransientGateSnapshot frame = owner.snapshot();
        RtTransientFramePrimitiveCompiler compiler = new RtTransientFramePrimitiveCompiler();

        for (int index = 0; index < WARMUP_FRAMES; index++) {
            compileAndSubmit(compiler, owner, frame, resources, sprites);
        }

        ThreadMXBean allocation = allocationBean();
        long threadId = Thread.currentThread().threadId();
        long allocatedBefore = allocation == null ? 0L
                : allocation.getThreadAllocatedBytes(threadId);
        long[] durations = new long[MEASURED_FRAMES];
        long started = System.nanoTime();
        for (int index = 0; index < MEASURED_FRAMES; index++) {
            long frameStarted = System.nanoTime();
            compileAndSubmit(compiler, owner, frame, resources, sprites);
            durations[index] = System.nanoTime() - frameStarted;
        }
        long elapsed = System.nanoTime() - started;
        long allocated = allocation == null ? 0L
                : allocation.getThreadAllocatedBytes(threadId) - allocatedBefore;
        Arrays.sort(durations);
        long p95 = durations[(MEASURED_FRAMES * 95 + 99) / 100 - 1];
        long secondMaximum = durations[MEASURED_FRAMES - 2];
        long maximum = durations[MEASURED_FRAMES - 1];
        long framesPerSecond = MEASURED_FRAMES * 1_000_000_000L / Math.max(1L, elapsed);
        long bytesPerFrame = allocation == null ? -1L : allocated / MEASURED_FRAMES;
        RtFramePrimitiveCompilerSnapshot snapshot = compiler.snapshot();

        System.out.printf(
                "G12_FRAME_PRIMITIVE_PERFORMANCE framesPerSecond=%d bytesPerFrame=%d "
                        + "p95Nanos=%d secondMaximumNanos=%d maximumNanos=%d "
                        + "activeMeshes=%d activeMeshBytes=%d movingMaterials=%d%n",
                framesPerSecond, bytesPerFrame, p95, secondMaximum, maximum,
                snapshot.activeMeshCount(), snapshot.activeMeshBytes(),
                snapshot.movingMaterialCount()
        );
        check(framesPerSecond >= 100_000L,
                "mixed frame-primitive throughput below gate: " + framesPerSecond);
        check(allocation == null || bytesPerFrame <= MAX_ALLOCATED_BYTES_PER_FRAME,
                "mixed frame-primitive allocation above gate: " + bytesPerFrame);
        check(p95 <= 25_000L,
                "mixed frame-primitive P95 above gate: " + p95);
        check(secondMaximum <= 5_000_000L,
                "mixed frame-primitive second maximum above gate: " + secondMaximum);
        check(maximum <= 25_000_000L,
                "mixed frame-primitive maximum above gate: " + maximum);
        check(snapshot.activeMeshCount() == 2
                        && snapshot.activeMeshBytes() > 0L
                        && snapshot.activeMeshBytes() <= snapshot.maximumActiveMeshBytes()
                        && snapshot.movingMaterialCount() == 1
                        && snapshot.submittedMovingHistoryCount() == 1
                        && snapshot.offeredHistoryCount() == 0
                        && !snapshot.prepared(),
                "mixed performance run retained invalid ownership: " + snapshot);
        owner.close();
        System.out.println("G12_FRAME_PRIMITIVE_PERFORMANCE_PASS");
    }

    private static RtTransientFrameOwner mixedOwner() {
        RtTransientFrameOwner owner = activeOwner();
        beginFrame(owner, GENERATION, 501L, 100.0D, 50.0D, -25.0D);
        owner.recordBlockBreaking(position(1, 2, 3), stoneStateId(), 0);
        owner.recordShadowPiece(
                new Matrix4f().translation(2.0F, 3.0F, 4.0F),
                2.0F, 0.0F, 0.0F, 0.0F,
                -1.0D, 0.125D, -1.0D, 1.0D, 1.0D, 1.0D, 0.5F
        );
        addMovingBlock(
                owner, position(8, 9, 10), position(11, 12, 13),
                new Matrix4f().translation(5.0F, 6.0F, 7.0F), SPRITE_A
        );
        owner.endFrame();
        return owner;
    }

    private static void compileAndSubmit(
            RtTransientFramePrimitiveCompiler compiler,
            RtTransientFrameOwner owner,
            RtTransientGateSnapshot frame,
            RtAssetResourceGeneration resources,
            IntFunction<RtActorSpriteDefinition> sprites
    ) {
        compiler.prepare(owner, frame, resources, sprites, FRAME_MASK);
        compiler.acceptPrepared(frame.environmentRevision());
        RtFramePrimitivePublication publication = compiler.publication(
                frame.environmentRevision()
        );
        check(publication != null, "performance publication was absent");
        compiler.submitted(publication.publicationId());
    }

    private static ThreadMXBean allocationBean() {
        java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        if (!(bean instanceof ThreadMXBean allocation)
                || !allocation.isThreadAllocatedMemorySupported()) return null;
        if (!allocation.isThreadAllocatedMemoryEnabled()) {
            allocation.setThreadAllocatedMemoryEnabled(true);
        }
        return allocation;
    }
}

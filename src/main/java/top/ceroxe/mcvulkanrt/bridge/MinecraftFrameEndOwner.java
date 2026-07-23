package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.MinecraftRenderFrameTiming;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

/**
 * Sole owner of the Minecraft render-thread frame-end transaction.
 *
 * <p>Terrain facts are drained before renderer publication, and the interactive mutation probe is
 * advanced only after the renderer has accepted the same frame sequence. Keeping this ordering in
 * one injectable owner prevents individual mixin hooks from publishing a partially flushed world.</p>
 */
final class MinecraftFrameEndOwner {
    private final BooleanSupplier bootstrapPending;
    private final Consumer<Boolean> compiledSourceFlush;
    private final Consumer<Boolean> foregroundChunkFlush;
    private final Consumer<Boolean> residentChunkFlush;
    private final Runnable sectionRefreshFlush;
    private final Runnable worldPublication;
    private final Runnable observedFrameEnd;
    private final LongSupplier acceptedFrameSequence;
    private final LongConsumer mutationProbe;

    MinecraftFrameEndOwner(
            BooleanSupplier bootstrapPending,
            Consumer<Boolean> compiledSourceFlush,
            Consumer<Boolean> foregroundChunkFlush,
            Consumer<Boolean> residentChunkFlush,
            Runnable sectionRefreshFlush,
            Runnable worldPublication,
            Runnable observedFrameEnd,
            LongSupplier acceptedFrameSequence,
            LongConsumer mutationProbe
    ) {
        this.bootstrapPending = Objects.requireNonNull(bootstrapPending, "bootstrapPending");
        this.compiledSourceFlush = Objects.requireNonNull(compiledSourceFlush, "compiledSourceFlush");
        this.foregroundChunkFlush = Objects.requireNonNull(foregroundChunkFlush, "foregroundChunkFlush");
        this.residentChunkFlush = Objects.requireNonNull(residentChunkFlush, "residentChunkFlush");
        this.sectionRefreshFlush = Objects.requireNonNull(sectionRefreshFlush, "sectionRefreshFlush");
        this.worldPublication = Objects.requireNonNull(worldPublication, "worldPublication");
        this.observedFrameEnd = Objects.requireNonNull(observedFrameEnd, "observedFrameEnd");
        this.acceptedFrameSequence = Objects.requireNonNull(acceptedFrameSequence, "acceptedFrameSequence");
        this.mutationProbe = Objects.requireNonNull(mutationProbe, "mutationProbe");
    }

    void execute() {
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.FRAME_END_FLUSH);
        try {
            boolean pending = bootstrapPending.getAsBoolean();
            compiledSourceFlush.accept(pending);
            foregroundChunkFlush.accept(pending);
            if (!pending) residentChunkFlush.accept(false);
            sectionRefreshFlush.run();
        } finally {
            MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.FRAME_END_FLUSH);
        }

        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.FRAME_END_RT_CORE);
        long publishNanos = 0L;
        long observedFrameEndNanos = 0L;
        long mutationProbeNanos = 0L;
        long frameSequence = -1L;
        try {
            long stageStartNanos = System.nanoTime();
            worldPublication.run();
            publishNanos = System.nanoTime() - stageStartNanos;

            stageStartNanos = System.nanoTime();
            observedFrameEnd.run();
            observedFrameEndNanos = System.nanoTime() - stageStartNanos;

            frameSequence = acceptedFrameSequence.getAsLong();
            if (frameSequence >= 0L) {
                stageStartNanos = System.nanoTime();
                mutationProbe.accept(frameSequence);
                mutationProbeNanos = System.nanoTime() - stageStartNanos;
            }
        } finally {
            FrameEndRtCoreFlightRecorder.record(
                    frameSequence,
                    publishNanos,
                    observedFrameEndNanos,
                    mutationProbeNanos
            );
            MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.FRAME_END_RT_CORE);
        }
    }
}

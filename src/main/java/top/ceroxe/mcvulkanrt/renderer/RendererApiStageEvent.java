package top.ceroxe.mcvulkanrt.renderer;

import java.util.Objects;
import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.Description;

/**
 * Bounded JFR evidence for the cooperative RendererAPI execution state machine.
 *
 * <p>The event deliberately contains only scalar frame facts. Captured draws, resource ids and
 * source bytes never enter JFR, so observability cannot retain the same large object graph that
 * caused the NMT/heap pressure observed in smoke runs.</p>
 */
@Name("top.ceroxe.mcvulkanrt.RendererApiStage")
@Label("RendererAPI stage")
@Description("One bounded cooperative RendererAPI execution stage")
@Category({"MCVulkanRT", "RendererAPI"})
final class RendererApiStageEvent extends Event {
    @Label("Stage")
    String stage;
    @Label("Outcome")
    String outcome;
    @Label("Detail")
    String detail;
    @Label("Frame sequence")
    long frameSequence;
    @Label("Draw count")
    int drawCount;
    @Label("Resource count")
    int resourceCount;
    @Label("Owned bytes")
    long ownedBytes;
    @Label("Queue depth")
    int queueDepth;

    static void commit(RendererApiExecutionWorker.Work work, String stage, String outcome,
            String detail, int queueDepth) {
        Objects.requireNonNull(work, "work");
        RendererApiStageEvent event = new RendererApiStageEvent();
        if (!event.isEnabled()) return;
        event.begin();
        event.stage = Objects.requireNonNull(stage, "stage");
        event.outcome = Objects.requireNonNull(outcome, "outcome");
        event.detail = detail == null ? "" : detail;
        event.frameSequence = work.frame().sequence();
        event.drawCount = work.frame().world().draws().size();
        event.resourceCount = work.frame().world().resources().size();
        event.ownedBytes = work.frame().ownership().ownedBytes();
        event.queueDepth = queueDepth;
        event.end();
        event.commit();
    }
}

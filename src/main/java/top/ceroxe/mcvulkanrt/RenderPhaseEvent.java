package top.ceroxe.mcvulkanrt;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.EventType;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import jdk.jfr.Threshold;

/** Bounded JFR diagnostics: only phases lasting at least one millisecond are recorded. */
@Name("mcvulkanrt.RenderPhase")
@Label("Minecraft RT phase")
@Category("MCVulkanRT")
@Threshold("1 ms")
@StackTrace(false)
public final class RenderPhaseEvent extends Event implements AutoCloseable {
    private static final EventType TYPE = EventType.getEventType(RenderPhaseEvent.class);
    public String operation;
    public long payloadBytes;
    public int selectedLights, indexedLights;
    public int meshUploads, meshReplacements, meshRemovals, newInstances, maskChanges, fadeOnlyChanges;
    public boolean incrementalScene;
    public int inputSections, removedSections;
    public int parkedSlotTargets, movedSlotMeshes, unchangedSlotMeshes, replacedSlotMeshes;
    public boolean sceneApplied;
    private RenderPhaseEvent(String operation) { this.operation = operation; begin(); }
    public static RenderPhaseEvent start(String operation) {
        return TYPE.isEnabled() ? new RenderPhaseEvent(operation) : null;
    }
    @Override public void close() { end(); commit(); }
}

package top.ceroxe.mcvulkanrt;

import jdk.jfr.Category;
import jdk.jfr.Event;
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
    public String operation;
    public long payloadBytes;
    public int selectedLights, indexedLights;
    public int meshUploads, meshReplacements, meshRemovals, newInstances, maskChanges, fadeOnlyChanges;
    public boolean incrementalScene;
    public int inputSections, removedSections;
    public boolean sceneApplied;
    public RenderPhaseEvent(String operation) { this.operation = operation; begin(); }
    @Override public void close() { end(); commit(); }
}

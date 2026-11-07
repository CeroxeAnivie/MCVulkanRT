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
    private transient final top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Scope cost;
    private transient final boolean recording;
    public String operation;
    public long payloadBytes;
    public int selectedLights, indexedLights;
    public int reasonMask;
    public int meshUploads, meshBaselineUpdates, meshReplacements, meshRemovals, newInstances, maskChanges, fadeOnlyChanges;
    public boolean sceneApplied;
    public RenderPhaseEvent(String operation) {
        this.operation = operation;
        var stage=switch(operation) {
            case "scene-sync" -> top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.SCENE_SYNC;
            case "medium-capture" -> top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.MEDIUM_CAPTURE;
            case "light-upload-build" -> top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.LIGHT_PACK;
            case "frame-admission" -> top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.ADMISSION;
            case "gpu-wait-interop", "gpu-wait-readback" -> top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.GPU_WAIT;
            case "gpu-copy-composite", "native-upload-composite" -> top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.COPY_COMPOSITE;
            default -> null;
        };
        cost=stage==null?null:top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(stage);
        recording=top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.deep();
        if(recording) begin();
    }
    @Override public void close() { if(recording) {end(); commit();top.ceroxe.mcvulkanrt.diagnostics.SceneChange.record(this);}if(cost!=null) cost.close(); }
}

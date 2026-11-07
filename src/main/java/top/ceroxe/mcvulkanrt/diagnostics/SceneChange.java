package top.ceroxe.mcvulkanrt.diagnostics;

import jdk.jfr.*;
import top.ceroxe.mcvulkanrt.RenderPhaseEvent;

/** Scene mutation provenance also records inexpensive changes below the old 1 ms JFR threshold. */
@Name("mcvulkanrt.SceneChange") @StackTrace(false)
public final class SceneChange extends Event {
    public String operation;
    public long payloadBytes;
    public int reasonMask,meshUploads,meshBaselineUpdates,meshReplacements,meshRemovals,newInstances,maskChanges,fadeOnlyChanges;
    public boolean sceneApplied;
    public static void record(RenderPhaseEvent phase) {
        if(!RenderCosts.deep()||!(phase.sceneApplied||phase.meshBaselineUpdates!=0||phase.payloadBytes!=0||phase.reasonMask!=0)) return;
        var e=new SceneChange();if(!e.isEnabled()) return;
        e.operation=phase.operation;e.payloadBytes=phase.payloadBytes;e.reasonMask=phase.reasonMask;
        e.meshUploads=phase.meshUploads;e.meshBaselineUpdates=phase.meshBaselineUpdates;e.meshReplacements=phase.meshReplacements;e.meshRemovals=phase.meshRemovals;
        e.newInstances=phase.newInstances;e.maskChanges=phase.maskChanges;e.fadeOnlyChanges=phase.fadeOnlyChanges;e.sceneApplied=phase.sceneApplied;e.commit();
    }
}

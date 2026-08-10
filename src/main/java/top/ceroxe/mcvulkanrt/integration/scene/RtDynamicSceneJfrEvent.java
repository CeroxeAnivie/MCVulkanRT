package top.ceroxe.mcvulkanrt.integration.scene;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/** Low-rate G3 evidence emitted only when JFR enables this event. */
@Name("top.ceroxe.mcvulkanrt.CaptureFirstDynamicScene")
@Label("MCVulkanRT Capture-First Dynamic Scene")
@Category("MCVulkanRT")
@StackTrace(false)
final class RtDynamicSceneJfrEvent extends Event {
    long frameSequence;
    long dynamicSceneRevision;
    long topologyRevision;
    long materialRevision;
    int instanceCount;
    int materialCount;
    int textureCount;
    long acceptedFrames;
    long rejectedFrames;
    long retiredInstances;
    long retiredMaterials;
    long retiredTextures;
    long compileNanos;
    String failureCode;
    boolean passed;

    static void emit(RtDynamicSceneDiagnostics diagnostics, long compileNanos, boolean passed) {
        RtDynamicSceneJfrEvent event = new RtDynamicSceneJfrEvent();
        if (!event.shouldCommit()) return;
        event.frameSequence = diagnostics.frameSequence();
        event.dynamicSceneRevision = diagnostics.dynamicSceneRevision();
        event.topologyRevision = diagnostics.topologyRevision();
        event.materialRevision = diagnostics.materialRevision();
        event.instanceCount = diagnostics.instanceCount();
        event.materialCount = diagnostics.materialCount();
        event.textureCount = diagnostics.textureCount();
        event.acceptedFrames = diagnostics.acceptedFrames();
        event.rejectedFrames = diagnostics.rejectedFrames();
        event.retiredInstances = diagnostics.retiredInstances();
        event.retiredMaterials = diagnostics.retiredMaterials();
        event.retiredTextures = diagnostics.retiredTextures();
        event.compileNanos = compileNanos;
        event.failureCode = diagnostics.lastFailure().name();
        event.passed = passed;
        event.commit();
    }
}

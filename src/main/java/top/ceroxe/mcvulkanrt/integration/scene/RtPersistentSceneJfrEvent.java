package top.ceroxe.mcvulkanrt.integration.scene;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/** Low-rate G2 scene compiler evidence; disabled unless the smoke JFR switch is enabled. */
@Name("top.ceroxe.mcvulkanrt.CaptureFirstPersistentScene")
@Label("MCVulkanRT Capture-First Persistent Scene")
@Category("MCVulkanRT")
@StackTrace(false)
final class RtPersistentSceneJfrEvent extends Event {
    long frameSequence;
    long sourceSceneRevision;
    long sceneRevision;
    int meshCount;
    int instanceCount;
    int materialCount;
    int textureCount;
    long residentBytes;
    long createdMeshes;
    long reusedMeshes;
    long replacedMeshes;
    long destroyedMeshes;
    long rejectedFrames;
    long trustedSectionReuses;
    long exactContentComparisons;
    long exactContentComparisonBytes;
    String failureCode;
    boolean passed;

    static void emit(RtPersistentSceneSnapshot snapshot, RtSceneCompilerDiagnostics diagnostics,
            boolean passed) {
        RtPersistentSceneJfrEvent event = new RtPersistentSceneJfrEvent();
        if (!event.shouldCommit()) return;
        event.frameSequence = snapshot == null ? -1L : snapshot.frameSequence();
        event.sourceSceneRevision = snapshot == null ? -1L : snapshot.sourceSceneRevision();
        event.sceneRevision = diagnostics.sceneRevision();
        event.meshCount = diagnostics.meshCount();
        event.instanceCount = diagnostics.instanceCount();
        event.materialCount = diagnostics.materialCount();
        event.textureCount = diagnostics.textureCount();
        event.residentBytes = diagnostics.residentBytes();
        event.createdMeshes = diagnostics.createdMeshes();
        event.reusedMeshes = diagnostics.reusedMeshes();
        event.replacedMeshes = diagnostics.replacedMeshes();
        event.destroyedMeshes = diagnostics.destroyedMeshes();
        event.rejectedFrames = diagnostics.rejectedFrames();
        event.trustedSectionReuses = diagnostics.trustedSectionReuses();
        event.exactContentComparisons = diagnostics.exactContentComparisons();
        event.exactContentComparisonBytes = diagnostics.exactContentComparisonBytes();
        event.failureCode = diagnostics.lastFailure().name();
        event.passed = passed;
        event.commit();
    }
}

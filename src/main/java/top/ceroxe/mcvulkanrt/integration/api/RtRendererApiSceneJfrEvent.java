package top.ceroxe.mcvulkanrt.integration.api;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicSceneSnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtPersistentSceneSnapshot;

/** Low-rate G4 translation evidence; provider/Vulkan execution is intentionally outside this gate. */
@Name("top.ceroxe.mcvulkanrt.CaptureFirstApiTranslation")
@Label("MCVulkanRT Capture-First API Translation")
@Category("MCVulkanRT")
@StackTrace(false)
final class RtRendererApiSceneJfrEvent extends Event {
    long sourceFrameSequence;
    long apiRevision;
    long dynamicPublicationRevision;
    int textureUpserts;
    int materialUpserts;
    int meshUpserts;
    int instanceUpserts;
    long decodedVertexBytes;
    long translateNanos;
    String failureCode;
    String detail;
    boolean passed;

    static void emit(
            RtPersistentSceneSnapshot persistent,
            RtDynamicSceneSnapshot dynamic,
            RtApiSceneTranslation result,
            long translateNanos
    ) {
        RtRendererApiSceneJfrEvent event = new RtRendererApiSceneJfrEvent();
        if (!event.shouldCommit()) return;
        event.sourceFrameSequence = persistent.frameSequence();
        event.apiRevision = result.passed() ? result.transaction().revision() : -1L;
        event.dynamicPublicationRevision = dynamic.dynamicSceneRevision();
        event.textureUpserts = result.textureUpserts();
        event.materialUpserts = result.materialUpserts();
        event.meshUpserts = result.meshUpserts();
        event.instanceUpserts = result.instanceUpserts();
        event.decodedVertexBytes = result.decodedVertexBytes();
        event.translateNanos = translateNanos;
        event.failureCode = result.failureCode().name();
        event.detail = result.detail();
        event.passed = result.passed();
        event.commit();
    }
}

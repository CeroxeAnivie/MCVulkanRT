package top.ceroxe.mcvulkanrt.bridge;

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAsset;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtBlendMode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Anchors the entity-owner and first-person fields required by smoke debugging. */
public final class VanillaCaptureFlightRecorderSelfTest {
    private static final Set<String> EVENT_NAMES = Set.of(
            "top.ceroxe.mcvulkanrt.VanillaOwnerFrame",
            "top.ceroxe.mcvulkanrt.VanillaOwnerLifecycle",
            "top.ceroxe.mcvulkanrt.VanillaOwnerModelInstance",
            "top.ceroxe.mcvulkanrt.FirstPersonCaptureSession",
            "top.ceroxe.mcvulkanrt.FirstPersonModelInstance"
    );

    private VanillaCaptureFlightRecorderSelfTest() {
    }

    public static void main(String[] arguments) throws Exception {
        System.setProperty("mcvulkanrt.takeoverFlightRecorder.enabled", "true");
        Path recordingPath = Files.createTempFile("mcvulkanrt-vanilla-capture-", ".jfr");
        try (Recording recording = new Recording()) {
            EVENT_NAMES.forEach(eventName -> recording.enable(eventName).withoutThreshold());
            recording.start();
            emitEvidence();
            recording.stop();
            recording.dump(recordingPath);
        }
        try {
            Map<String, RecordedEvent> events = RecordingFile.readAllEvents(recordingPath).stream()
                    .filter(event -> EVENT_NAMES.contains(event.getEventType().getName()))
                    .collect(Collectors.toMap(
                            event -> event.getEventType().getName(),
                            Function.identity()
                    ));
            require(events.keySet().equals(EVENT_NAMES), "capture event types diverged: " + events.keySet());

            RecordedEvent frame = events.get("top.ceroxe.mcvulkanrt.VanillaOwnerFrame");
            require(frame.getLong("frameEpoch") == 64L, "owner frame epoch was not preserved");
            require(frame.getLong("unopenedRegisteredOwners") == 1L,
                    "registered/opened ownership gap was not preserved");

            RecordedEvent lifecycle = events.get("top.ceroxe.mcvulkanrt.VanillaOwnerLifecycle");
            require(lifecycle.getString("ownerDebugName").equals("minecraft:pig"),
                    "pig owner identity was not preserved");
            require(lifecycle.getString("stage").equals("removed"),
                    "owner lifecycle stage was not preserved");

            RecordedEvent ownerInstance = events.get("top.ceroxe.mcvulkanrt.VanillaOwnerModelInstance");
            require(ownerInstance.getInt("visibilityMask") == 0x7F,
                    "world entity visibility mask was not preserved");
            require(ownerInstance.getLong("assetId") == 0x501L,
                    "world entity asset identity was not preserved");

            RecordedEvent firstPersonSession = events.get("top.ceroxe.mcvulkanrt.FirstPersonCaptureSession");
            require(firstPersonSession.getFloat("submitPrefixDeterminant") == 1.0F,
                    "first-person submit-prefix determinant was not preserved");
            require(firstPersonSession.getDouble("cameraX") == 10.0,
                    "first-person camera position was not preserved");

            RecordedEvent firstPersonInstance = events.get("top.ceroxe.mcvulkanrt.FirstPersonModelInstance");
            require(firstPersonInstance.getInt("visibilityMask") == 0x80,
                    "first-person overlay visibility mask was not preserved");
            require(firstPersonInstance.getInt("modelOrdinal") == 3
                            && firstPersonInstance.getInt("cubeOrdinal") == 9,
                    "first-person stable model/cube ordinals were not preserved");
        } finally {
            Files.deleteIfExists(recordingPath);
        }
        System.out.println("VanillaCaptureFlightRecorderSelfTest passed");
    }

    private static void emitEvidence() {
        VanillaCaptureSession.Owner pig = new VanillaCaptureSession.Owner(
                VanillaCaptureSession.OwnerKind.ENTITY,
                77L,
                DynamicRenderScene.PrimitiveKind.ENTITY,
                0x00F0_00F0,
                "minecraft:pig"
        );
        DynamicRenderScene.DynamicModelInstance worldInstance = instance(0x0100_004D_0003_0009L, false);
        DynamicRenderScene.DynamicModelInstance handInstance = instance(0x0700_0000_0003_0009L, true);

        VanillaCaptureFlightRecorder.ownerFrame(64L, 2L, 1L, 1L, 1L, 0L, 1, 1);
        VanillaCaptureFlightRecorder.ownerTransition(
                "removed", 64L, pig, true, 1, 0x11L, 0x12L, 1, 0x11L, 0x10L
        );
        VanillaCaptureFlightRecorder.ownerInstances(64L, pig, List.of(worldInstance));

        CameraRenderState camera = new CameraRenderState();
        camera.pos = new Vec3(10.0, 20.0, 30.0);
        camera.viewRotationMatrix = new Matrix4f();
        VanillaCaptureFlightRecorder.firstPersonSession(
                "committed", 64L, camera, new Matrix4f(), 1, 0, 0, 0
        );
        VanillaCaptureFlightRecorder.firstPersonInstance(64L, handInstance);
    }

    private static DynamicRenderScene.DynamicModelInstance instance(long id, boolean alwaysOnTop) {
        DynamicMeshAsset asset = new DynamicMeshAsset(
                0x501L,
                2L,
                new float[]{-0.5F, 0.0F, -0.5F, 0.5F, 0.0F, -0.5F, 0.5F, 0.0F, 0.5F, -0.5F, 0.0F, 0.5F},
                new int[]{0, 1, 2, 0, 2, 3},
                List.of(new DynamicMeshAsset.Face(2, true))
        );
        DynamicMeshInstance.FaceMaterial material = new DynamicMeshInstance.FaceMaterial(
                1, 0, 0, 0, 0, 0xFFFF_FFFF, false, false, RtBlendMode.OPAQUE,
                0, 0, 0, false, alwaysOnTop, DynamicMeshInstance.FaceMaterial.NO_OVERLAY_COORDS
        );
        return new DynamicRenderScene.DynamicModelInstance(
                id,
                DynamicRenderScene.PrimitiveKind.ENTITY,
                asset,
                DynamicMeshInstance.AffineTransform.identity(),
                List.of(material),
                0x00F0_00F0,
                alwaysOnTop ? "first-person" : "minecraft:pig"
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}

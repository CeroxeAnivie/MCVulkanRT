package top.ceroxe.mcvulkanrt.bridge;

import org.joml.Quaternionf;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;

import java.util.List;

public final class RenderObservationHooksSelfTest {
    private static final String MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY =
            "mcvulkanrt.bridge.maxChunkSnapshotsPerFrame";
    private static final String MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY =
            "mcvulkanrt.bridge.maxDirtySectionRefreshesPerFrame";

    private RenderObservationHooksSelfTest() {
    }

    public static void main(String[] args) {
        coalescesChunkReplacementByKey();
        discardsDroppedChunkReplacement();
        prioritizesCameraAdjacentChunksDuringDrain();
        periodicallyDrainsOldestChunkToAvoidStarvation();
        adaptsChunkDrainBudgetToRendererBacklog();
        drainsDirtySectionRefreshesUnderRendererBacklog();
        decodesMinecraftCameraOrientationHandedness();
        System.out.println("RenderObservationHooksSelfTest passed");
    }

    private static void coalescesChunkReplacementByKey() {
        RenderObservationHooks.PendingChunkReplacements<String> pending =
                new RenderObservationHooks.PendingChunkReplacements<>();
        ChunkKey key = new ChunkKey(4, 5);

        pending.enqueue(key, "old");
        pending.enqueue(key, "new");

        List<RenderObservationHooks.PendingChunk<String>> drained = pending.drain(8, RendererFrameState.unavailable());
        require(drained.size() == 1, "same chunk should be coalesced into one pending replacement");
        require(drained.get(0).key().equals(key), "drained chunk key should match replacement key");
        require(drained.get(0).value().equals("new"), "latest replacement payload should win");
        require(pending.pendingChunks() == 0, "drain should remove selected replacement");
    }

    private static void discardsDroppedChunkReplacement() {
        RenderObservationHooks.PendingChunkReplacements<String> pending =
                new RenderObservationHooks.PendingChunkReplacements<>();
        ChunkKey dropped = new ChunkKey(6, 7);
        ChunkKey retained = new ChunkKey(7, 7);

        pending.enqueue(dropped, "drop");
        pending.enqueue(retained, "keep");
        pending.discard(dropped);

        List<RenderObservationHooks.PendingChunk<String>> drained = pending.drain(8, RendererFrameState.unavailable());
        require(drained.size() == 1, "discard should remove only the dropped chunk");
        require(drained.get(0).key().equals(retained), "retained chunk should still drain");
    }

    private static void prioritizesCameraAdjacentChunksDuringDrain() {
        RenderObservationHooks.PendingChunkReplacements<String> pending =
                new RenderObservationHooks.PendingChunkReplacements<>();
        ChunkKey far = new ChunkKey(32, 32);
        ChunkKey middle = new ChunkKey(8, 8);
        ChunkKey near = new ChunkKey(0, 0);

        pending.enqueue(far, "far");
        pending.enqueue(middle, "middle");
        pending.enqueue(near, "near");

        RendererFrameState frameState = frameStateAt(11L, 1.0D, 65.0D, 1.0D);
        List<RenderObservationHooks.PendingChunk<String>> first = pending.drain(1, frameState);
        require(first.size() == 1 && first.get(0).key().equals(near),
                "camera-adjacent chunk should drain before older far chunks");

        List<RenderObservationHooks.PendingChunk<String>> second = pending.drain(1, frameState);
        require(second.size() == 1 && second.get(0).key().equals(middle),
                "remaining chunks should continue draining by camera distance");
    }

    private static void periodicallyDrainsOldestChunkToAvoidStarvation() {
        RenderObservationHooks.PendingChunkReplacements<String> pending =
                new RenderObservationHooks.PendingChunkReplacements<>();
        ChunkKey farOld = new ChunkKey(128, 128);
        RendererFrameState frameState = frameStateAt(12L, 1.0D, 65.0D, 1.0D);

        pending.enqueue(farOld, "far-old");
        for (int index = 0; index < 7; index++) {
            pending.enqueue(new ChunkKey(index, 0), "near-" + index);
            List<RenderObservationHooks.PendingChunk<String>> drained = pending.drain(1, frameState);
            require(drained.size() == 1, "each pre-fairness drain should select one chunk");
            require(!drained.get(0).key().equals(farOld),
                    "old far chunk should wait while fairness interval has not elapsed");
        }

        pending.enqueue(new ChunkKey(7, 0), "near-7");
        List<RenderObservationHooks.PendingChunk<String>> fairDrain = pending.drain(1, frameState);
        require(fairDrain.size() == 1 && fairDrain.get(0).key().equals(farOld),
                "oldest pending chunk should drain at the fairness interval");
    }

    private static void adaptsChunkDrainBudgetToRendererBacklog() {
        String previousBudget = System.getProperty(MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY);
        try {
            System.clearProperty(MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY);
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(0, 0, 0, 48, 64, 32)) == 1,
                    "empty backlog should use the production default chunk snapshot budget");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(96, 0, 0, 48, 64, 32)) == 1,
                    "moderate scene backlog should keep production-default chunk extraction at the minimum");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(192, 0, 0, 48, 64, 32)) == 1,
                    "large scene backlog should keep production-default chunk extraction at the minimum");

            System.setProperty(MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY, "8");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(0, 0, 0, 48, 64, 32)) == 8,
                    "empty backlog should honor the configured chunk snapshot budget");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(96, 0, 0, 48, 64, 32)) == 4,
                    "moderate scene backlog should halve configured chunk extraction");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(192, 0, 0, 48, 64, 32)) == 2,
                    "large scene backlog should quarter configured chunk extraction");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(0, 64, 0, 48, 64, 32)) == 1,
                    "full CPU build queue should reduce chunk extraction to one chunk");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(0, 0, 32, 48, 64, 32)) == 1,
                    "full completed-build queue should reduce chunk extraction to one chunk");
        } finally {
            if (previousBudget == null) {
                System.clearProperty(MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY);
            } else {
                System.setProperty(MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY, previousBudget);
            }
        }
    }

    private static void drainsDirtySectionRefreshesUnderRendererBacklog() {
        String previousBudget = System.getProperty(MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY);
        try {
            System.clearProperty(MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY);
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(0, 0, 0, 48, 64, 32)) == 2,
                    "empty backlog should use the production dirty-section refresh budget");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(1, 0, 0, 48, 64, 32)) == 1,
                    "pending scene sections must not starve dirty-section refreshes");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(0, 1, 0, 48, 64, 32)) == 1,
                    "pending CPU builds must not starve dirty-section refreshes");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(0, 0, 1, 48, 64, 32)) == 1,
                    "waiting completed builds must not starve dirty-section refreshes");

            System.setProperty(MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY, "6");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(0, 0, 0, 48, 64, 32)) == 6,
                    "empty backlog should honor configured dirty-section refresh budget");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(32, 0, 0, 48, 64, 32)) == 3,
                    "moderate renderer backlog should reduce but continue dirty-section refreshes");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(192, 0, 0, 48, 64, 32)) == 1,
                    "large renderer backlog should keep at least one dirty-section refresh moving");
        } finally {
            if (previousBudget == null) {
                System.clearProperty(MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY);
            } else {
                System.setProperty(MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY, previousBudget);
            }
        }
    }

    private static void decodesMinecraftCameraOrientationHandedness() {
        RenderObservationHooks.CameraBasis north = cameraBasisFromMinecraftRotation(180.0F, 0.0F);
        requireNear(north.forward().x(), 0.0F, "yaw 180 forward x");
        requireNear(north.forward().y(), 0.0F, "yaw 180 forward y");
        requireNear(north.forward().z(), -1.0F, "yaw 180 should look north");
        requireNear(north.right().x(), 1.0F, "yaw 180 right x should point east");
        requireNear(north.right().z(), 0.0F, "yaw 180 right z");

        RenderObservationHooks.CameraBasis east = cameraBasisFromMinecraftRotation(-90.0F, 0.0F);
        requireNear(east.forward().x(), 1.0F, "yaw -90 should look east");
        requireNear(east.forward().z(), 0.0F, "yaw -90 forward z");
        requireNear(east.right().x(), 0.0F, "yaw -90 right x");
        requireNear(east.right().z(), 1.0F, "yaw -90 right should point south");

        RenderObservationHooks.CameraBasis west = cameraBasisFromMinecraftRotation(90.0F, 0.0F);
        requireNear(west.forward().x(), -1.0F, "yaw 90 should look west");
        requireNear(west.forward().z(), 0.0F, "yaw 90 forward z");
        requireNear(west.right().x(), 0.0F, "yaw 90 right x");
        requireNear(west.right().z(), -1.0F, "yaw 90 right should point north");

        RenderObservationHooks.CameraBasis steepUp = cameraBasisFromMinecraftRotation(180.0F, -89.0F);
        require(steepUp.forward().y() > 0.99F, "negative Minecraft xRot should pitch the forward vector upward");
        require(steepUp.up().z() > 0.0F, "steep upward pitch should keep up vector finite and screen-up consistent");

        RenderObservationHooks.CameraBasis steepDown = cameraBasisFromMinecraftRotation(180.0F, 89.0F);
        require(steepDown.forward().y() < -0.99F, "positive Minecraft xRot should pitch the forward vector downward");
        require(steepDown.up().z() < 0.0F, "steep downward pitch should keep up vector finite and screen-up consistent");
    }

    private static RenderObservationHooks.CameraBasis cameraBasisFromMinecraftRotation(float yRot, float xRot) {
        Quaternionf orientation = new Quaternionf().rotationYXZ(
                (float) Math.PI - yRot * ((float) Math.PI / 180.0F),
                -xRot * ((float) Math.PI / 180.0F),
                0.0F
        );
        RenderObservationHooks.CameraBasis basis = RenderObservationHooks.CameraBasis.fromOrientation(orientation);
        require(basis != null, "camera basis should decode Minecraft orientation");
        return basis;
    }

    private static RendererUpdateLoop.BacklogSnapshot backlog(
            int pendingSceneSections,
            int pendingCpuBuilds,
            int completedCpuBuildsWaiting,
            int adaptiveSectionSnapshotsPerFrame,
            int maxCpuBuildsInFlight,
            int maxCompletedBuildsWaiting
    ) {
        return new RendererUpdateLoop.BacklogSnapshot(
                pendingSceneSections,
                0,
                pendingCpuBuilds,
                completedCpuBuildsWaiting,
                adaptiveSectionSnapshotsPerFrame,
                48,
                8,
                maxCpuBuildsInFlight,
                maxCompletedBuildsWaiting
        );
    }

    private static RendererFrameState frameStateAt(long sequence, double cameraX, double cameraY, double cameraZ) {
        return new RendererFrameState(
                sequence,
                true,
                1280,
                720,
                cameraX,
                cameraY,
                cameraZ,
                15.0F,
                180.0F,
                0.0F,
                0.0F,
                -1.0F,
                1.0F,
                0.0F,
                0.0F,
                0.0F,
                1.0F,
                0.0F,
                1.0F,
                1.0F,
                1.0F,
                0.0F,
                -1.0F,
                0.0F,
                true,
                true
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void requireNear(float actual, float expected, String message) {
        if (Math.abs(actual - expected) > 1.0e-5F) {
            throw new AssertionError(message + ": expected=" + expected + ", actual=" + actual);
        }
    }
}

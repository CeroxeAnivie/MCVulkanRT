package top.ceroxe.mcvulkanrt.minecraft.terrain.vanilla;

import top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot.McSectionSnapshotException;
import top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot.McSectionSnapshotStage;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Objects;

/** Bounded owner-capture evidence; it never retains Throwable or Minecraft source objects. */
public record McTerrainSourceCaptureFailure(
        SectionKey sectionKey,
        boolean playerChanged,
        McSectionSnapshotStage stage,
        int blockX,
        int blockY,
        int blockZ,
        String exceptionClass,
        String message
) {
    private static final int MAX_TEXT = 512;

    public McTerrainSourceCaptureFailure {
        sectionKey = Objects.requireNonNull(sectionKey, "sectionKey");
        stage = Objects.requireNonNull(stage, "stage");
        exceptionClass = bounded(Objects.requireNonNull(exceptionClass, "exceptionClass"));
        message = bounded(Objects.requireNonNull(message, "message"));
    }

    static McTerrainSourceCaptureFailure from(
            SectionKey key,
            boolean playerChanged,
            Throwable failure
    ) {
        Objects.requireNonNull(failure, "failure");
        McSectionSnapshotStage stage = McSectionSnapshotStage.LIGHT_CAPTURE;
        int x = key.x() << 4;
        int y = key.y() << 4;
        int z = key.z() << 4;
        if (failure instanceof McSectionSnapshotException snapshotFailure) {
            stage = snapshotFailure.stage();
            x = snapshotFailure.blockX();
            y = snapshotFailure.blockY();
            z = snapshotFailure.blockZ();
        }
        Throwable root = rootCause(failure);
        String detail = root.getMessage();
        return new McTerrainSourceCaptureFailure(
                key,
                playerChanged,
                stage,
                x,
                y,
                z,
                root.getClass().getName(),
                detail == null ? "<no message>" : detail
        );
    }

    static McTerrainSourceCaptureFailure resourceResolution(
            SectionKey key,
            boolean playerChanged,
            Throwable failure
    ) {
        Objects.requireNonNull(key, "key");
        Throwable root = rootCause(Objects.requireNonNull(failure, "failure"));
        String detail = root.getMessage();
        return new McTerrainSourceCaptureFailure(
                key,
                playerChanged,
                McSectionSnapshotStage.RESOURCE_RESOLUTION,
                key.x() << 4,
                key.y() << 4,
                key.z() << 4,
                root.getClass().getName(),
                detail == null ? "<no message>" : detail
        );
    }

    private static Throwable rootCause(Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; depth < 16 && current.getCause() != null
                && current.getCause() != current; depth++) {
            current = current.getCause();
        }
        return current;
    }

    private static String bounded(String value) {
        return value.length() <= MAX_TEXT ? value : value.substring(0, MAX_TEXT);
    }
}

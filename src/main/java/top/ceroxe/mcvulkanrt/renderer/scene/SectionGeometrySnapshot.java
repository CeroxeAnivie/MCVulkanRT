package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.List;
import java.util.Objects;

public record SectionGeometrySnapshot(
        SectionKey key,
        List<SectionFace> faces,
        int sourcePaletteSize,
        int sourceRunCount
) {
    public SectionGeometrySnapshot {
        key = Objects.requireNonNull(key, "key");
        faces = List.copyOf(Objects.requireNonNull(faces, "faces"));
        if (sourcePaletteSize < 0) {
            throw new IllegalArgumentException("sourcePaletteSize must be non-negative");
        }
        if (sourceRunCount < 0) {
            throw new IllegalArgumentException("sourceRunCount must be non-negative");
        }
    }

    public int faceCount() {
        return faces.size();
    }
}

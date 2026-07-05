package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 从 material encoding 生成第一版 section-local face proxy。
 *
 * <p>当前只做 section 内部邻接剔除，section 边界统一视为可见。这会在边界产生保守
 * 多余面，但不会漏面；等真实世界运行验证通过后，再把邻接 section cache 接进来做
 * 跨 section occlusion。</p>
 */
public final class SectionMesher {
    private static final FaceDirection[] FACE_DIRECTIONS = FaceDirection.values();

    private final VoxelMaterialClassifier classifier;

    public SectionMesher() {
        this(VoxelMaterialClassifier.DEFAULT_CONSERVATIVE);
    }

    public SectionMesher(VoxelMaterialClassifier classifier) {
        this.classifier = Objects.requireNonNull(classifier, "classifier");
    }

    public SectionGeometrySnapshot build(SectionEncodedSnapshot section) {
        Objects.requireNonNull(section, "section");
        List<SectionFace> faces = new ArrayList<>();

        for (int y = 0; y < SectionVoxelSnapshot.SECTION_SIZE; y++) {
            for (int z = 0; z < SectionVoxelSnapshot.SECTION_SIZE; z++) {
                for (int x = 0; x < SectionVoxelSnapshot.SECTION_SIZE; x++) {
                    int blockStateId = section.blockStateIdAt(x, y, z);
                    int fluidAmount = section.fluidAmountAt(x, y, z);
                    if (!classifier.isRenderable(blockStateId, fluidAmount)) {
                        continue;
                    }

                    for (FaceDirection direction : FACE_DIRECTIONS) {
                        int neighborX = x + direction.stepX();
                        int neighborY = y + direction.stepY();
                        int neighborZ = z + direction.stepZ();
                        if (!isRenderableInsideSection(section, neighborX, neighborY, neighborZ)) {
                            faces.add(new SectionFace(x, y, z, direction, blockStateId, fluidAmount));
                        }
                    }
                }
            }
        }

        return new SectionGeometrySnapshot(section.key(), faces, section.paletteSize(), section.runCount());
    }

    public SectionGeometrySnapshot build(
            SectionVoxelSnapshot section,
            int sourcePaletteSize,
            int sourceRunCount
    ) {
        Objects.requireNonNull(section, "section");
        List<SectionFace> faces = new ArrayList<>();

        for (int y = 0; y < SectionVoxelSnapshot.SECTION_SIZE; y++) {
            for (int z = 0; z < SectionVoxelSnapshot.SECTION_SIZE; z++) {
                for (int x = 0; x < SectionVoxelSnapshot.SECTION_SIZE; x++) {
                    int blockStateId = section.blockStateIdAt(x, y, z);
                    int fluidAmount = section.fluidAmountAt(x, y, z);
                    if (!classifier.isRenderable(blockStateId, fluidAmount)) {
                        continue;
                    }

                    for (FaceDirection direction : FACE_DIRECTIONS) {
                        int neighborX = x + direction.stepX();
                        int neighborY = y + direction.stepY();
                        int neighborZ = z + direction.stepZ();
                        if (!isRenderableInsideSection(section, neighborX, neighborY, neighborZ)) {
                            faces.add(new SectionFace(x, y, z, direction, blockStateId, fluidAmount));
                        }
                    }
                }
            }
        }

        return new SectionGeometrySnapshot(section.key(), faces, sourcePaletteSize, sourceRunCount);
    }

    private boolean isRenderableInsideSection(SectionEncodedSnapshot section, int x, int y, int z) {
        if (x < 0 || y < 0 || z < 0
                || x >= SectionVoxelSnapshot.SECTION_SIZE
                || y >= SectionVoxelSnapshot.SECTION_SIZE
                || z >= SectionVoxelSnapshot.SECTION_SIZE) {
            return false;
        }
        return classifier.isRenderable(section.blockStateIdAt(x, y, z), section.fluidAmountAt(x, y, z));
    }

    private boolean isRenderableInsideSection(SectionVoxelSnapshot section, int x, int y, int z) {
        if (x < 0 || y < 0 || z < 0
                || x >= SectionVoxelSnapshot.SECTION_SIZE
                || y >= SectionVoxelSnapshot.SECTION_SIZE
                || z >= SectionVoxelSnapshot.SECTION_SIZE) {
            return false;
        }
        return classifier.isRenderable(section.blockStateIdAt(x, y, z), section.fluidAmountAt(x, y, z));
    }
}

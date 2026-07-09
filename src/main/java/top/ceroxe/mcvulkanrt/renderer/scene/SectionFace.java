package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.Objects;

/**
 * 一个 section-local 单位体素面的保守几何记录。
 *
 * <p>这里先保留 unit face，而不是急着做 greedy meshing。原因是 RT backend 后续需要
 * 先验证 block material、透明规则、邻接剔除和 BLAS rebuild 粒度；过早合并会让错误
 * 来源更难定位。</p>
 */
public record SectionFace(
        int x,
        int y,
        int z,
        FaceDirection direction,
        int blockStateId,
        int fluidAmount,
        int mapColor,
        int lightEmission,
        int materialFlags,
        boolean faceVisible,
        int vertexLighting0,
        int vertexLighting1,
        int vertexLighting2,
        int vertexLighting3
) {
    public SectionFace {
        SectionVoxelSnapshot.localBlockIndex(x, y, z);
        direction = Objects.requireNonNull(direction, "direction");
        if (fluidAmount < 0 || fluidAmount > 255) {
            throw new IllegalArgumentException("fluidAmount must be unsigned byte compatible: " + fluidAmount);
        }
        if (lightEmission < 0 || lightEmission > 255) {
            throw new IllegalArgumentException("lightEmission must be unsigned byte compatible: " + lightEmission);
        }
        if (materialFlags < 0 || materialFlags > 255) {
            throw new IllegalArgumentException("materialFlags must be unsigned byte compatible: " + materialFlags);
        }
    }

    public SectionFace(
            int x,
            int y,
            int z,
            FaceDirection direction,
            int blockStateId,
            int fluidAmount,
            int mapColor,
            int lightEmission,
            int materialFlags,
            int vertexLighting0,
            int vertexLighting1,
            int vertexLighting2,
            int vertexLighting3
    ) {
        this(
                x,
                y,
                z,
                direction,
                blockStateId,
                fluidAmount,
                mapColor,
                lightEmission,
                materialFlags,
                true,
                vertexLighting0,
                vertexLighting1,
                vertexLighting2,
                vertexLighting3
        );
    }

    public SectionFace(
            int x,
            int y,
            int z,
            FaceDirection direction,
            int blockStateId,
            int fluidAmount,
            int mapColor,
            int lightEmission,
            int materialFlags
    ) {
        this(
                x,
                y,
                z,
                direction,
                blockStateId,
                fluidAmount,
                mapColor,
                lightEmission,
                materialFlags,
                true,
                VanillaQuadLighting.packFlatVertex(mapColor, direction),
                VanillaQuadLighting.packFlatVertex(mapColor, direction),
                VanillaQuadLighting.packFlatVertex(mapColor, direction),
                VanillaQuadLighting.packFlatVertex(mapColor, direction)
        );
    }

    public SectionFace(
            int x,
            int y,
            int z,
            FaceDirection direction,
            int blockStateId,
            int fluidAmount
    ) {
        this(
                x,
                y,
                z,
                direction,
                blockStateId,
                fluidAmount,
                SectionVoxelSnapshot.NO_MAP_COLOR,
                0,
                blockStateId != 0 || fluidAmount > 0
                        ? SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                        : SectionVoxelSnapshot.FLAG_AIR
        );
    }
}

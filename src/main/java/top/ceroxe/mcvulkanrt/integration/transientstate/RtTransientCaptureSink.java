package top.ceroxe.mcvulkanrt.integration.transientstate;

import org.joml.Matrix4fc;
import org.joml.Matrix3fc;
import org.joml.Quaternionfc;

/** Primitive-only capture surface used by Minecraft adapters. */
public interface RtTransientCaptureSink {
    boolean beginFrame();

    void beginFramePayload(double cameraX, double cameraY, double cameraZ);

    void record(RtTransientKind kind, int amount);

    void recordParticle(
            boolean translucent,
            int spriteId,
            float x,
            float y,
            float z,
            float rotationX,
            float rotationY,
            float rotationZ,
            float rotationW,
            float scale,
            float u0,
            float u1,
            float v0,
            float v1,
            int argb,
            int packedLight
    );

    void recordWeatherColumn(
            boolean snow, int x, int z, int bottomY, int topY,
            float uOffset, float vOffset, int packedLight, float intensity, int radius
    );

    void recordWorldBorder(
            double minX, double maxX, double minZ, double maxZ,
            int tint, double alpha, double renderDistance, float depthFar, float textureOffset
    );

    void recordFire(
            Matrix4fc transform, Matrix3fc normalTransform, Quaternionfc rotation,
            float width, float height, int packedLight
    );

    void recordLeash(
            Matrix4fc transform,
            double offsetX, double offsetY, double offsetZ,
            double startX, double startY, double startZ,
            double endX, double endY, double endZ,
            int startBlockLight, int endBlockLight, int startSkyLight, int endSkyLight,
            boolean slack
    );

    void recordShadowPiece(
            Matrix4fc transform, float radius,
            float relativeX, float relativeY, float relativeZ,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ,
            float alpha
    );

    boolean beginMovingBlock(
            RtMovingBlockOwnerKind ownerKind,
            long ownerKey,
            long blockPos,
            long seedPos,
            int blockStateId,
            Matrix4fc transform
    );

    boolean recordMovingBlockQuad(RtMovingBlockQuadScratch quad);

    void endMovingBlock(boolean commit);

    void recordBlockBreaking(
            long blockPos, long modelSeed, int blockStateId, int progress,
            float offsetX, float offsetY, float offsetZ
    );

    void recordBlockOutlineEdge(
            Matrix4fc transform,
            double x0, double y0, double z0,
            double x1, double y1, double z1,
            int color, float width, RtOutlineRenderStyle style, boolean afterTerrain
    );

    void recordEntityOutline(int entityId, int color);

    boolean beginNameTag(
            Matrix4fc transform, Quaternionfc cameraOrientation,
            int entityId, double attachmentX, double attachmentY, double attachmentZ,
            int offset, boolean seeThrough, int packedLight, int backgroundColor
    );

    boolean recordNameTagGlyph(
            int codepoint, int textColor, int shadowColor, int fontHash, int styleFlags
    );

    void endNameTag(boolean commit);

    boolean beginDebugGizmo(
            RtDebugGizmoPrimitiveKind kind,
            boolean opaque,
            boolean onTop,
            int color,
            float scalar,
            boolean leftAdjustmentPresent,
            double leftAdjustment,
            int vertexCount,
            int glyphCount
    );

    boolean recordDebugGizmoVertex(double x, double y, double z);

    boolean recordDebugGizmoCodepoint(int codepoint);

    void endDebugGizmo(boolean commit);

    void endFrame();
}

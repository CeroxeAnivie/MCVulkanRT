package top.ceroxe.mcvulkanrt.integration.authority;

import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientFrameOwner;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientGateSnapshot;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientKind;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientStateReporter;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtDebugGizmoPrimitiveKind;
import org.joml.Matrix4fc;
import org.joml.Quaternionfc;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneTransactionAssembler;

/** Narrow G3 level-epoch to G11 transient-frame bridge. */
final class RtTransientAuthorityBridge {
    private final RtTransientFrameOwner owner = new RtTransientFrameOwner();
    private RtSceneTransactionAssembler scene;

    void installSceneAssembler(RtSceneTransactionAssembler scene) {
        if (this.scene != null) throw new IllegalStateException("transient scene assembler installed twice");
        this.scene = java.util.Objects.requireNonNull(scene, "scene");
    }

    void observeLevelTransition(long token) {
        owner.observeLevelTransition(token);
    }

    void applyLevelTransition(long token, long epoch, boolean active) {
        owner.applyLevelTransition(token, epoch, active);
    }

    boolean beginFrame() {
        return owner.beginFrame();
    }

    void beginFramePayload(double cameraX, double cameraY, double cameraZ) {
        owner.beginFramePayload(cameraX, cameraY, cameraZ);
    }

    boolean bindFrameEnvironment(
            long environmentRevision,
            long levelEpoch,
            double cameraX,
            double cameraY,
            double cameraZ
    ) {
        return owner.bindFrameEnvironment(
                environmentRevision, levelEpoch, cameraX, cameraY, cameraZ
        );
    }

    void record(RtTransientKind kind, int amount) {
        owner.record(kind, amount);
    }

    void recordParticle(
            boolean translucent, int atlasLocationHash,
            float x, float y, float z,
            float rotationX, float rotationY, float rotationZ, float rotationW,
            float scale, float u0, float u1, float v0, float v1,
            int argb, int packedLight
    ) {
        owner.recordParticle(
                translucent, atlasLocationHash, x, y, z,
                rotationX, rotationY, rotationZ, rotationW,
                scale, u0, u1, v0, v1, argb, packedLight
        );
    }

    void recordWeatherColumn(
            boolean snow, int x, int z, int bottomY, int topY,
            float uOffset, float vOffset, int packedLight, float intensity, int radius
    ) {
        owner.recordWeatherColumn(
                snow, x, z, bottomY, topY, uOffset, vOffset, packedLight, intensity, radius
        );
    }

    void recordWorldBorder(
            double minX, double maxX, double minZ, double maxZ, int tint, double alpha
    ) {
        owner.recordWorldBorder(minX, maxX, minZ, maxZ, tint, alpha);
    }

    void recordFire(
            Matrix4fc transform, Quaternionfc rotation, float width, float height, int packedLight
    ) {
        owner.recordFire(transform, rotation, width, height, packedLight);
    }

    void recordLeash(
            Matrix4fc transform,
            double offsetX, double offsetY, double offsetZ,
            double startX, double startY, double startZ,
            double endX, double endY, double endZ,
            int startBlockLight, int endBlockLight, int startSkyLight, int endSkyLight,
            boolean slack
    ) {
        owner.recordLeash(
                transform, offsetX, offsetY, offsetZ, startX, startY, startZ,
                endX, endY, endZ, startBlockLight, endBlockLight,
                startSkyLight, endSkyLight, slack
        );
    }

    void recordShadowPiece(
            Matrix4fc transform, float radius,
            float relativeX, float relativeY, float relativeZ,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ, float alpha
    ) {
        owner.recordShadowPiece(
                transform, radius, relativeX, relativeY, relativeZ,
                minX, minY, minZ, maxX, maxY, maxZ, alpha
        );
    }

    void recordMovingBlock(
            Matrix4fc transform, long blockPos, long seedPos, int blockStateId,
            int packedLight, int outlineColor,
            int grassTint, int foliageTint, int dryFoliageTint, int waterTint,
            float down, float up, float north, float south, float west, float east
    ) {
        owner.recordMovingBlock(
                transform, blockPos, seedPos, blockStateId, packedLight, outlineColor,
                grassTint, foliageTint, dryFoliageTint, waterTint,
                down, up, north, south, west, east
        );
    }

    void recordBlockBreaking(long blockPos, int blockStateId, int progress) {
        owner.recordBlockBreaking(blockPos, blockStateId, progress);
    }

    void recordBlockOutlineEdge(
            Matrix4fc transform,
            double x0, double y0, double z0,
            double x1, double y1, double z1,
            int color, float width, boolean afterTerrain
    ) {
        owner.recordBlockOutlineEdge(
                transform, x0, y0, z0, x1, y1, z1, color, width, afterTerrain
        );
    }

    void recordEntityOutline(int entityId, int color) {
        owner.recordEntityOutline(entityId, color);
    }

    boolean beginNameTag(
            Matrix4fc transform, Quaternionfc cameraOrientation,
            int entityId, double attachmentX, double attachmentY, double attachmentZ,
            int offset, boolean seeThrough, int packedLight, int backgroundColor
    ) {
        return owner.beginNameTag(
                transform, cameraOrientation, entityId,
                attachmentX, attachmentY, attachmentZ,
                offset, seeThrough, packedLight, backgroundColor
        );
    }

    boolean recordNameTagGlyph(
            int codepoint, int textColor, int shadowColor, int fontHash, int styleFlags
    ) {
        return owner.recordNameTagGlyph(codepoint, textColor, shadowColor, fontHash, styleFlags);
    }

    void endNameTag(boolean commit) { owner.endNameTag(commit); }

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
    ) {
        return owner.beginDebugGizmo(
                kind, opaque, onTop, color, scalar,
                leftAdjustmentPresent, leftAdjustment, vertexCount, glyphCount
        );
    }

    boolean recordDebugGizmoVertex(double x, double y, double z) {
        return owner.recordDebugGizmoVertex(x, y, z);
    }

    boolean recordDebugGizmoCodepoint(int codepoint) {
        return owner.recordDebugGizmoCodepoint(codepoint);
    }

    void endDebugGizmo(boolean commit) { owner.endDebugGizmo(commit); }

    void endFrame() {
        owner.endFrame();
        RtTransientGateSnapshot snapshot = owner.snapshot();
        if (scene != null && snapshot.framesPublished() != 0L && !snapshot.frameOpen()) {
            scene.transientFrame(
                    snapshot.environmentRevision(), snapshot.environmentLevelEpoch(),
                    snapshot.payloadKindMask()
            );
        }
        RtTransientStateReporter.reportAfterFrame(snapshot);
    }

    void abortFrame() {
        owner.abortFrame();
    }

    RtTransientGateSnapshot snapshot() {
        return owner.snapshot();
    }

    void markFailure() {
        owner.markExternalFailure();
    }

    void close() {
        owner.close();
    }
}

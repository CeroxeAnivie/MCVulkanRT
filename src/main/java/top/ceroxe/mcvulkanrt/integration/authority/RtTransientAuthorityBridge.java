package top.ceroxe.mcvulkanrt.integration.authority;

import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientFrameOwner;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientGateSnapshot;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientKind;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientSceneCompiler;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientSceneCompilerStatus;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientSceneDelta;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtFramePrimitivePublication;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientStateReporter;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtDebugGizmoPrimitiveKind;
import org.joml.Matrix3fc;
import org.joml.Matrix4fc;
import org.joml.Quaternionfc;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtMovingBlockQuadScratch;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtMovingBlockOwnerKind;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtOutlineRenderStyle;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneTransactionAssembler;

/** Narrow G3 level-epoch to G11 transient-frame bridge. */
final class RtTransientAuthorityBridge {
    private final RtTransientFrameOwner owner = new RtTransientFrameOwner();
    private final RtTransientSceneCompiler sceneCompiler = new RtTransientSceneCompiler();
    private RtSceneTransactionAssembler scene;

    void installSceneAssembler(RtSceneTransactionAssembler scene) {
        if (this.scene != null) throw new IllegalStateException("transient scene assembler installed twice");
        this.scene = java.util.Objects.requireNonNull(scene, "scene");
        scene.installTransientCompiler(sceneCompiler);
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

    boolean bindFrameResourceGeneration(long resourceGeneration) {
        return owner.bindFrameResourceGeneration(resourceGeneration);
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
            boolean translucent, int spriteId,
            float x, float y, float z,
            float rotationX, float rotationY, float rotationZ, float rotationW,
            float scale, float u0, float u1, float v0, float v1,
            int argb, int packedLight
    ) {
        owner.recordParticle(
                translucent, spriteId, x, y, z,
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
            double minX, double maxX, double minZ, double maxZ,
            int tint, double alpha, double renderDistance, float depthFar, float textureOffset
    ) {
        owner.recordWorldBorder(
                minX, maxX, minZ, maxZ, tint, alpha,
                renderDistance, depthFar, textureOffset
        );
    }

    void recordFire(
            Matrix4fc transform, Matrix3fc normalTransform, Quaternionfc rotation,
            float width, float height, int packedLight
    ) {
        owner.recordFire(transform, normalTransform, rotation, width, height, packedLight);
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

    boolean beginMovingBlock(
            RtMovingBlockOwnerKind ownerKind,
            long ownerKey,
            long blockPos,
            long seedPos,
            int blockStateId,
            Matrix4fc transform
    ) {
        return owner.beginMovingBlock(
                ownerKind, ownerKey, blockPos, seedPos, blockStateId, transform
        );
    }

    boolean recordMovingBlockQuad(RtMovingBlockQuadScratch quad) {
        return owner.recordMovingBlockQuad(quad);
    }

    void endMovingBlock(boolean commit) { owner.endMovingBlock(commit); }

    void recordBlockBreaking(
            long blockPos, long modelSeed, int blockStateId, int progress,
            float offsetX, float offsetY, float offsetZ
    ) {
        owner.recordBlockBreaking(
                blockPos, modelSeed, blockStateId, progress, offsetX, offsetY, offsetZ
        );
    }

    void recordBlockOutlineEdge(
            Matrix4fc transform,
            double x0, double y0, double z0,
            double x1, double y1, double z1,
            int color, float width, RtOutlineRenderStyle style, boolean afterTerrain
    ) {
        owner.recordBlockOutlineEdge(
                transform, x0, y0, z0, x1, y1, z1, color, width, style, afterTerrain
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
        if (snapshot.framesPublished() != 0L && !snapshot.frameOpen()) {
            boolean ready = sceneCompiler.publish(owner, snapshot);
            if (scene != null) {
                RtTransientSceneCompilerStatus status = sceneCompiler.lastStatus();
                if (ready && status == RtTransientSceneCompilerStatus.NO_CHANGES) {
                    scene.transientFrameNoChanges(
                            snapshot.environmentRevision(), snapshot.environmentLevelEpoch()
                    );
                } else if (!ready && status != RtTransientSceneCompilerStatus.PENDING_ACCEPTANCE) {
                    scene.transientFrameBlocked(
                            snapshot.environmentRevision(), snapshot.environmentLevelEpoch(),
                            status, sceneCompiler.blockerKindMask()
                    );
                }
            }
        }
        RtTransientStateReporter.reportAfterFrame(snapshot);
    }

    RtTransientSceneDelta currentDelta() {
        return sceneCompiler.currentDelta();
    }

    RtTransientSceneDelta preparedDelta() { return sceneCompiler.preparedDelta(); }

    boolean acceptPrepared(long environmentRevision) {
        return sceneCompiler.acceptPrepared(environmentRevision);
    }

    boolean canAcceptPrepared(long environmentRevision) {
        return sceneCompiler.canAcceptPrepared(environmentRevision);
    }

    boolean canAcceptPreparedAndPinFramePrimitivePublication(long environmentRevision) {
        return sceneCompiler.canAcceptPreparedAndPinFramePrimitivePublication(environmentRevision);
    }

    boolean acceptPreparedAndPinFramePrimitivePublication(long environmentRevision) {
        return sceneCompiler.acceptPreparedAndPinFramePrimitivePublication(environmentRevision);
    }

    boolean pinAcceptedFramePrimitivePublication(long environmentRevision) {
        return sceneCompiler.pinAcceptedFramePrimitivePublication(environmentRevision);
    }

    void abortFrame() {
        owner.abortFrame();
    }

    RtTransientGateSnapshot snapshot() {
        return owner.snapshot();
    }

    RtFramePrimitivePublication framePrimitivePublication(long environmentRevision) {
        return sceneCompiler.framePrimitivePublication(environmentRevision);
    }

    void framePrimitiveSubmitted(long publicationId) {
        sceneCompiler.framePrimitiveSubmitted(publicationId);
    }

    void framePrimitiveDiscarded(long publicationId) {
        sceneCompiler.framePrimitiveDiscarded(publicationId);
    }

    void markFailure() {
        owner.markExternalFailure();
    }

    void close() {
        owner.close();
        sceneCompiler.close();
    }

    void closeFromShutdownHook() {
        owner.closeFromShutdownHook();
        sceneCompiler.close();
    }
}

package top.ceroxe.mcvulkanrt.integration.transientstate;

import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.client.renderer.state.level.WorldBorderRenderState;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.model.geom.builders.UVPair;
import org.joml.Matrix4fc;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import net.minecraft.core.Direction;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.util.Util;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import top.ceroxe.mcvulkanrt.integration.actor.RtEntityRenderStateIdentityCarrier;
import top.ceroxe.mcvulkanrt.integration.actor.MinecraftActorModelCapture;
import top.ceroxe.mcvulkanrt.integration.actor.MinecraftActorSpriteCapture;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceCatalog;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.ARGB;
import net.minecraft.util.FormattedCharSink;
import net.minecraft.world.phys.Vec3;
import net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives;

/** Minecraft-only scope adapter; no mutable render-state reference escapes a call. */
public final class MinecraftTransientRenderStateAdapter {
    private static boolean capturingFrame;
    private static boolean worldSubmitScope;
    private static boolean movingBlockCaptureScope;
    private static boolean movingBlockOutlineOnly;
    private static int currentEntityId = -1;
    private static final ThreadLocal<OutlineEdgeConsumer> OUTLINE_EDGES =
            ThreadLocal.withInitial(OutlineEdgeConsumer::new);
    private static final ThreadLocal<NameTagGlyphSink> NAME_TAG_GLYPHS =
            ThreadLocal.withInitial(NameTagGlyphSink::new);
    private static final ThreadLocal<RtMovingBlockQuadScratch> MOVING_BLOCK_QUAD =
            ThreadLocal.withInitial(RtMovingBlockQuadScratch::new);
    private static final ThreadLocal<Vector3f> MOVING_BLOCK_NORMAL =
            ThreadLocal.withInitial(Vector3f::new);

    private MinecraftTransientRenderStateAdapter() {
    }

    public static void beginFrame(double cameraX, double cameraY, double cameraZ) {
        if (capturingFrame || worldSubmitScope) {
            McAuthorityObservers.markTransientStateFailure();
            capturingFrame = false;
            worldSubmitScope = false;
        }
        capturingFrame = McAuthorityObservers.beginTransientFrame();
        if (capturingFrame) {
            McAuthorityObservers.beginTransientFramePayload(cameraX, cameraY, cameraZ);
            long generation = RtAssetResourceCatalog.current().generation();
            if (generation <= 0L
                    || !McAuthorityObservers.bindTransientFrameResourceGeneration(generation)) {
                McAuthorityObservers.markTransientStateFailure();
                McAuthorityObservers.abortTransientFrame();
                capturingFrame = false;
            }
        }
    }

    public static void captureExtraction(LevelRenderState state) {
        if (!capturingFrame) return;
        WeatherRenderState weather = state.weatherRenderState;
        for (int index = 0, size = weather.rainColumns.size(); index < size; index++) {
            recordWeatherColumn(false, weather.rainColumns.get(index), weather);
        }
        for (int index = 0, size = weather.snowColumns.size(); index < size; index++) {
            recordWeatherColumn(true, weather.snowColumns.get(index), weather);
        }
        WorldBorderRenderState border = state.worldBorderRenderState;
        if (border.alpha > 0.0 && Double.isFinite(border.alpha)) {
            McAuthorityObservers.recordTransientWorldBorder(
                    border.minX, border.maxX, border.minZ, border.maxZ, border.tint, border.alpha,
                    Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0D,
                    state.cameraRenderState.depthFar,
                    (float) (Util.getMillis() % 3000L) / 3000.0F
            );
        }
    }

    public static void beginWorldSubmit(LevelRenderState state) {
        if (!capturingFrame) return;
        if (worldSubmitScope) {
            McAuthorityObservers.markTransientStateFailure();
            return;
        }
        worldSubmitScope = true;
        for (int index = 0, size = state.blockBreakingRenderStates.size(); index < size; index++) {
            var breaking = state.blockBreakingRenderStates.get(index);
            // Match LevelRenderer.submitBlockDestroyAnimation exactly. Capturing before this
            // filter would manufacture decals for states vanilla intentionally never submits.
            if (breaking.blockState().getRenderShape() != RenderShape.MODEL) continue;
            Vec3 offset = breaking.blockState().getOffset(breaking.blockPos());
            McAuthorityObservers.recordTransientBlockBreaking(
                    breaking.blockPos().asLong(),
                    breaking.blockState().getSeed(breaking.blockPos()),
                    Block.getId(breaking.blockState()), breaking.progress(),
                    (float) offset.x, (float) offset.y, (float) offset.z
            );
        }
        if (!state.shouldShowEntityOutlines) return;
        for (int index = 0, size = state.entityRenderStates.size(); index < size; index++) {
            EntityRenderState entity = state.entityRenderStates.get(index);
            if (entity.outlineColor == 0) continue;
            int entityId = ((RtEntityRenderStateIdentityCarrier) (Object) entity).mcvulkanrt$entityId();
            if (entityId < 0) {
                McAuthorityObservers.markTransientStateFailure();
                continue;
            }
            McAuthorityObservers.recordTransientEntityOutline(entityId, entity.outlineColor);
        }
    }

    public static void endWorldSubmit() {
        if (!capturingFrame) return;
        if (!worldSubmitScope) {
            McAuthorityObservers.markTransientStateFailure();
            return;
        }
        worldSubmitScope = false;
        if (currentEntityId >= 0) {
            currentEntityId = -1;
            McAuthorityObservers.markTransientStateFailure();
        }
    }

    public static boolean beginEntitySubmit(EntityRenderState state) {
        if (!capturingFrame || !worldSubmitScope) return false;
        if (currentEntityId >= 0) {
            McAuthorityObservers.markTransientStateFailure();
            return false;
        }
        int entityId = ((RtEntityRenderStateIdentityCarrier) (Object) state).mcvulkanrt$entityId();
        if (entityId < 0) {
            McAuthorityObservers.markTransientStateFailure();
            return false;
        }
        currentEntityId = entityId;
        return true;
    }

    public static void endEntitySubmit() {
        if (currentEntityId < 0) return;
        currentEntityId = -1;
    }

    public static int currentEntityId() {
        return currentEntityId;
    }

    public static void recordNameTag(
            PoseStack poseStack, Vec3 attachment, int offset, Component name,
            boolean seeThrough, int packedLight,
            net.minecraft.client.renderer.state.level.CameraRenderState camera
    ) {
        if (!capturingFrame || !worldSubmitScope || attachment == null) return;
        if (currentEntityId < 0) {
            McAuthorityObservers.markTransientStateFailure();
            return;
        }
        int backgroundColor = ARGB.color(
                Minecraft.getInstance().gameRenderer.gameRenderState()
                        .optionsRenderState.getBackgroundOpacity(0.25F),
                0xff000000
        );
        if (!McAuthorityObservers.beginTransientNameTag(
                poseStack.last().pose(), camera.orientation, currentEntityId,
                attachment.x, attachment.y, attachment.z,
                offset, seeThrough, packedLight, backgroundColor
        )) return;

        NameTagGlyphSink sink = NAME_TAG_GLYPHS.get();
        if (sink.active) {
            McAuthorityObservers.markTransientStateFailure();
            McAuthorityObservers.endTransientNameTag(false);
            return;
        }
        boolean complete = false;
        sink.active = true;
        try {
            complete = name.getVisualOrderText().accept(sink);
        } catch (Throwable failure) {
            McAuthorityObservers.markTransientStateFailure();
        } finally {
            sink.active = false;
            McAuthorityObservers.endTransientNameTag(complete);
        }
    }

    public static void recordParticle(
            boolean translucent, int spriteId,
            float x, float y, float z,
            float rotationX, float rotationY, float rotationZ, float rotationW,
            float scale, float u0, float u1, float v0, float v1,
            int argb, int packedLight
    ) {
        if (!capturingFrame) return;
        McAuthorityObservers.recordTransientParticle(
                translucent, spriteId, x, y, z,
                rotationX, rotationY, rotationZ, rotationW,
                scale, u0, u1, v0, v1, argb, packedLight
        );
    }

    public static void recordWorldSubmit(RtTransientKind kind, int amount) {
        if (capturingFrame && worldSubmitScope) record(kind, amount);
    }

    public static void recordFire(
            PoseStack poseStack, EntityRenderState state, Quaternionfc rotation
    ) {
        if (!capturingFrame || !worldSubmitScope) return;
        PoseStack.Pose pose = poseStack.last();
        McAuthorityObservers.recordTransientFire(
                pose.pose(), pose.normal(), rotation,
                state.boundingBoxWidth, state.boundingBoxHeight, state.lightCoords
        );
    }

    public static void recordLeash(PoseStack poseStack, EntityRenderState.LeashState state) {
        if (!capturingFrame || !worldSubmitScope) return;
        McAuthorityObservers.recordTransientLeash(
                poseStack.last().pose(),
                state.offset.x, state.offset.y, state.offset.z,
                state.start.x, state.start.y, state.start.z,
                state.end.x, state.end.y, state.end.z,
                state.startBlockLight, state.endBlockLight,
                state.startSkyLight, state.endSkyLight, state.slack
        );
    }

    public static void recordShadows(
            PoseStack poseStack, float radius, java.util.List<EntityRenderState.ShadowPiece> pieces
    ) {
        if (!capturingFrame || !worldSubmitScope) return;
        Matrix4fc transform = poseStack.last().pose();
        for (int index = 0, size = pieces.size(); index < size; index++) {
            EntityRenderState.ShadowPiece piece = pieces.get(index);
            var shape = piece.shapeBelow();
            McAuthorityObservers.recordTransientShadowPiece(
                    transform, radius, piece.relativeX(), piece.relativeY(), piece.relativeZ(),
                    shape.min(Direction.Axis.X), shape.min(Direction.Axis.Y), shape.min(Direction.Axis.Z),
                    shape.max(Direction.Axis.X), shape.max(Direction.Axis.Y), shape.max(Direction.Axis.Z),
                    piece.alpha()
            );
        }
    }

    /** Opens the exact vanilla {@code ModelBlockRenderer} output transaction for one block. */
    public static boolean beginFinalMovingBlock(
            MovingBlockRenderState state, Matrix4fc transform
    ) {
        return beginFinalMovingBlock(state, transform, 0);
    }

    /** Opens a moving-block capture and records whether this submit is presentation-only. */
    public static boolean beginFinalMovingBlock(
            MovingBlockRenderState state, Matrix4fc transform, int outlineColor
    ) {
        if (!capturingFrame || worldSubmitScope || movingBlockCaptureScope || state == null) {
            McAuthorityObservers.markTransientStateFailure();
            return false;
        }
        RtMovingBlockIdentityCarrier identity = (RtMovingBlockIdentityCarrier) (Object) state;
        RtMovingBlockOwnerKind ownerKind = identity.mcvulkanrt$movingBlockOwnerKind();
        long ownerKey = identity.mcvulkanrt$movingBlockOwnerKey();
        if (ownerKind == RtMovingBlockOwnerKind.UNKNOWN) {
            McAuthorityObservers.markTransientStateFailure();
            return false;
        }
        boolean accepted = McAuthorityObservers.beginTransientMovingBlock(
                ownerKind, ownerKey, state.blockPos.asLong(), state.randomSeedPos.asLong(),
                Block.getId(state.blockState), transform
        );
        movingBlockCaptureScope = accepted;
        movingBlockOutlineOnly = outlineColor != 0;
        return accepted;
    }

    /** Binds the authority owner while vanilla still has the enclosing submit scope. */
    public static void attachMovingBlockIdentity(MovingBlockRenderState state) {
        if (state == null) return;
        RtMovingBlockIdentityCarrier identity = (RtMovingBlockIdentityCarrier) (Object) state;
        if (currentEntityId >= 0) {
            identity.mcvulkanrt$setMovingBlockOwner(
                    RtMovingBlockOwnerKind.ENTITY, Integer.toUnsignedLong(currentEntityId)
            );
            return;
        }
        long blockEntityOwner = MinecraftActorModelCapture.currentBlockEntityOwnerKey();
        if (blockEntityOwner != Long.MIN_VALUE) {
            identity.mcvulkanrt$setMovingBlockOwner(
                    RtMovingBlockOwnerKind.BLOCK_ENTITY, blockEntityOwner
            );
            return;
        }
        McAuthorityObservers.markTransientStateFailure();
    }

    /**
     * Copies the values immediately before vanilla writes them to its vertex consumer. AO, tint,
     * light emission and outline color are all resolved by this point; no live render object is
     * retained after this call.
     */
    public static void recordFinalMovingBlockQuad(
            float x,
            float y,
            float z,
            BakedQuad quad,
            QuadInstance instance,
            ChunkSectionLayer layer,
            int outlineColor
    ) {
        if (!movingBlockCaptureScope) return;
        // SubmitNodeCollection emits a second MovingBlock submit for the vanilla outline target.
        // It is presentation-only and must not duplicate the primary RT geometry transaction.
        if (outlineColor != 0) {
            movingBlockOutlineOnly = true;
            return;
        }
        try {
            RtMovingBlockQuadScratch target = MOVING_BLOCK_QUAD.get();
            var sprite = quad.materialInfo().sprite();
            target.spriteId = MinecraftActorSpriteCapture.freeze(sprite);
            target.layer = layer.ordinal();
            target.direction = quad.direction().ordinal();
            target.overlay = instance.overlayCoords();
            Vector3f normal = MOVING_BLOCK_NORMAL.get().set(quad.direction().getUnitVec3f());
            target.normal[0] = normal.x;
            target.normal[1] = normal.y;
            target.normal[2] = normal.z;
            for (int vertex = 0; vertex < 4; vertex++) {
                var source = quad.position(vertex);
                int position = vertex * 3;
                target.positions[position] = source.x() + x;
                target.positions[position + 1] = source.y() + y;
                target.positions[position + 2] = source.z() + z;
                long packedUv = quad.packedUV(vertex);
                int uv = vertex * 2;
                // The catalog freezes each atlas sprite as a standalone texture. Convert the
                // exact sample into that texture's local UV domain while atlas bounds still exist.
                target.uvs[uv] = localCoordinate(
                        UVPair.unpackU(packedUv), sprite.getU0(), sprite.getU1()
                );
                target.uvs[uv + 1] = localCoordinate(
                        UVPair.unpackV(packedUv), sprite.getV0(), sprite.getV1()
                );
                target.colors[vertex] = instance.getColor(vertex);
                target.lights[vertex] = instance.getLightCoordsWithEmission(
                        vertex, quad.materialInfo().lightEmission()
                );
            }
            if (!McAuthorityObservers.recordTransientMovingBlockQuad(target)) {
                McAuthorityObservers.markTransientStateFailure();
            }
        } catch (Throwable failure) {
            McAuthorityObservers.markTransientStateFailure();
        }
    }

    public static void endFinalMovingBlock(boolean complete) {
        if (!movingBlockCaptureScope) return;
        movingBlockCaptureScope = false;
        McAuthorityObservers.endTransientMovingBlock(complete && !movingBlockOutlineOnly);
        movingBlockOutlineOnly = false;
    }

    public static float localCoordinate(float value, float minimum, float maximum) {
        float extent = maximum - minimum;
        float result = (value - minimum) / extent;
        if (!Float.isFinite(value) || !Float.isFinite(minimum) || !Float.isFinite(maximum)
                || !(extent > 0.0F) || !Float.isFinite(result)) {
            throw new IllegalArgumentException("sprite UV domain is invalid");
        }
        return result;
    }

    public static void recordBlockOutline(
            PoseStack poseStack, VoxelShape shape, RenderType renderType,
            int color, float width, boolean afterTerrain
    ) {
        if (!capturingFrame || !worldSubmitScope) return;
        RtOutlineRenderStyle style = outlineStyle(renderType);
        if (style == null) {
            McAuthorityObservers.markTransientStateFailure();
            return;
        }
        OutlineEdgeConsumer consumer = OUTLINE_EDGES.get();
        if (consumer.active) {
            McAuthorityObservers.markTransientStateFailure();
            return;
        }
        consumer.configure(poseStack.last().pose(), color, width, style, afterTerrain);
        try {
            shape.forAllEdges(consumer);
        } finally {
            consumer.clear();
        }
    }

    public static void recordDebugGizmoGroup(
            DrawableGizmoPrimitives.Group group,
            boolean onTop
    ) {
        if (!capturingFrame || !worldSubmitScope || group == null) return;
        boolean opaque = group.opaque();
        for (DrawableGizmoPrimitives.Point point : group.points()) {
            if (!beginGizmo(
                    RtDebugGizmoPrimitiveKind.POINT, opaque, onTop,
                    point.color(), point.size(), false, 0.0D, 1, 0
            )) continue;
            boolean complete = addGizmoVertex(point.pos());
            McAuthorityObservers.endTransientDebugGizmo(complete);
        }
        for (DrawableGizmoPrimitives.Line line : group.lines()) {
            if (!beginGizmo(
                    RtDebugGizmoPrimitiveKind.LINE, opaque, onTop,
                    line.color(), line.width(), false, 0.0D, 2, 0
            )) continue;
            boolean complete = addGizmoVertex(line.start()) && addGizmoVertex(line.end());
            McAuthorityObservers.endTransientDebugGizmo(complete);
        }
        for (DrawableGizmoPrimitives.Quad quad : group.quads()) {
            if (!beginGizmo(
                    RtDebugGizmoPrimitiveKind.QUAD, opaque, onTop,
                    quad.color(), 1.0F, false, 0.0D, 4, 0
            )) continue;
            boolean complete = addGizmoVertex(quad.a()) && addGizmoVertex(quad.b())
                    && addGizmoVertex(quad.c()) && addGizmoVertex(quad.d());
            McAuthorityObservers.endTransientDebugGizmo(complete);
        }
        for (DrawableGizmoPrimitives.TriangleFan fan : group.triangleFans()) {
            Vec3[] points = fan.points();
            if (points == null || points.length < 3) {
                McAuthorityObservers.markTransientStateFailure();
                continue;
            }
            if (!beginGizmo(
                    RtDebugGizmoPrimitiveKind.TRIANGLE_FAN, opaque, onTop,
                    fan.color(), 1.0F, false, 0.0D, points.length, 0
            )) continue;
            boolean complete = true;
            for (Vec3 point : points) complete &= addGizmoVertex(point);
            McAuthorityObservers.endTransientDebugGizmo(complete);
        }
        for (DrawableGizmoPrimitives.Text text : group.texts()) {
            String value = text.text();
            if (value == null || value.isEmpty()) continue;
            int glyphs = value.codePointCount(0, value.length());
            var style = text.style();
            boolean adjusted = style.adjustLeft().isPresent();
            double adjustment = adjusted ? style.adjustLeft().getAsDouble() : 0.0D;
            if (!beginGizmo(
                    RtDebugGizmoPrimitiveKind.TEXT, opaque, onTop,
                    style.color(), style.scale(), adjusted, adjustment, 1, glyphs
            )) continue;
            boolean complete = addGizmoVertex(text.pos());
            for (int offset = 0; offset < value.length();) {
                int codepoint = value.codePointAt(offset);
                complete &= McAuthorityObservers.recordTransientDebugGizmoCodepoint(codepoint);
                offset += Character.charCount(codepoint);
            }
            McAuthorityObservers.endTransientDebugGizmo(complete);
        }
    }

    public static void endFrame() {
        if (!capturingFrame) return;
        if (worldSubmitScope) {
            McAuthorityObservers.markTransientStateFailure();
            worldSubmitScope = false;
        }
        if (movingBlockCaptureScope) {
            movingBlockCaptureScope = false;
            movingBlockOutlineOnly = false;
            McAuthorityObservers.endTransientMovingBlock(false);
            McAuthorityObservers.markTransientStateFailure();
        }
        capturingFrame = false;
        McAuthorityObservers.endTransientFrame();
    }

    /** Cancels only a genuinely open half-frame; normal submit completion already published it. */
    public static void abortFrame() {
        if (!capturingFrame) return;
        if (worldSubmitScope) worldSubmitScope = false;
        if (movingBlockCaptureScope) {
            movingBlockCaptureScope = false;
            movingBlockOutlineOnly = false;
            McAuthorityObservers.endTransientMovingBlock(false);
        }
        capturingFrame = false;
        McAuthorityObservers.abortTransientFrame();
    }

    private static void record(RtTransientKind kind, int amount) {
        if (amount <= 0) return;
        McAuthorityObservers.recordTransient(kind, amount);
    }

    private static boolean beginGizmo(
            RtDebugGizmoPrimitiveKind kind,
            boolean opaque,
            boolean onTop,
            int color,
            float scalar,
            boolean adjusted,
            double adjustment,
            int vertices,
            int glyphs
    ) {
        return McAuthorityObservers.beginTransientDebugGizmo(
                kind, opaque, onTop, color, scalar, adjusted, adjustment, vertices, glyphs
        );
    }

    private static boolean addGizmoVertex(Vec3 point) {
        return point != null && McAuthorityObservers.recordTransientDebugGizmoVertex(
                point.x, point.y, point.z
        );
    }

    private static void recordWeatherColumn(
            boolean snow,
            WeatherEffectRenderer.ColumnInstance column,
            WeatherRenderState weather
    ) {
        McAuthorityObservers.recordTransientWeatherColumn(
                snow, column.x(), column.z(), column.bottomY(), column.topY(),
                column.uOffset(), column.vOffset(), column.lightCoords(),
                weather.intensity, weather.radius
        );
    }

    private static RtOutlineRenderStyle outlineStyle(RenderType renderType) {
        if (renderType == RenderTypes.lines()) return RtOutlineRenderStyle.STANDARD;
        if (renderType == RenderTypes.secondaryBlockOutline()) return RtOutlineRenderStyle.SECONDARY;
        return null;
    }

    private static final class OutlineEdgeConsumer implements Shapes.DoubleLineConsumer {
        private Matrix4fc transform;
        private int color;
        private float width;
        private RtOutlineRenderStyle style;
        private boolean afterTerrain;
        private boolean active;

        void configure(
                Matrix4fc transform, int color, float width,
                RtOutlineRenderStyle style, boolean afterTerrain
        ) {
            this.transform = transform;
            this.color = color;
            this.width = width;
            this.style = style;
            this.afterTerrain = afterTerrain;
            active = true;
        }

        @Override
        public void consume(double x0, double y0, double z0, double x1, double y1, double z1) {
            McAuthorityObservers.recordTransientBlockOutlineEdge(
                    transform, x0, y0, z0, x1, y1, z1, color, width, style, afterTerrain
            );
        }

        void clear() {
            transform = null;
            style = null;
            active = false;
        }
    }

    private static final class NameTagGlyphSink implements FormattedCharSink {
        private boolean active;

        @Override
        public boolean accept(int index, Style style, int codepoint) {
            int flags = (style.isBold() ? 1 : 0)
                    | (style.isItalic() ? 1 << 1 : 0)
                    | (style.isUnderlined() ? 1 << 2 : 0)
                    | (style.isStrikethrough() ? 1 << 3 : 0)
                    | (style.isObfuscated() ? 1 << 4 : 0);
            int textColor = style.getColor() == null ? -1 : style.getColor().getValue();
            int shadowColor = style.getShadowColor() == null
                    ? Integer.MIN_VALUE : style.getShadowColor();
            return McAuthorityObservers.recordTransientNameTagGlyph(
                    codepoint, textColor, shadowColor, style.getFont().hashCode(), flags
            );
        }
    }
}

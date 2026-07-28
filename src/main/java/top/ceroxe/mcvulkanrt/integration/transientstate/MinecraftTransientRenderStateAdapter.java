package top.ceroxe.mcvulkanrt.integration.transientstate;

import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.client.renderer.state.level.WorldBorderRenderState;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import org.joml.Matrix4fc;
import org.joml.Quaternionfc;
import net.minecraft.core.Direction;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import top.ceroxe.mcvulkanrt.integration.actor.RtEntityRenderStateIdentityCarrier;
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
    private static int currentEntityId = -1;
    private static final ThreadLocal<OutlineEdgeConsumer> OUTLINE_EDGES =
            ThreadLocal.withInitial(OutlineEdgeConsumer::new);
    private static final ThreadLocal<NameTagGlyphSink> NAME_TAG_GLYPHS =
            ThreadLocal.withInitial(NameTagGlyphSink::new);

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
                    border.minX, border.maxX, border.minZ, border.maxZ, border.tint, border.alpha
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
            McAuthorityObservers.recordTransientBlockBreaking(
                    breaking.blockPos().asLong(), Block.getId(breaking.blockState()), breaking.progress()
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
            boolean translucent, int atlasLocationHash,
            float x, float y, float z,
            float rotationX, float rotationY, float rotationZ, float rotationW,
            float scale, float u0, float u1, float v0, float v1,
            int argb, int packedLight
    ) {
        if (!capturingFrame) return;
        McAuthorityObservers.recordTransientParticle(
                translucent, atlasLocationHash, x, y, z,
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
        McAuthorityObservers.recordTransientFire(
                poseStack.last().pose(), rotation,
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

    public static void recordMovingBlock(
            PoseStack poseStack, MovingBlockRenderState state, int outlineColor
    ) {
        if (!capturingFrame || !worldSubmitScope) return;
        var lighting = state.cardinalLighting;
        McAuthorityObservers.recordTransientMovingBlock(
                poseStack.last().pose(), state.blockPos.asLong(), state.randomSeedPos.asLong(),
                Block.getId(state.blockState), LightCoordsUtil.getLightCoords(state, state.blockPos),
                outlineColor,
                state.getBlockTint(state.blockPos, BiomeColors.GRASS_COLOR_RESOLVER),
                state.getBlockTint(state.blockPos, BiomeColors.FOLIAGE_COLOR_RESOLVER),
                state.getBlockTint(state.blockPos, BiomeColors.DRY_FOLIAGE_COLOR_RESOLVER),
                state.getBlockTint(state.blockPos, BiomeColors.WATER_COLOR_RESOLVER),
                lighting.down(), lighting.up(), lighting.north(), lighting.south(),
                lighting.west(), lighting.east()
        );
    }

    public static void recordBlockOutline(
            PoseStack poseStack, VoxelShape shape, int color, float width, boolean afterTerrain
    ) {
        if (!capturingFrame || !worldSubmitScope) return;
        OutlineEdgeConsumer consumer = OUTLINE_EDGES.get();
        if (consumer.active) {
            McAuthorityObservers.markTransientStateFailure();
            return;
        }
        consumer.configure(poseStack.last().pose(), color, width, afterTerrain);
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
        capturingFrame = false;
        McAuthorityObservers.endTransientFrame();
    }

    /** Cancels only a genuinely open half-frame; normal submit completion already published it. */
    public static void abortFrame() {
        if (!capturingFrame) return;
        if (worldSubmitScope) worldSubmitScope = false;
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

    private static final class OutlineEdgeConsumer implements Shapes.DoubleLineConsumer {
        private Matrix4fc transform;
        private int color;
        private float width;
        private boolean afterTerrain;
        private boolean active;

        void configure(Matrix4fc transform, int color, float width, boolean afterTerrain) {
            this.transform = transform;
            this.color = color;
            this.width = width;
            this.afterTerrain = afterTerrain;
            active = true;
        }

        @Override
        public void consume(double x0, double y0, double z0, double x1, double y1, double z1) {
            McAuthorityObservers.recordTransientBlockOutlineEdge(
                    transform, x0, y0, z0, x1, y1, z1, color, width, afterTerrain
            );
        }

        void clear() {
            transform = null;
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

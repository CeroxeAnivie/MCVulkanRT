package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.gui.Font;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaternionf;

import java.util.List;
import java.util.ArrayList;

/**
 * RT-owned replacement for Minecraft's feature-phase collector.
 *
 * <p>On an active RT frame, model submission is still the authoritative place
 * where vanilla evaluates hierarchy, animation, render type, light, tint, and
 * texture state. Creating {@code SubmitNodeCollection} feature phases only to
 * discard them after capture, however, duplicates the complete raster-side
 * allocation graph. This singleton keeps the model boundary intact and sends
 * it directly to the RT capture session. Feature submissions that carry unique
 * vanilla material semantics, including shadows, text, flames, outlines, block
 * models, custom geometry, leashes, and gizmos, are translated at this same
 * boundary so no deferred raster node remains authoritative. Its preallocated
 * order views retain vanilla pass identity without mutable per-frame state or
 * retaining Minecraft render states across frames.</p>
 */
public final class RtModelCaptureSubmitCollector implements SubmitNodeCollector {
    private static final int MIN_ORDER = -128;
    private static final int MAX_ORDER = 127;
    private static final RtModelCaptureSubmitCollector[] ORDERED = createOrderedCollectors();
    public static final RtModelCaptureSubmitCollector INSTANCE = ORDERED[-MIN_ORDER];

    private final int order;

    private RtModelCaptureSubmitCollector(int order) {
        this.order = order;
    }

    @Override
    public SubmitNodeCollector order(int order) {
        if (order < MIN_ORDER || order > MAX_ORDER) {
            throw new IllegalArgumentException("vanilla submit order must fit signed 8-bit RT pass identity");
        }
        return ORDERED[order - MIN_ORDER];
    }

    @Override
    public void submitShadow(PoseStack poseStack, float radius, List<EntityRenderState.ShadowPiece> pieces) {
        VanillaSubmitCaptureContext.captureShadow(order, poseStack, radius, pieces);
    }

    @Override
    public void submitNameTag(
            PoseStack poseStack,
            Vec3 nameTagAttachment,
            int offset,
            Component name,
            boolean seeThrough,
            int lightCoords,
            CameraRenderState camera
    ) {
        if (nameTagAttachment == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        poseStack.pushPose();
        try {
            poseStack.translate(nameTagAttachment.x, nameTagAttachment.y + 0.5D, nameTagAttachment.z);
            poseStack.mulPose(camera.orientation);
            poseStack.scale(0.025F, -0.025F, 0.025F);
            float x = -minecraft.font.width(name) / 2.0F;
            int backgroundColor = ARGB.color(
                    minecraft.gameRenderer.gameRenderState().optionsRenderState.getBackgroundOpacity(0.25F),
                    0xFF00_0000
            );
            if (seeThrough) {
                VanillaSubmitCaptureContext.captureText(
                        order,
                        VanillaSubmitCaptureContext.TextSubmissionKind.NAME_TAG_EMISSIVE,
                        poseStack,
                        name.getVisualOrderText(),
                        x,
                        offset,
                        false,
                        Font.DisplayMode.NORMAL,
                        LightCoordsUtil.lightCoordsWithEmission(lightCoords, 2),
                        0xFFFF_FFFF,
                        0,
                        0
                );
                VanillaSubmitCaptureContext.captureText(
                        order,
                        VanillaSubmitCaptureContext.TextSubmissionKind.NAME_TAG_SEE_THROUGH,
                        poseStack,
                        name.getVisualOrderText(),
                        x,
                        offset,
                        false,
                        Font.DisplayMode.SEE_THROUGH,
                        lightCoords,
                        0x80FF_FFFF,
                        backgroundColor,
                        0
                );
            } else {
                VanillaSubmitCaptureContext.captureText(
                        order,
                        VanillaSubmitCaptureContext.TextSubmissionKind.NAME_TAG_NORMAL,
                        poseStack,
                        name.getVisualOrderText(),
                        x,
                        offset,
                        false,
                        Font.DisplayMode.NORMAL,
                        lightCoords,
                        0x80FF_FFFF,
                        backgroundColor,
                        0
                );
            }
        } finally {
            poseStack.popPose();
        }
    }

    @Override
    public void submitText(
            PoseStack poseStack,
            float x,
            float y,
            FormattedCharSequence string,
            boolean dropShadow,
            Font.DisplayMode displayMode,
            int lightCoords,
            int color,
            int backgroundColor,
            int outlineColor
    ) {
        VanillaSubmitCaptureContext.captureText(
                order,
                VanillaSubmitCaptureContext.TextSubmissionKind.TEXT,
                poseStack,
                string,
                x,
                y,
                dropShadow,
                displayMode,
                lightCoords,
                color,
                backgroundColor,
                outlineColor
        );
    }

    @Override
    public void submitFlame(PoseStack poseStack, EntityRenderState renderState, Quaternionf rotation) {
        VanillaSubmitCaptureContext.captureFlame(
                order,
                poseStack,
                renderState,
                rotation.x,
                rotation.y,
                rotation.z,
                rotation.w
        );
    }

    @Override
    public void submitLeash(PoseStack poseStack, EntityRenderState.LeashState leashState) {
        VanillaSubmitCaptureContext.captureLeash(order, poseStack, leashState);
    }

    @Override
    public <S> void submitModel(
            Model<? super S> model,
            S state,
            PoseStack poseStack,
            RenderType renderType,
            int lightCoords,
            int overlayCoords,
            int tintedColor,
            TextureAtlasSprite sprite,
            int outlineColor,
            ModelFeatureRenderer.CrumblingOverlay crumblingOverlay
    ) {
        VanillaSubmitCaptureContext.captureModel(
                order,
                model,
                state,
                poseStack,
                renderType,
                lightCoords,
                overlayCoords,
                tintedColor,
                sprite,
                outlineColor,
                crumblingOverlay
        );
    }

    @Override
    public void submitMovingBlock(PoseStack poseStack, MovingBlockRenderState movingBlockRenderState, int outlineColor) {
        BlockStateModel model = Minecraft.getInstance().getModelManager().getBlockStateModelSet()
                .get(movingBlockRenderState.blockState);
        ArrayList<BlockStateModelPart> parts = new ArrayList<>();
        model.collectParts(
                RandomSource.create(movingBlockRenderState.blockState.getSeed(movingBlockRenderState.randomSeedPos)),
                parts
        );
        VanillaSubmitCaptureContext.captureSubmittedItem(
                order,
                VanillaSubmitCaptureContext.ItemSubmissionKind.MOVING_BLOCK,
                poseStack,
                ItemDisplayContext.NONE,
                0x00F0_00F0,
                ItemStackRenderState.LayerRenderState.EMPTY_TINTS,
                collectBlockModelQuads(parts),
                ItemStackRenderState.FoilType.NONE
        );
    }

    @Override
    public void submitBlockModel(
            PoseStack poseStack,
            RenderType renderType,
            List<BlockStateModelPart> modelParts,
            int[] tintLayers,
            int lightCoords,
            int overlayCoords,
            int outlineColor
    ) {
        if (renderType.isOutline()) {
            return;
        }
        VanillaSubmitCaptureContext.captureSubmittedItem(
                order,
                VanillaSubmitCaptureContext.ItemSubmissionKind.BLOCK_MODEL,
                poseStack,
                ItemDisplayContext.NONE,
                lightCoords,
                tintLayers,
                collectBlockModelQuads(modelParts),
                ItemStackRenderState.FoilType.NONE
        );
    }

    @Override
    public void submitBreakingBlockModel(PoseStack poseStack, List<BlockStateModelPart> parts, int progress) {
        /* Terrain remains in its resident BLAS; LevelRenderState publishes the same-surface decal fact. */
    }

    @Override
    public void submitShapeOutline(
            PoseStack poseStack,
            VoxelShape shape,
            RenderType renderType,
            int color,
            float width,
            boolean afterTerrain
    ) {
        VanillaSubmitCaptureContext.captureShapeOutline(order, afterTerrain, poseStack, shape, color, width);
    }

    @Override
    public void submitItem(
            PoseStack poseStack,
            ItemDisplayContext displayContext,
            int lightCoords,
            int overlayCoords,
            int outlineColor,
            int[] tintLayers,
            List<BakedQuad> quads,
            ItemStackRenderState.FoilType foilType
    ) {
        VanillaSubmitCaptureContext.captureSubmittedItem(
                order,
                VanillaSubmitCaptureContext.ItemSubmissionKind.ITEM,
                poseStack,
                displayContext,
                lightCoords,
                tintLayers,
                quads,
                foilType
        );
    }

    @Override
    public void submitCustomGeometry(
            PoseStack poseStack,
            RenderType renderType,
            SubmitNodeCollector.CustomGeometryRenderer customGeometryRenderer
    ) {
        VanillaSubmitCaptureContext.captureCustomGeometry(order, poseStack, renderType, customGeometryRenderer);
    }

    @Override
    public void submitQuadParticleGroup(QuadParticleRenderState particles) {
    }

    @Override
    public void submitGizmoPrimitives(DrawableGizmoPrimitives.Group group, CameraRenderState camera, boolean onTop) {
        for (DrawableGizmoPrimitives.Line line : group.lines()) {
            VanillaSubmitCaptureContext.captureGizmoLine(
                    order,
                    line.start(),
                    line.end(),
                    line.color(),
                    line.width()
            );
        }
        for (DrawableGizmoPrimitives.Point point : group.points()) {
            VanillaSubmitCaptureContext.captureGizmoPoint(order, point.pos(), point.color(), point.size());
        }
        for (DrawableGizmoPrimitives.Quad quad : group.quads()) {
            VanillaSubmitCaptureContext.captureGizmoQuad(
                    order,
                    quad.a(),
                    quad.b(),
                    quad.c(),
                    quad.d(),
                    quad.color()
            );
        }
        for (DrawableGizmoPrimitives.TriangleFan fan : group.triangleFans()) {
            VanillaSubmitCaptureContext.captureGizmoFan(order, fan.points(), fan.color());
        }
        for (DrawableGizmoPrimitives.Text text : group.texts()) {
            PoseStack textPose = new PoseStack();
            textPose.translate(text.pos().x, text.pos().y, text.pos().z);
            textPose.scale(text.style().scale(), text.style().scale(), text.style().scale());
            float left = (float) text.style().adjustLeft().orElse(0.0D);
            VanillaSubmitCaptureContext.captureText(
                    order,
                    VanillaSubmitCaptureContext.TextSubmissionKind.GIZMO_TEXT,
                    textPose,
                    FormattedCharSequence.forward(text.text(), Style.EMPTY),
                    left,
                    0.0F,
                    false,
                    Font.DisplayMode.NORMAL,
                    0x00F0_00F0,
                    text.style().color(),
                    0,
                    0
            );
        }
    }

    private static List<BakedQuad> collectBlockModelQuads(List<BlockStateModelPart> modelParts) {
        ArrayList<BakedQuad> quads = new ArrayList<>();
        for (BlockStateModelPart modelPart : modelParts) {
            for (Direction direction : Direction.values()) {
                quads.addAll(modelPart.getQuads(direction));
            }
            quads.addAll(modelPart.getQuads(null));
        }
        return List.copyOf(quads);
    }

    private static RtModelCaptureSubmitCollector[] createOrderedCollectors() {
        RtModelCaptureSubmitCollector[] collectors = new RtModelCaptureSubmitCollector[MAX_ORDER - MIN_ORDER + 1];
        for (int order = MIN_ORDER; order <= MAX_ORDER; order++) {
            collectors[order - MIN_ORDER] = new RtModelCaptureSubmitCollector(order);
        }
        return collectors;
    }
}

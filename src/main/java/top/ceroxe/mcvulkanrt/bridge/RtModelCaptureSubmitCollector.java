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
 * it directly to the RT capture session. All other feature node categories are
 * intentionally ignored because the RT world path has separate ownership for
 * them or does not yet render them. It has no mutable per-frame state, so it
 * cannot retain Minecraft render states across frames.</p>
 */
public enum RtModelCaptureSubmitCollector implements SubmitNodeCollector {
    INSTANCE;

    @Override
    public SubmitNodeCollector order(int order) {
        return this;
    }

    @Override
    public void submitShadow(PoseStack poseStack, float radius, List<EntityRenderState.ShadowPiece> pieces) {
        for (EntityRenderState.ShadowPiece piece : pieces) {
            poseStack.pushPose();
            try {
                poseStack.translate(piece.relativeX(), piece.relativeY(), piece.relativeZ());
                int alpha = Math.max(0, Math.min(255, Math.round(piece.alpha() * 255.0F)));
                VanillaSubmitCaptureContext.captureShapeOutline(
                        poseStack,
                        piece.shapeBelow(),
                        alpha << 24,
                        Math.max(0.01F, radius * 0.02F)
                );
            } finally {
                poseStack.popPose();
            }
        }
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
        VanillaSubmitCaptureContext.captureText(
                poseStack,
                name.getVisualOrderText(),
                0.0F,
                offset,
                false,
                seeThrough ? Font.DisplayMode.SEE_THROUGH : Font.DisplayMode.NORMAL,
                lightCoords,
                0xFFFF_FFFF
        );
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
        VanillaSubmitCaptureContext.captureText(poseStack, string, x, y, dropShadow, displayMode, lightCoords, color);
    }

    @Override
    public void submitFlame(PoseStack poseStack, EntityRenderState renderState, Quaternionf rotation) {
        VanillaSubmitCaptureContext.captureFlame(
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
        VanillaSubmitCaptureContext.captureLeash(leashState);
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
        if (!renderType.isOutline()) {
            VanillaSubmitCaptureContext.captureModel(model, state, poseStack, renderType, lightCoords, tintedColor, sprite);
        }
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
        VanillaSubmitCaptureContext.captureSubmittedItem(
                poseStack,
                ItemDisplayContext.NONE,
                0x00F0_00F0,
                ItemStackRenderState.LayerRenderState.EMPTY_TINTS,
                collectBlockModelQuads(parts),
                ItemStackRenderState.FoilType.NONE
        );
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
        VanillaSubmitCaptureContext.captureShapeOutline(poseStack, shape, color, width);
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
        VanillaSubmitCaptureContext.captureCustomGeometry(poseStack, renderType, customGeometryRenderer);
    }

    @Override
    public void submitQuadParticleGroup(QuadParticleRenderState particles) {
    }

    @Override
    public void submitGizmoPrimitives(DrawableGizmoPrimitives.Group group, CameraRenderState camera, boolean onTop) {
        for (DrawableGizmoPrimitives.Line line : group.lines()) {
            VanillaSubmitCaptureContext.captureGizmoLine(line.start(), line.end(), line.color(), line.width());
        }
        for (DrawableGizmoPrimitives.Point point : group.points()) {
            VanillaSubmitCaptureContext.captureGizmoPoint(point.pos(), point.color(), point.size());
        }
        for (DrawableGizmoPrimitives.Quad quad : group.quads()) {
            VanillaSubmitCaptureContext.captureGizmoQuad(quad.a(), quad.b(), quad.c(), quad.d(), quad.color());
        }
        for (DrawableGizmoPrimitives.TriangleFan fan : group.triangleFans()) {
            VanillaSubmitCaptureContext.captureGizmoFan(fan.points(), fan.color());
        }
        for (DrawableGizmoPrimitives.Text text : group.texts()) {
            PoseStack textPose = new PoseStack();
            textPose.translate(text.pos().x, text.pos().y, text.pos().z);
            textPose.scale(text.style().scale(), text.style().scale(), text.style().scale());
            float left = (float) text.style().adjustLeft().orElse(0.0D);
            VanillaSubmitCaptureContext.captureText(
                    textPose,
                    FormattedCharSequence.forward(text.text(), Style.EMPTY),
                    left,
                    0.0F,
                    false,
                    Font.DisplayMode.NORMAL,
                    0x00F0_00F0,
                    text.style().color()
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
}

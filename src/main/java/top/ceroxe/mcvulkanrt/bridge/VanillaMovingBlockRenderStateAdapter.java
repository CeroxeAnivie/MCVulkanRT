package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.util.LightCoordsUtil;
import org.joml.Matrix4f;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAsset;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtBlendMode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Captures Minecraft's final moving-block tessellation as renderer-owned RT geometry.
 *
 * <p>A moving block is neither an item nor a static section. Falling blocks and piston
 * payloads are tessellated by {@link ModelBlockRenderer} against a
 * {@link MovingBlockRenderState}; that boundary owns model-part randomization, block
 * offsets, biome tint, AO/directional shade, packed light, and render layer selection.
 * Capturing the final emitted quads keeps those semantics while leaving the pose as a
 * TLAS instance transform, so animation changes never rebuild the BLAS.</p>
 */
final class VanillaMovingBlockRenderStateAdapter {
    private VanillaMovingBlockRenderStateAdapter() {
    }

    static Capture capture(
            PoseStack poseStack,
            MovingBlockRenderState state,
            int outlineColor
    ) {
        Objects.requireNonNull(poseStack, "poseStack");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(state.blockState, "moving block state");
        Objects.requireNonNull(state.blockPos, "moving block position");
        Objects.requireNonNull(state.randomSeedPos, "moving block random seed position");

        Minecraft minecraft = Objects.requireNonNull(Minecraft.getInstance(), "minecraft");
        BlockStateModel model = minecraft.getModelManager().getBlockStateModelSet().get(state.blockState);
        boolean ambientOcclusion = minecraft.options.ambientOcclusion().get();
        boolean forceOpaque = ModelBlockRenderer.forceOpaque(
                minecraft.options.cutoutLeaves().get(),
                state.blockState
        );
        ModelBlockRenderer renderer = new ModelBlockRenderer(
                ambientOcclusion,
                false,
                minecraft.getBlockColors()
        );
        ArrayList<EmittedQuad> emitted = new ArrayList<>();
        renderer.tesselateBlock(
                (offsetX, offsetY, offsetZ, quad, instance) -> emitted.add(
                        captureQuad(offsetX, offsetY, offsetZ, quad, instance)
                ),
                0.0F,
                0.0F,
                0.0F,
                state,
                state.blockPos,
                state.blockState,
                model,
                state.blockState.getSeed(state.randomSeedPos)
        );
        return buildCapture(poseStack, emitted, forceOpaque, outlineColor);
    }

    private static EmittedQuad captureQuad(
            float offsetX,
            float offsetY,
            float offsetZ,
            BakedQuad quad,
            QuadInstance instance
    ) {
        float[] positions = VanillaMaterialExtractor.dynamicMeshQuadPositions(quad);
        for (int vertex = 0; vertex < BakedQuad.VERTEX_COUNT; vertex++) {
            int offset = vertex * 3;
            positions[offset] += offsetX;
            positions[offset + 1] += offsetY;
            positions[offset + 2] += offsetZ;
        }
        return new EmittedQuad(
                positions,
                VanillaMaterialExtractor.dynamicMeshFaceData(quad),
                averageVertexColor(instance),
                brightestVertexLight(instance)
        );
    }

    /** Package-private pure assembly boundary used by the topology/material regression. */
    static Capture buildCapture(
            PoseStack poseStack,
            List<EmittedQuad> emitted,
            boolean forceOpaque,
            int outlineColor
    ) {
        Objects.requireNonNull(poseStack, "poseStack");
        List<EmittedQuad> quads = List.copyOf(Objects.requireNonNull(emitted, "emitted"));
        if (quads.isEmpty()) {
            return null;
        }

        float[] positions = new float[Math.multiplyExact(quads.size(), 12)];
        int[] indices = new int[Math.multiplyExact(quads.size(), 6)];
        ArrayList<DynamicMeshAsset.Face> faces = new ArrayList<>(quads.size());
        ArrayList<DynamicMeshInstance.FaceMaterial> materials = new ArrayList<>(quads.size());
        int skyLight = 0;
        int blockLight = 0;
        int outlineRgba8 = outlineColor == 0 ? 0 : argbToRgba8(outlineColor);

        for (int faceIndex = 0; faceIndex < quads.size(); faceIndex++) {
            EmittedQuad emittedQuad = quads.get(faceIndex);
            System.arraycopy(emittedQuad.positions(), 0, positions, faceIndex * 12, 12);
            int vertexBase = faceIndex * 4;
            int indexBase = faceIndex * 6;
            indices[indexBase] = vertexBase;
            indices[indexBase + 1] = vertexBase + 1;
            indices[indexBase + 2] = vertexBase + 2;
            indices[indexBase + 3] = vertexBase;
            indices[indexBase + 4] = vertexBase + 2;
            indices[indexBase + 5] = vertexBase + 3;

            VanillaMaterialExtractor.DynamicMeshFaceData face = emittedQuad.face();
            /*
             * QuadInstance colors already contain vanilla biome tint and the
             * AO/directional multiplier. Store their per-face mean as the RT
             * texture multiplier and disable a second directional shade pass.
             * The current dynamic material ABI is face-granular; this retains
             * exact chroma and mean energy without pretending four vertex AO
             * samples can be represented losslessly by one word.
             */
            faces.add(new DynamicMeshAsset.Face(face.directionOrdinal(), false));
            boolean translucent = !forceOpaque && face.translucent();
            materials.add(new DynamicMeshInstance.FaceMaterial(
                    face.textureId(),
                    face.uv0(),
                    face.uv1(),
                    face.uv2(),
                    face.uv3(),
                    emittedQuad.tintRgba8(),
                    true,
                    !forceOpaque && face.alphaCutout(),
                    translucent ? RtBlendMode.TRANSLUCENT : RtBlendMode.OPAQUE,
                    face.lightEmission(),
                    0,
                    outlineRgba8,
                    false,
                    false,
                    DynamicMeshInstance.FaceMaterial.NO_OVERLAY_COORDS
            ));
            skyLight = Math.max(skyLight, LightCoordsUtil.sky(emittedQuad.packedLight()));
            blockLight = Math.max(blockLight, LightCoordsUtil.block(emittedQuad.packedLight()));
        }

        VanillaFeatureGeometryExtractor.GeometryKey geometry =
                new VanillaFeatureGeometryExtractor.GeometryKey(positions, indices, faces);
        VanillaFeatureGeometryExtractor.CapturedMesh mesh = new VanillaFeatureGeometryExtractor.CapturedMesh(
                geometry,
                affine(new Matrix4f(poseStack.last().pose())),
                materials
        );
        return new Capture(mesh, LightCoordsUtil.pack(blockLight, skyLight));
    }

    private static int averageVertexColor(QuadInstance instance) {
        int alpha = 0;
        int red = 0;
        int green = 0;
        int blue = 0;
        for (int vertex = 0; vertex < BakedQuad.VERTEX_COUNT; vertex++) {
            int argb = instance.getColor(vertex);
            alpha += (argb >>> 24) & 0xFF;
            red += (argb >>> 16) & 0xFF;
            green += (argb >>> 8) & 0xFF;
            blue += argb & 0xFF;
        }
        int averageArgb = ((alpha + 2) / 4) << 24
                | ((red + 2) / 4) << 16
                | ((green + 2) / 4) << 8
                | ((blue + 2) / 4);
        return argbToRgba8(averageArgb);
    }

    private static int brightestVertexLight(QuadInstance instance) {
        int skyLight = 0;
        int blockLight = 0;
        for (int vertex = 0; vertex < BakedQuad.VERTEX_COUNT; vertex++) {
            int packedLight = instance.getLightCoords(vertex);
            skyLight = Math.max(skyLight, LightCoordsUtil.sky(packedLight));
            blockLight = Math.max(blockLight, LightCoordsUtil.block(packedLight));
        }
        return LightCoordsUtil.pack(blockLight, skyLight);
    }

    private static DynamicMeshInstance.AffineTransform affine(Matrix4f matrix) {
        return new DynamicMeshInstance.AffineTransform(
                matrix.m00(), matrix.m10(), matrix.m20(), matrix.m30(),
                matrix.m01(), matrix.m11(), matrix.m21(), matrix.m31(),
                matrix.m02(), matrix.m12(), matrix.m22(), matrix.m32()
        );
    }

    private static int argbToRgba8(int argb) {
        return ((argb >>> 16) & 0xFF)
                | (((argb >>> 8) & 0xFF) << 8)
                | ((argb & 0xFF) << 16)
                | (argb & 0xFF00_0000);
    }

    record Capture(VanillaFeatureGeometryExtractor.CapturedMesh mesh, int packedLight) {
        Capture {
            mesh = Objects.requireNonNull(mesh, "mesh");
        }
    }

    record EmittedQuad(
            float[] positions,
            VanillaMaterialExtractor.DynamicMeshFaceData face,
            int tintRgba8,
            int packedLight
    ) {
        EmittedQuad {
            positions = Arrays.copyOf(Objects.requireNonNull(positions, "positions"), positions.length);
            face = Objects.requireNonNull(face, "face");
            if (positions.length != 12) {
                throw new IllegalArgumentException("moving block quad must contain four XYZ positions");
            }
        }

        @Override
        public float[] positions() {
            return Arrays.copyOf(positions, positions.length);
        }
    }
}

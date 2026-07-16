package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import top.ceroxe.mcvulkanrt.bridge.material.RtRuntimeTextureMirror;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialPass;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAsset;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtBlendMode;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;
import top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/** Converts vanilla feature submissions into immutable renderer-owned mesh facts. */
final class VanillaFeatureGeometryExtractor {
    private static final int FULL_BRIGHT_LIGHT = 0x00F0_00F0;

    private VanillaFeatureGeometryExtractor() {
    }

    static void captureFlame(
            PoseStack poseStack,
            EntityRenderState state,
            float rotationX,
            float rotationY,
            float rotationZ,
            float rotationW,
            MeshSink sink
    ) {
        Objects.requireNonNull(poseStack, "poseStack");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(sink, "sink");
        float scale = state.boundingBoxWidth * 1.4F;
        if (!Float.isFinite(scale) || scale <= 0.0F || state.boundingBoxHeight <= 0.0F) {
            return;
        }
        TextureAtlasSprite fire0 = Minecraft.getInstance().getAtlasManager().get(ModelBakery.FIRE_0);
        TextureAtlasSprite fire1 = Minecraft.getInstance().getAtlasManager().get(ModelBakery.FIRE_1);
        Matrix4f transformMatrix = new Matrix4f(poseStack.last().pose())
                .scale(scale)
                .rotate(new Quaternionf(rotationX, rotationY, rotationZ, rotationW));
        float remainingHeight = state.boundingBoxHeight / scale;
        transformMatrix.translate(0.0F, 0.0F, 0.3F - (int) remainingHeight * 0.02F);
        float halfWidth = 0.5F;
        float yOffset = 0.0F;
        float zOffset = 0.0F;
        int layer = 0;
        int lightCoords = LightCoordsUtil.withBlock(state.lightCoords, 15);
        while (remainingHeight > 0.0F) {
            TextureAtlasSprite sprite = (layer & 1) == 0 ? fire0 : fire1;
            boolean mirrored = (layer / 2 & 1) == 0;
            float u0 = mirrored ? 1.0F : 0.0F;
            float u1 = mirrored ? 0.0F : 1.0F;
            VanillaMaterialPass material = VanillaModelMaterialResolver
                    .resolve(RenderTypes.entityCutoutCull(Sheets.BLOCKS_MAPPER.sheet()), sprite, -1)
                    .orElseThrow(() -> new IllegalStateException("vanilla fire material did not resolve"));
            MeshBuilder vertices = new MeshBuilder();
            addVertex(vertices, -halfWidth, -yOffset, zOffset, 255, 255, 255, 255, u1, 1.0F);
            addVertex(vertices, halfWidth, -yOffset, zOffset, 255, 255, 255, 255, u0, 1.0F);
            addVertex(vertices, halfWidth, 1.4F - yOffset, zOffset, 255, 255, 255, 255, u0, 0.0F);
            addVertex(vertices, -halfWidth, 1.4F - yOffset, zOffset, 255, 255, 255, 255, u1, 0.0F);
            sink.accept(vertices.toMesh(PrimitiveTopology.QUADS, affine(transformMatrix), material), lightCoords);
            remainingHeight -= 0.45F;
            yOffset -= 0.45F;
            halfWidth *= 0.9F;
            zOffset -= 0.03F;
            layer++;
        }
    }

    static void captureShadow(PoseStack poseStack, float radius, List<EntityRenderState.ShadowPiece> pieces,
                              MeshSink sink) {
        Objects.requireNonNull(poseStack, "poseStack");
        Objects.requireNonNull(pieces, "pieces");
        Objects.requireNonNull(sink, "sink");
        if (radius <= 0.0F || pieces.isEmpty()) {
            return;
        }
        RenderType renderType = RenderTypes.entityShadow(
                Identifier.withDefaultNamespace("textures/misc/shadow.png")
        );
        VanillaMaterialPass material = VanillaModelMaterialResolver
                .resolve(renderType, null, -1)
                .orElseThrow(() -> new IllegalStateException("vanilla shadow material did not resolve"));
        MeshBuilder vertices = new MeshBuilder();
        for (EntityRenderState.ShadowPiece piece : pieces) {
            AABB bounds = piece.shapeBelow().bounds();
            float x0 = piece.relativeX() + (float) bounds.minX;
            float x1 = piece.relativeX() + (float) bounds.maxX;
            float y = piece.relativeY() + (float) bounds.minY;
            float z0 = piece.relativeZ() + (float) bounds.minZ;
            float z1 = piece.relativeZ() + (float) bounds.maxZ;
            float u0 = -x0 / (2.0F * radius) + 0.5F;
            float u1 = -x1 / (2.0F * radius) + 0.5F;
            float v0 = -z0 / (2.0F * radius) + 0.5F;
            float v1 = -z1 / (2.0F * radius) + 0.5F;
            int alpha = Math.max(0, Math.min(255, Math.round(piece.alpha() * 255.0F)));
            addVertex(vertices, x0, y, z0, 255, 255, 255, alpha, u0, v0);
            addVertex(vertices, x0, y, z1, 255, 255, 255, alpha, u0, v1);
            addVertex(vertices, x1, y, z1, 255, 255, 255, alpha, u1, v1);
            addVertex(vertices, x1, y, z0, 255, 255, 255, alpha, u1, v0);
        }
        sink.accept(vertices.toMesh(PrimitiveTopology.QUADS, affine(poseStack.last().pose()), material),
                FULL_BRIGHT_LIGHT);
    }

    static CapturedGeometry captureCustomGeometry(
            PoseStack poseStack,
            RenderType renderType,
            SubmitNodeCollector.CustomGeometryRenderer renderer
    ) {
        Objects.requireNonNull(poseStack, "poseStack");
        Objects.requireNonNull(renderType, "renderType");
        Objects.requireNonNull(renderer, "renderer");
        if (renderType.isOutline()) {
            return null;
        }
        PoseStack localPoseStack = new PoseStack();
        VanillaMaterialPass material = VanillaModelMaterialResolver
                .resolve(renderType, null, -1)
                .orElseGet(() -> untexturedMaterial(renderType.hasBlending()));
        return captureGeometry(
                renderType.primitiveTopology(),
                affine(poseStack.last().pose()),
                material,
                vertices -> renderer.render(localPoseStack.last().copy(), vertices)
        );
    }

    static CapturedGeometry captureGeometry(
            PrimitiveTopology topology,
            DynamicMeshInstance.AffineTransform transform,
            VanillaMaterialPass material,
            Consumer<VertexConsumer> writer
    ) {
        Objects.requireNonNull(writer, "writer");
        MeshBuilder vertices = new MeshBuilder();
        writer.accept(vertices);
        return vertices.toGeometry(topology, transform, material);
    }

    static CapturedLines captureLeash(PoseStack poseStack, EntityRenderState.LeashState state) {
        Objects.requireNonNull(poseStack, "poseStack");
        Objects.requireNonNull(state, "state");
        float deltaX = (float) (state.end.x - state.start.x);
        float deltaY = (float) (state.end.y - state.start.y);
        float deltaZ = (float) (state.end.z - state.start.z);
        float lengthSquared = deltaX * deltaX + deltaY * deltaY + deltaZ * deltaZ;
        if (!Float.isFinite(lengthSquared) || lengthSquared <= 1.0E-12F) {
            return null;
        }
        Matrix4f transform = new Matrix4f(poseStack.last().pose())
                .translate((float) state.offset.x, (float) state.offset.y, (float) state.offset.z);
        ArrayList<LineSegment> segments = new ArrayList<>(24);
        for (int step = 0; step < 24; step++) {
            float startProgress = step / 24.0F;
            float endProgress = (step + 1) / 24.0F;
            Vec3 start = leashPoint(deltaX, deltaY, deltaZ, startProgress, state.slack);
            Vec3 end = leashPoint(deltaX, deltaY, deltaZ, endProgress, state.slack);
            float colorModifier = step % 2 == 0 ? 1.0F : 0.7F;
            int rgba8 = rgba8(0.5F * colorModifier, 0.4F * colorModifier, 0.3F * colorModifier, 1.0F);
            int blockLight = (int) (state.startBlockLight
                    + (state.endBlockLight - state.startBlockLight) * startProgress);
            int skyLight = (int) (state.startSkyLight
                    + (state.endSkyLight - state.startSkyLight) * startProgress);
            segments.add(new LineSegment(start, end, 0.025F, rgba8, LightCoordsUtil.pack(blockLight, skyLight)));
        }
        return new CapturedLines(affine(transform), segments);
    }

    private static Vec3 leashPoint(float deltaX, float deltaY, float deltaZ, float progress, boolean slack) {
        float y = slack
                ? (deltaY > 0.0F
                        ? deltaY * progress * progress
                        : deltaY - deltaY * (1.0F - progress) * (1.0F - progress))
                : deltaY * progress;
        return new Vec3(deltaX * progress, y, deltaZ * progress);
    }

    static void captureText(
            PoseStack poseStack,
            FormattedCharSequence text,
            float x,
            float y,
            boolean dropShadow,
            Font.DisplayMode displayMode,
            int lightCoords,
            int color,
            int backgroundColor,
            int outlineColor,
            MeshSink sink
    ) {
        Objects.requireNonNull(poseStack, "poseStack");
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(displayMode, "displayMode");
        Objects.requireNonNull(sink, "sink");
        Font font = Minecraft.getInstance().font;
        DynamicMeshInstance.AffineTransform transform = affine(poseStack.last().pose());
        if (outlineColor == 0) {
            capturePreparedText(
                    font.prepareText(text, x, y, color, dropShadow, false, backgroundColor),
                    displayMode,
                    lightCoords,
                    transform,
                    sink
            );
            return;
        }
        capturePreparedText(
                font.prepare8xTextOutline(text, x, y, outlineColor),
                Font.DisplayMode.NORMAL,
                lightCoords,
                transform,
                sink
        );
        capturePreparedText(
                font.prepareText(text, x, y, color, false, false, 0),
                Font.DisplayMode.POLYGON_OFFSET,
                lightCoords,
                transform,
                sink
        );
    }

    static CapturedMesh captureGizmoQuad(Vec3 a, Vec3 b, Vec3 c, Vec3 d, int rgba8) {
        MeshBuilder vertices = new MeshBuilder();
        addGizmoVertex(vertices, a, rgba8);
        addGizmoVertex(vertices, b, rgba8);
        addGizmoVertex(vertices, c, rgba8);
        addGizmoVertex(vertices, d, rgba8);
        return vertices.toMesh(PrimitiveTopology.QUADS);
    }

    static CapturedMesh captureGizmoFan(Vec3[] points, int rgba8) {
        if (points == null || points.length < 3) {
            return null;
        }
        MeshBuilder vertices = new MeshBuilder();
        for (Vec3 point : points) {
            addGizmoVertex(vertices, point, rgba8);
        }
        return vertices.toMesh(PrimitiveTopology.TRIANGLE_FAN);
    }

    private static void capturePreparedText(
            Font.PreparedText preparedText,
            Font.DisplayMode displayMode,
            int lightCoords,
            DynamicMeshInstance.AffineTransform transform,
            MeshSink sink
    ) {
        preparedText.visit(new Font.GlyphVisitor() {
            @Override
            public void acceptRenderable(TextRenderable renderable) {
                RtRuntimeTextureMirror.RegisteredTexture texture =
                        RtRuntimeTextureMirror.publishFontTexture(renderable.textureView());
                RenderType renderType = renderable.renderType(displayMode);
                VanillaMaterialPass material = texture.textureId() != RtTextureCatalog.MISSING_TEXTURE_ID
                        ? VanillaModelMaterialResolver.materialPass(
                                renderType,
                                texture.textureId(),
                                texture.hasTransparentTexels(),
                                -1
                        )
                        : VanillaModelMaterialResolver.resolve(renderType, null, -1)
                                .orElseGet(() -> untexturedMaterial(renderType.hasBlending()));
                material = material.withAlwaysOnTop(displayMode == Font.DisplayMode.SEE_THROUGH);
                MeshBuilder vertices = new MeshBuilder();
                renderable.render(new Matrix4f(), vertices, lightCoords, false);
                sink.accept(vertices.toMesh(renderType.primitiveTopology(), transform, material), lightCoords);
            }
        });
    }

    private static void addVertex(
            MeshBuilder vertices,
            float x,
            float y,
            float z,
            int red,
            int green,
            int blue,
            int alpha,
            float u,
            float v
    ) {
        vertices.addVertex(x, y, z).setColor(red, green, blue, alpha).setUv(u, v);
    }

    private static void addGizmoVertex(MeshBuilder vertices, Vec3 point, int rgba8) {
        Objects.requireNonNull(point, "point");
        vertices.addVertex((float) point.x, (float) point.y, (float) point.z).setColor(
                rgba8 & 0xFF,
                (rgba8 >>> 8) & 0xFF,
                (rgba8 >>> 16) & 0xFF,
                (rgba8 >>> 24) & 0xFF
        );
    }

    private static int rgba8(float red, float green, float blue, float alpha) {
        return Math.round(red * 255.0F)
                | Math.round(green * 255.0F) << 8
                | Math.round(blue * 255.0F) << 16
                | Math.round(alpha * 255.0F) << 24;
    }

    private static DynamicMeshInstance.AffineTransform affine(Matrix4f matrix) {
        return new DynamicMeshInstance.AffineTransform(
                matrix.m00(), matrix.m10(), matrix.m20(), matrix.m30(),
                matrix.m01(), matrix.m11(), matrix.m21(), matrix.m31(),
                matrix.m02(), matrix.m12(), matrix.m22(), matrix.m32()
        );
    }

    private static VanillaMaterialPass untexturedMaterial(boolean translucent) {
        return new VanillaMaterialPass(
                RtTextureCatalog.MISSING_TEXTURE_ID,
                0xFFFF_FFFF,
                false,
                false,
                translucent ? RtBlendMode.TRANSLUCENT : RtBlendMode.OPAQUE,
                0,
                0,
                0,
                false,
                false,
                false,
                DynamicMeshInstance.FaceMaterial.NO_OVERLAY_COORDS,
                VanillaMaterialPass.UvTransform.identity()
        );
    }

    @FunctionalInterface
    interface MeshSink {
        void accept(CapturedMesh mesh, int packedLight);
    }

    record CapturedMesh(
            GeometryKey geometry,
            DynamicMeshInstance.AffineTransform transform,
            List<DynamicMeshInstance.FaceMaterial> faceMaterials
    ) implements CapturedGeometry {
        CapturedMesh {
            geometry = Objects.requireNonNull(geometry, "geometry");
            transform = Objects.requireNonNull(transform, "transform");
            faceMaterials = List.copyOf(Objects.requireNonNull(faceMaterials, "faceMaterials"));
        }
    }

    sealed interface CapturedGeometry permits CapturedMesh, CapturedLines {
    }

    record CapturedLines(
            DynamicMeshInstance.AffineTransform transform,
            List<LineSegment> segments
    ) implements CapturedGeometry {
        CapturedLines {
            transform = Objects.requireNonNull(transform, "transform");
            segments = List.copyOf(Objects.requireNonNull(segments, "segments"));
        }
    }

    record LineSegment(Vec3 start, Vec3 end, float radius, int rgba8, int packedLight) {
        LineSegment {
            start = Objects.requireNonNull(start, "start");
            end = Objects.requireNonNull(end, "end");
            if (!Float.isFinite(radius) || radius <= 0.0F) {
                throw new IllegalArgumentException("captured line radius must be finite and positive");
            }
        }
    }

    static final class GeometryKey {
        private final int[] positionBits;
        private final int[] indices;
        private final List<DynamicMeshAsset.Face> faces;
        private final int hashCode;

        GeometryKey(float[] positions, int[] indices, List<DynamicMeshAsset.Face> faces) {
            Objects.requireNonNull(positions, "positions");
            Objects.requireNonNull(indices, "indices");
            this.positionBits = new int[positions.length];
            for (int index = 0; index < positions.length; index++) {
                this.positionBits[index] = Float.floatToRawIntBits(positions[index]);
            }
            this.indices = Arrays.copyOf(indices, indices.length);
            this.faces = List.copyOf(Objects.requireNonNull(faces, "faces"));
            int hash = Arrays.hashCode(positionBits);
            hash = 31 * hash + Arrays.hashCode(this.indices);
            this.hashCode = 31 * hash + this.faces.hashCode();
        }

        DynamicMeshAsset createAsset(long assetId, long revision) {
            float[] positions = new float[positionBits.length];
            for (int index = 0; index < positionBits.length; index++) {
                positions[index] = Float.intBitsToFloat(positionBits[index]);
            }
            return new DynamicMeshAsset(assetId, revision, positions, indices, faces);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof GeometryKey that
                    && Arrays.equals(positionBits, that.positionBits)
                    && Arrays.equals(indices, that.indices)
                    && faces.equals(that.faces);
        }

        @Override
        public int hashCode() {
            return hashCode;
        }
    }

    private static final class MeshBuilder implements VertexConsumer {
        private final ArrayList<Vertex> vertices = new ArrayList<>();

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            vertices.add(new Vertex(x, y, z, 0xFFFF_FFFF, 0.0F, 0.0F, FULL_BRIGHT_LIGHT, 1.0F));
            return this;
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            return setRgba8(red | green << 8 | blue << 16 | alpha << 24);
        }

        @Override
        public VertexConsumer setColor(int argb) {
            return setRgba8(argbToRgba8(argb));
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            int index = lastVertexIndex();
            Vertex previous = vertices.get(index);
            vertices.set(index, new Vertex(
                    previous.x(), previous.y(), previous.z(), previous.rgba8(), u, v,
                    previous.packedLight(), previous.lineWidth()
            ));
            return this;
        }

        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override
        public VertexConsumer setUv2(int u, int v) {
            int index = lastVertexIndex();
            Vertex previous = vertices.get(index);
            vertices.set(index, new Vertex(
                    previous.x(), previous.y(), previous.z(), previous.rgba8(), previous.u(), previous.v(),
                    u & 0xFFFF | (v & 0xFFFF) << 16, previous.lineWidth()
            ));
            return this;
        }
        @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
        @Override
        public VertexConsumer setLineWidth(float width) {
            int index = lastVertexIndex();
            Vertex previous = vertices.get(index);
            vertices.set(index, new Vertex(
                    previous.x(), previous.y(), previous.z(), previous.rgba8(), previous.u(), previous.v(),
                    previous.packedLight(), width
            ));
            return this;
        }

        private VertexConsumer setRgba8(int rgba8) {
            int index = lastVertexIndex();
            Vertex previous = vertices.get(index);
            vertices.set(index, new Vertex(
                    previous.x(), previous.y(), previous.z(), rgba8, previous.u(), previous.v(),
                    previous.packedLight(), previous.lineWidth()
            ));
            return this;
        }

        private int lastVertexIndex() {
            if (vertices.isEmpty()) {
                throw new IllegalStateException("vertex attribute submitted before a vertex");
            }
            return vertices.size() - 1;
        }

        private CapturedMesh toMesh(PrimitiveTopology topology) {
            return toMesh(topology, DynamicMeshInstance.AffineTransform.identity(), untexturedMaterial(false));
        }

        private CapturedMesh toMesh(
                PrimitiveTopology topology,
                DynamicMeshInstance.AffineTransform transform,
                VanillaMaterialPass material
        ) {
            Objects.requireNonNull(topology, "topology");
            Objects.requireNonNull(transform, "transform");
            Objects.requireNonNull(material, "material");
            if (vertices.size() < topology.primitiveLength
                    || topology == PrimitiveTopology.LINES
                    || topology == PrimitiveTopology.DEBUG_LINES
                    || topology == PrimitiveTopology.DEBUG_LINE_STRIP
                    || topology == PrimitiveTopology.POINTS) {
                return null;
            }
            ArrayList<Integer> indices = new ArrayList<>();
            ArrayList<DynamicMeshAsset.Face> faces = new ArrayList<>();
            ArrayList<DynamicMeshInstance.FaceMaterial> materials = new ArrayList<>();
            if (topology == PrimitiveTopology.QUADS) {
                for (int base = 0; base + 3 < vertices.size(); base += 4) {
                    addQuad(indices, faces, materials, material, base, base + 1, base + 2, base + 3);
                }
            } else {
                int step = topology == PrimitiveTopology.TRIANGLES ? 3 : 1;
                for (int index = 2; index < vertices.size(); index += step) {
                    int first = topology == PrimitiveTopology.TRIANGLE_FAN ? 0 : index - 2;
                    addQuad(indices, faces, materials, material, first, index - 1, index, index);
                }
            }
            if (faces.isEmpty()) {
                return null;
            }
            float[] positions = new float[vertices.size() * 3];
            for (int index = 0; index < vertices.size(); index++) {
                Vertex vertex = vertices.get(index);
                positions[index * 3] = vertex.x();
                positions[index * 3 + 1] = vertex.y();
                positions[index * 3 + 2] = vertex.z();
            }
            int[] packedIndices = indices.stream().mapToInt(Integer::intValue).toArray();
            return new CapturedMesh(new GeometryKey(positions, packedIndices, faces), transform, materials);
        }

        private CapturedGeometry toGeometry(
                PrimitiveTopology topology,
                DynamicMeshInstance.AffineTransform transform,
                VanillaMaterialPass material
        ) {
            if (topology == PrimitiveTopology.LINES || topology == PrimitiveTopology.DEBUG_LINES) {
                return toLines(transform, 2);
            }
            if (topology == PrimitiveTopology.DEBUG_LINE_STRIP) {
                return toLines(transform, 1);
            }
            return toMesh(topology, transform, material);
        }

        private CapturedLines toLines(DynamicMeshInstance.AffineTransform transform, int stride) {
            if (vertices.size() < 2) {
                return null;
            }
            ArrayList<LineSegment> segments = new ArrayList<>((vertices.size() - 1) / stride + 1);
            for (int index = 0; index + 1 < vertices.size(); index += stride) {
                Vertex start = vertices.get(index);
                Vertex end = vertices.get(index + 1);
                float width = Float.isFinite(start.lineWidth()) && start.lineWidth() > 0.0F
                        ? start.lineWidth()
                        : end.lineWidth();
                if (!Float.isFinite(width) || width <= 0.0F) {
                    continue;
                }
                Vec3 startPosition = new Vec3(start.x(), start.y(), start.z());
                Vec3 endPosition = new Vec3(end.x(), end.y(), end.z());
                if (!startPosition.equals(endPosition)) {
                    segments.add(new LineSegment(
                            startPosition,
                            endPosition,
                            rasterLineRadius(width),
                            start.rgba8(),
                            start.packedLight()
                    ));
                }
            }
            return segments.isEmpty() ? null : new CapturedLines(transform, segments);
        }

        private static float rasterLineRadius(float pixelWidth) {
            return Math.max(0.0025F, Math.min(0.05F, pixelWidth * 0.0025F));
        }

        private void addQuad(
                ArrayList<Integer> indices,
                ArrayList<DynamicMeshAsset.Face> faces,
                ArrayList<DynamicMeshInstance.FaceMaterial> materials,
                VanillaMaterialPass material,
                int a,
                int b,
                int c,
                int d
        ) {
            indices.add(a);
            indices.add(b);
            indices.add(c);
            indices.add(a);
            indices.add(c);
            indices.add(d);
            faces.add(new DynamicMeshAsset.Face(FaceDirection.POSITIVE_Y.ordinal(), true));
            Vertex vertexA = vertices.get(a);
            Vertex vertexB = vertices.get(b);
            Vertex vertexC = vertices.get(c);
            Vertex vertexD = vertices.get(d);
            materials.add(new DynamicMeshInstance.FaceMaterial(
                    material.textureId(),
                    material.uvTransform().pack(vertexA.u(), vertexA.v()),
                    material.uvTransform().pack(vertexB.u(), vertexB.v()),
                    material.uvTransform().pack(vertexC.u(), vertexC.v()),
                    material.uvTransform().pack(vertexD.u(), vertexD.v()),
                    vertexA.rgba8(),
                    true,
                    material.alphaCutout(),
                    material.blendMode(),
                    material.lightEmission(),
                    material.foilMode(),
                    material.outlineRgba8(),
                    material.outlineOnly(),
                    material.alwaysOnTop(),
                    material.overlayCoords()
            ));
        }
    }

    private record Vertex(
            float x,
            float y,
            float z,
            int rgba8,
            float u,
            float v,
            int packedLight,
            float lineWidth
    ) {
    }

    private static int argbToRgba8(int argb) {
        return ((argb >>> 16) & 0xFF)
                | (((argb >>> 8) & 0xFF) << 8)
                | ((argb & 0xFF) << 16)
                | (argb & 0xFF00_0000);
    }
}

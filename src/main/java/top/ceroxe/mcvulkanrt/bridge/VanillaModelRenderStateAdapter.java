package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import top.ceroxe.mcvulkanrt.mixin.accessor.ModelPartAccessor;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAsset;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAssetIdAllocator;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;
import top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection;
import top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Captures animated vanilla {@link ModelPart} cubes as shared-BLAS RT instances. */
public final class VanillaModelRenderStateAdapter {
    private static final float MIN_WORLD_EXTENT = 1.0E-4F;
    private static final Object ASSET_CACHE_LOCK = new Object();
    private static final ReferenceQueue<ModelPart.Cube> STALE_CUBES = new ReferenceQueue<>();
    private static final Map<IdentityWeakReference<ModelPart.Cube>, DynamicMeshAsset> CUBE_ASSETS =
            new HashMap<>();

    private VanillaModelRenderStateAdapter() {
    }

    public static List<CapturedCube> capture(
            Model<?> model,
            Object state,
            PoseStack.Pose submitPose,
            Vec3 cameraPosition,
            MaterialPass material
    ) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(submitPose, "submitPose");
        Objects.requireNonNull(cameraPosition, "cameraPosition");
        Objects.requireNonNull(material, "material");
        requireFinite(cameraPosition.x, "cameraPosition.x");
        requireFinite(cameraPosition.y, "cameraPosition.y");
        requireFinite(cameraPosition.z, "cameraPosition.z");

        setupAnimation(model, state);
        PoseStack capturePose = worldPose(submitPose, cameraPosition);
        ArrayList<CapturedCube> captured = new ArrayList<>();
        capturePartTree(new MinecraftPartNode(model.root()), capturePose, material, "root", captured);
        return List.copyOf(captured);
    }

    static void capturePartTree(
            PartNode node,
            PoseStack poseStack,
            MaterialPass material,
            String path,
            List<CapturedCube> output
    ) {
        Objects.requireNonNull(node, "node");
        Objects.requireNonNull(poseStack, "poseStack");
        Objects.requireNonNull(material, "material");
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(output, "output");
        if (!node.visible()) {
            return;
        }

        poseStack.pushPose();
        try {
            node.applyTransform(poseStack);
            Matrix4f objectToWorld = new Matrix4f(poseStack.last().pose());
            if (!node.skipDraw() && invertible(objectToWorld)) {
                List<ModelPart.Cube> cubes = node.cubes();
                for (int cubeIndex = 0; cubeIndex < cubes.size(); cubeIndex++) {
                    ModelPart.Cube cube = Objects.requireNonNull(cubes.get(cubeIndex), "model cube");
                    DynamicMeshAsset asset = asset(cube);
                    if (asset == null) {
                        continue;
                    }
                    DynamicMeshInstance.AffineTransform transform = affine(objectToWorld);
                    List<DynamicMeshInstance.FaceMaterial> faceMaterials = faceMaterials(cube, material);
                    WorldBounds bounds = WorldBounds.from(asset.vertexPositions(), objectToWorld);
                    output.add(new CapturedCube(
                            asset,
                            transform,
                            faceMaterials,
                            bounds,
                            path,
                            cubeIndex
                    ));
                }
            }
            for (ChildNode child : node.children()) {
                capturePartTree(
                        child.node(),
                        poseStack,
                        material,
                        path + "/" + child.name(),
                        output
                );
            }
        } finally {
            poseStack.popPose();
        }
    }

    static PoseStack worldPose(PoseStack.Pose submitPose, Vec3 cameraPosition) {
        Matrix4f objectToCamera = new Matrix4f(Objects.requireNonNull(submitPose, "submitPose").pose());
        Matrix4f objectToWorld = new Matrix4f()
                .translation(
                        finiteFloat(cameraPosition.x, "cameraPosition.x"),
                        finiteFloat(cameraPosition.y, "cameraPosition.y"),
                        finiteFloat(cameraPosition.z, "cameraPosition.z")
                )
                .mul(objectToCamera);
        PoseStack result = new PoseStack();
        result.mulPose(objectToWorld);
        return result;
    }

    static DynamicMeshAsset asset(ModelPart.Cube cube) {
        Objects.requireNonNull(cube, "cube");
        synchronized (ASSET_CACHE_LOCK) {
            expungeStaleAssets();
            IdentityWeakReference<ModelPart.Cube> lookup = new IdentityWeakReference<>(cube, null);
            DynamicMeshAsset cached = CUBE_ASSETS.get(lookup);
            if (cached != null) {
                return cached;
            }
            DynamicMeshAsset built = buildAsset(cube);
            if (built != null) {
                CUBE_ASSETS.put(new IdentityWeakReference<>(cube, STALE_CUBES), built);
            }
            return built;
        }
    }

    static int cachedAssetCount() {
        synchronized (ASSET_CACHE_LOCK) {
            expungeStaleAssets();
            return CUBE_ASSETS.size();
        }
    }

    private static DynamicMeshAsset buildAsset(ModelPart.Cube cube) {
        ModelPart.Polygon[] polygons = Objects.requireNonNull(cube.polygons, "cube.polygons");
        if (polygons.length == 0) {
            return null;
        }
        float[] positions = new float[Math.multiplyExact(polygons.length, 12)];
        int[] indices = new int[Math.multiplyExact(polygons.length, 6)];
        ArrayList<DynamicMeshAsset.Face> faces = new ArrayList<>(polygons.length);
        for (int faceIndex = 0; faceIndex < polygons.length; faceIndex++) {
            ModelPart.Polygon polygon = Objects.requireNonNull(polygons[faceIndex], "cube polygon");
            ModelPart.Vertex[] vertices = Objects.requireNonNull(polygon.vertices(), "polygon vertices");
            if (vertices.length != 4) {
                throw new IllegalArgumentException("vanilla model cube polygons must contain four vertices");
            }
            int vertexBase = faceIndex * 4;
            int positionOffset = faceIndex * 12;
            for (int vertexIndex = 0; vertexIndex < vertices.length; vertexIndex++) {
                ModelPart.Vertex vertex = Objects.requireNonNull(vertices[vertexIndex], "polygon vertex");
                int offset = positionOffset + vertexIndex * 3;
                positions[offset] = vertex.worldX();
                positions[offset + 1] = vertex.worldY();
                positions[offset + 2] = vertex.worldZ();
            }
            int indexOffset = faceIndex * 6;
            indices[indexOffset] = vertexBase;
            indices[indexOffset + 1] = vertexBase + 1;
            indices[indexOffset + 2] = vertexBase + 2;
            indices[indexOffset + 3] = vertexBase;
            indices[indexOffset + 4] = vertexBase + 2;
            indices[indexOffset + 5] = vertexBase + 3;
            faces.add(new DynamicMeshAsset.Face(direction(polygon.normal()).ordinal(), true));
        }
        return new DynamicMeshAsset(
                DynamicMeshAssetIdAllocator.next(DynamicMeshAssetIdAllocator.Domain.MODEL_CUBE),
                1L,
                positions,
                indices,
                faces
        );
    }

    private static List<DynamicMeshInstance.FaceMaterial> faceMaterials(
            ModelPart.Cube cube,
            MaterialPass material
    ) {
        ModelPart.Polygon[] polygons = cube.polygons;
        ArrayList<DynamicMeshInstance.FaceMaterial> materials = new ArrayList<>(polygons.length);
        for (ModelPart.Polygon polygon : polygons) {
            ModelPart.Vertex[] vertices = polygon.vertices();
            if (vertices.length != 4) {
                throw new IllegalArgumentException("vanilla model cube polygons must contain four vertices");
            }
            materials.add(new DynamicMeshInstance.FaceMaterial(
                    material.textureId(),
                    material.uvTransform().pack(vertices[0].u(), vertices[0].v()),
                    material.uvTransform().pack(vertices[1].u(), vertices[1].v()),
                    material.uvTransform().pack(vertices[2].u(), vertices[2].v()),
                    material.uvTransform().pack(vertices[3].u(), vertices[3].v()),
                    material.tintRgba8(),
                    material.tinted(),
                    material.alphaCutout(),
                    material.translucent(),
                    material.lightEmission(),
                    material.foilMode()
            ));
        }
        return List.copyOf(materials);
    }

    @SuppressWarnings("unchecked")
    private static void setupAnimation(Model<?> model, Object state) {
        ((Model<Object>) model).setupAnim(state);
    }

    private static DynamicMeshInstance.AffineTransform affine(Matrix4f matrix) {
        return new DynamicMeshInstance.AffineTransform(
                matrix.m00(), matrix.m10(), matrix.m20(), matrix.m30(),
                matrix.m01(), matrix.m11(), matrix.m21(), matrix.m31(),
                matrix.m02(), matrix.m12(), matrix.m22(), matrix.m32()
        );
    }

    private static boolean invertible(Matrix4f matrix) {
        float determinant = matrix.m00() * (matrix.m11() * matrix.m22() - matrix.m12() * matrix.m21())
                - matrix.m10() * (matrix.m01() * matrix.m22() - matrix.m02() * matrix.m21())
                + matrix.m20() * (matrix.m01() * matrix.m12() - matrix.m02() * matrix.m11());
        return Float.isFinite(determinant) && Math.abs(determinant) >= 1.0E-8F;
    }

    private static FaceDirection direction(Vector3fc normal) {
        Objects.requireNonNull(normal, "normal");
        float absX = Math.abs(normal.x());
        float absY = Math.abs(normal.y());
        float absZ = Math.abs(normal.z());
        if (absX >= absY && absX >= absZ) {
            return normal.x() < 0.0F ? FaceDirection.NEGATIVE_X : FaceDirection.POSITIVE_X;
        }
        if (absY >= absZ) {
            return normal.y() < 0.0F ? FaceDirection.NEGATIVE_Y : FaceDirection.POSITIVE_Y;
        }
        return normal.z() < 0.0F ? FaceDirection.NEGATIVE_Z : FaceDirection.POSITIVE_Z;
    }

    private static void expungeStaleAssets() {
        IdentityWeakReference<?> stale;
        while ((stale = (IdentityWeakReference<?>) STALE_CUBES.poll()) != null) {
            CUBE_ASSETS.remove(stale);
        }
    }

    private static float finiteFloat(double value, String name) {
        requireFinite(value, name);
        if (value < -Float.MAX_VALUE || value > Float.MAX_VALUE) {
            throw new IllegalArgumentException(name + " must be float compatible");
        }
        return (float) value;
    }

    private static void requireFinite(double value, String name) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(name + " must be finite");
        }
    }

    interface PartNode {
        boolean visible();

        boolean skipDraw();

        void applyTransform(PoseStack poseStack);

        List<ModelPart.Cube> cubes();

        List<ChildNode> children();
    }

    record ChildNode(String name, PartNode node) {
        ChildNode {
            name = Objects.requireNonNull(name, "name");
            node = Objects.requireNonNull(node, "node");
            if (name.isBlank() || name.indexOf('/') >= 0) {
                throw new IllegalArgumentException("model part child name must be non-blank and path-safe");
            }
        }
    }

    public record MaterialPass(
            int textureId,
            int tintRgba8,
            boolean tinted,
            boolean alphaCutout,
            boolean translucent,
            int lightEmission,
            int foilMode,
            UvTransform uvTransform
    ) {
        public MaterialPass {
            if (textureId < 0) {
                throw new IllegalArgumentException("model texture id must not be negative");
            }
            if (lightEmission < 0 || lightEmission > 15) {
                throw new IllegalArgumentException("model light emission must be in [0, 15]");
            }
            if (foilMode < 0 || foilMode > 2) {
                throw new IllegalArgumentException("model foil mode must be in [0, 2]");
            }
            uvTransform = Objects.requireNonNull(uvTransform, "uvTransform");
        }
    }

    public record UvTransform(
            float uFromU,
            float uFromV,
            float uOffset,
            float vFromU,
            float vFromV,
            float vOffset,
            boolean wrap
    ) {
        public UvTransform {
            float[] values = {uFromU, uFromV, uOffset, vFromU, vFromV, vOffset};
            for (float value : values) {
                if (!Float.isFinite(value)) {
                    throw new IllegalArgumentException("model UV transform must be finite");
                }
            }
        }

        public static UvTransform identity() {
            return new UvTransform(1.0F, 0.0F, 0.0F, 0.0F, 1.0F, 0.0F, false);
        }

        int pack(float u, float v) {
            float transformedU = uFromU * u + uFromV * v + uOffset;
            float transformedV = vFromU * u + vFromV * v + vOffset;
            if (wrap) {
                transformedU -= (float) Math.floor(transformedU);
                transformedV -= (float) Math.floor(transformedV);
            }
            return RtTextureCatalog.packUv16(transformedU, transformedV);
        }
    }

    public record CapturedCube(
            DynamicMeshAsset asset,
            DynamicMeshInstance.AffineTransform transform,
            List<DynamicMeshInstance.FaceMaterial> faceMaterials,
            WorldBounds bounds,
            String partPath,
            int cubeIndex
    ) {
        public CapturedCube {
            asset = Objects.requireNonNull(asset, "asset");
            transform = Objects.requireNonNull(transform, "transform");
            faceMaterials = List.copyOf(Objects.requireNonNull(faceMaterials, "faceMaterials"));
            bounds = Objects.requireNonNull(bounds, "bounds");
            partPath = Objects.requireNonNull(partPath, "partPath");
            if (faceMaterials.size() != asset.faceCount()) {
                throw new IllegalArgumentException("captured cube materials must match asset faces");
            }
            if (partPath.isBlank() || cubeIndex < 0) {
                throw new IllegalArgumentException("captured cube identity must be valid");
            }
        }

        public DynamicMeshInstance instance() {
            return new DynamicMeshInstance(asset, transform, faceMaterials);
        }
    }

    public record WorldBounds(
            double centerX,
            double centerY,
            double centerZ,
            float radiusX,
            float radiusY,
            float radiusZ
    ) {
        public WorldBounds {
            requireFinite(centerX, "bounds.centerX");
            requireFinite(centerY, "bounds.centerY");
            requireFinite(centerZ, "bounds.centerZ");
            if (!Float.isFinite(radiusX) || !Float.isFinite(radiusY) || !Float.isFinite(radiusZ)
                    || radiusX <= 0.0F || radiusY <= 0.0F || radiusZ <= 0.0F) {
                throw new IllegalArgumentException("captured cube radii must be finite and positive");
            }
        }

        private static WorldBounds from(float[] positions, Matrix4f transform) {
            float minX = Float.POSITIVE_INFINITY;
            float minY = Float.POSITIVE_INFINITY;
            float minZ = Float.POSITIVE_INFINITY;
            float maxX = Float.NEGATIVE_INFINITY;
            float maxY = Float.NEGATIVE_INFINITY;
            float maxZ = Float.NEGATIVE_INFINITY;
            Vector3f point = new Vector3f();
            for (int offset = 0; offset < positions.length; offset += 3) {
                point.set(positions[offset], positions[offset + 1], positions[offset + 2]).mulPosition(transform);
                minX = Math.min(minX, point.x());
                minY = Math.min(minY, point.y());
                minZ = Math.min(minZ, point.z());
                maxX = Math.max(maxX, point.x());
                maxY = Math.max(maxY, point.y());
                maxZ = Math.max(maxZ, point.z());
            }
            return new WorldBounds(
                    (minX + maxX) * 0.5D,
                    (minY + maxY) * 0.5D,
                    (minZ + maxZ) * 0.5D,
                    Math.max(MIN_WORLD_EXTENT, (maxX - minX) * 0.5F),
                    Math.max(MIN_WORLD_EXTENT, (maxY - minY) * 0.5F),
                    Math.max(MIN_WORLD_EXTENT, (maxZ - minZ) * 0.5F)
            );
        }
    }

    private static final class MinecraftPartNode implements PartNode {
        private final ModelPart part;

        private MinecraftPartNode(ModelPart part) {
            this.part = Objects.requireNonNull(part, "part");
        }

        @Override
        public boolean visible() {
            return part.visible;
        }

        @Override
        public boolean skipDraw() {
            return part.skipDraw;
        }

        @Override
        public void applyTransform(PoseStack poseStack) {
            part.translateAndRotate(poseStack);
        }

        @Override
        public List<ModelPart.Cube> cubes() {
            return List.copyOf(((ModelPartAccessor) (Object) part).mcvulkanrt$cubes());
        }

        @Override
        public List<ChildNode> children() {
            Map<String, ModelPart> children = ((ModelPartAccessor) (Object) part).mcvulkanrt$children();
            ArrayList<ChildNode> nodes = new ArrayList<>(children.size());
            for (Map.Entry<String, ModelPart> entry : children.entrySet()) {
                nodes.add(new ChildNode(entry.getKey(), new MinecraftPartNode(entry.getValue())));
            }
            return List.copyOf(nodes);
        }
    }

    private static final class IdentityWeakReference<T> extends WeakReference<T> {
        private final int identityHash;

        private IdentityWeakReference(T referent, ReferenceQueue<T> queue) {
            super(Objects.requireNonNull(referent, "referent"), queue);
            identityHash = System.identityHashCode(referent);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof IdentityWeakReference<?> that)) {
                return false;
            }
            Object referent = get();
            return referent != null && referent == that.get();
        }

        @Override
        public int hashCode() {
            return identityHash;
        }
    }
}

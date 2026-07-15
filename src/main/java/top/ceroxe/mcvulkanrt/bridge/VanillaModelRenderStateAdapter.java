package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import top.ceroxe.mcvulkanrt.mixin.accessor.ModelPartAccessor;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAsset;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAssetIdAllocator;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;
import top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Captures animated vanilla {@link ModelPart} cubes as shared-BLAS RT instances. */
public final class VanillaModelRenderStateAdapter {
    private static final float MIN_WORLD_EXTENT = 1.0E-4F;
    private static final Object ASSET_CACHE_LOCK = new Object();
    private static final ReferenceQueue<ModelPart.Cube> STALE_CUBES = new ReferenceQueue<>();
    private static final Map<IdentityWeakReference<ModelPart.Cube>, CubeTemplate> CUBE_TEMPLATES =
            new HashMap<>();
    /*
     * Model capture runs on Minecraft's render thread, but capture can nest
     * through renderer-owned submit callbacks. Reusing one PoseStack per active
     * depth preserves that reentrancy while removing the per-model ArrayList,
     * PoseStack.Pose, Matrix4f and Matrix3f allocation chain observed by JFR.
     */
    private static final ThreadLocal<ArrayDeque<PoseStack>> WORLD_POSE_STACKS =
            ThreadLocal.withInitial(ArrayDeque::new);

    private VanillaModelRenderStateAdapter() {
    }

    public static List<CapturedCube> capture(
            Model<?> model,
            Object state,
            PoseStack.Pose submitPose,
            CameraRenderState camera,
            MaterialPass material
    ) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(submitPose, "submitPose");
        Objects.requireNonNull(camera, "camera");
        Vec3 cameraPosition = Objects.requireNonNull(camera.pos, "camera.pos");
        Objects.requireNonNull(material, "material");
        requireFinite(cameraPosition.x, "cameraPosition.x");
        requireFinite(cameraPosition.y, "cameraPosition.y");
        requireFinite(cameraPosition.z, "cameraPosition.z");

        ArrayList<CapturedCube> captured = new ArrayList<>();
        captureIntoWithBounds(
                model,
                state,
                submitPose,
                camera,
                material,
                (asset, transform, faceMaterials, bounds, partPath, cubeIndex) -> captured.add(
                        new CapturedCube(asset, transform, faceMaterials, bounds, partPath, cubeIndex)
                )
        );
        return List.copyOf(captured);
    }

    /**
     * Streams the current animated model pose directly to a renderer-owned
     * consumer.  The old capture path first allocated a {@link CapturedCube}
     * list and then immediately expanded the same facts into dynamic RT
     * primitives.  Minecraft's {@code setupAnim} and part visibility remain
     * frame-dependent, but the intermediate list is not scene ownership and
     * must not survive the traversal.
     */
    public static void captureInto(
            Model<?> model,
            Object state,
            PoseStack.Pose submitPose,
            CameraRenderState camera,
            MaterialPass material,
            CubeSink sink
    ) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(submitPose, "submitPose");
        Objects.requireNonNull(camera, "camera");
        Objects.requireNonNull(material, "material");
        Objects.requireNonNull(sink, "sink");
        Vec3 cameraPosition = Objects.requireNonNull(camera.pos, "camera.pos");
        requireFinite(cameraPosition.x, "cameraPosition.x");
        requireFinite(cameraPosition.y, "cameraPosition.y");
        requireFinite(cameraPosition.z, "cameraPosition.z");

        setupAnimation(model, state);
        PoseStack capturePose = acquireWorldPose();
        try {
            setWorldPose(capturePose, submitPose, cameraPosition, camera.viewRotationMatrix);
            captureMinecraftPartTree(model.root(), capturePose, material, sink);
            if (!capturePose.isEmpty()) {
                throw new IllegalStateException("vanilla model capture leaked a PoseStack frame");
            }
        } finally {
            releaseWorldPose(capturePose);
        }
    }

    private static void captureMinecraftPartTree(
            ModelPart part,
            PoseStack poseStack,
            MaterialPass material,
            CubeSink output
    ) {
        if (!part.visible) {
            return;
        }
        poseStack.pushPose();
        try {
            part.translateAndRotate(poseStack);
            Matrix4f objectToWorld = poseStack.last().pose();
            if (!part.skipDraw && invertible(objectToWorld)) {
                List<ModelPart.Cube> cubes = ((ModelPartAccessor) (Object) part).mcvulkanrt$cubes();
                for (int cubeIndex = 0; cubeIndex < cubes.size(); cubeIndex++) {
                    ModelPart.Cube cube = Objects.requireNonNull(cubes.get(cubeIndex), "model cube");
                    CubeTemplate template = template(cube);
                    if (template == null) {
                        continue;
                    }
                    output.accept(
                            template.asset(),
                            affine(objectToWorld),
                            template.faceMaterials(cube, material),
                            cubeIndex
                    );
                }
            }
            for (Map.Entry<String, ModelPart> child
                    : ((ModelPartAccessor) (Object) part).mcvulkanrt$children().entrySet()) {
                captureMinecraftPartTree(
                        child.getValue(),
                        poseStack,
                        material,
                        output
                );
            }
        } finally {
            poseStack.popPose();
        }
    }

    @FunctionalInterface
    public interface CubeSink {
        void accept(
                DynamicMeshAsset asset,
                DynamicMeshInstance.AffineTransform transform,
                List<DynamicMeshInstance.FaceMaterial> faceMaterials,
                int cubeIndex
        );
    }

    /**
     * Compatibility capture for tests and offline diagnostics that inspect
     * transformed bounds. The active RT owner stream intentionally does not
     * invoke this path: TLAS consumes the affine matrix directly, making a
     * separately transformed AABB pure allocation and CPU work.
     */
    private static void captureIntoWithBounds(
            Model<?> model,
            Object state,
            PoseStack.Pose submitPose,
            CameraRenderState camera,
            MaterialPass material,
            BoundedCubeSink sink
    ) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(submitPose, "submitPose");
        Objects.requireNonNull(material, "material");
        Objects.requireNonNull(sink, "sink");
        CameraRenderState cameraState = Objects.requireNonNull(camera, "camera");
        Vec3 cameraPosition = Objects.requireNonNull(cameraState.pos, "camera.pos");
        requireFinite(cameraPosition.x, "cameraPosition.x");
        requireFinite(cameraPosition.y, "cameraPosition.y");
        requireFinite(cameraPosition.z, "cameraPosition.z");

        setupAnimation(model, state);
        PoseStack capturePose = acquireWorldPose();
        try {
            setWorldPose(capturePose, submitPose, cameraPosition, cameraState.viewRotationMatrix);
            captureMinecraftPartTreeWithBounds(model.root(), capturePose, material, "root", sink);
            if (!capturePose.isEmpty()) {
                throw new IllegalStateException("bounded vanilla model capture leaked a PoseStack frame");
            }
        } finally {
            releaseWorldPose(capturePose);
        }
    }

    private static void captureMinecraftPartTreeWithBounds(
            ModelPart part,
            PoseStack poseStack,
            MaterialPass material,
            String path,
            BoundedCubeSink output
    ) {
        if (!part.visible) {
            return;
        }
        poseStack.pushPose();
        try {
            part.translateAndRotate(poseStack);
            Matrix4f objectToWorld = poseStack.last().pose();
            if (!part.skipDraw && invertible(objectToWorld)) {
                List<ModelPart.Cube> cubes = ((ModelPartAccessor) (Object) part).mcvulkanrt$cubes();
                for (int cubeIndex = 0; cubeIndex < cubes.size(); cubeIndex++) {
                    ModelPart.Cube cube = Objects.requireNonNull(cubes.get(cubeIndex), "model cube");
                    CubeTemplate template = template(cube);
                    if (template != null) {
                        output.accept(
                                template.asset(),
                                affine(objectToWorld),
                                template.faceMaterials(cube, material),
                                template.localBounds().transform(objectToWorld),
                                path,
                                cubeIndex
                        );
                    }
                }
            }
            for (Map.Entry<String, ModelPart> child
                    : ((ModelPartAccessor) (Object) part).mcvulkanrt$children().entrySet()) {
                captureMinecraftPartTreeWithBounds(
                        child.getValue(), poseStack, material, path + "/" + child.getKey(), output
                );
            }
        } finally {
            poseStack.popPose();
        }
    }

    @FunctionalInterface
    private interface BoundedCubeSink {
        void accept(
                DynamicMeshAsset asset,
                DynamicMeshInstance.AffineTransform transform,
                List<DynamicMeshInstance.FaceMaterial> faceMaterials,
                WorldBounds bounds,
                String partPath,
                int cubeIndex
        );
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

    /**
     * Reconstructs the world transform from the exact matrix stack supplied to
     * vanilla model submission.
     *
     * <p>In 26.2, {@code LevelRenderer.render()} first multiplies its global
     * model stack by {@code CameraRenderState.viewRotationMatrix}; entity
     * submission then appends {@code entityPos - cameraPos}. Re-adding only the
     * camera translation leaves the view rotation in every captured TLAS
     * instance, so a stationary entity appears transform-dirty whenever the
     * player turns. Undo the view rotation before restoring the world origin.</p>
     */
    static PoseStack worldPose(
            PoseStack.Pose submitPose,
            Vec3 cameraPosition,
            Matrix4fc viewRotationMatrix
    ) {
        PoseStack result = new PoseStack();
        setWorldPose(result, submitPose, cameraPosition, viewRotationMatrix);
        return result;
    }

    private static void setWorldPose(
            PoseStack destination,
            PoseStack.Pose submitPose,
            Vec3 cameraPosition,
            Matrix4fc viewRotationMatrix
    ) {
        Objects.requireNonNull(destination, "destination");
        if (!destination.isEmpty()) {
            throw new IllegalStateException("reused world pose stack must be at its root frame");
        }
        Matrix4f objectToCamera = new Matrix4f(Objects.requireNonNull(submitPose, "submitPose").pose());
        Matrix4f cameraToWorld = new Matrix4f(Objects.requireNonNull(
                viewRotationMatrix,
                "viewRotationMatrix"
        ));
        float determinant = cameraToWorld.determinant();
        if (!Float.isFinite(determinant) || Math.abs(determinant) < 1.0E-8F) {
            throw new IllegalArgumentException("camera view rotation matrix must be invertible");
        }
        cameraToWorld.invert();
        Matrix4f objectToWorld = new Matrix4f()
                .translation(
                        finiteFloat(cameraPosition.x, "cameraPosition.x"),
                        finiteFloat(cameraPosition.y, "cameraPosition.y"),
                        finiteFloat(cameraPosition.z, "cameraPosition.z")
                )
                .mul(cameraToWorld)
                .mul(objectToCamera);
        destination.setIdentity();
        destination.mulPose(objectToWorld);
    }

    private static PoseStack acquireWorldPose() {
        ArrayDeque<PoseStack> available = WORLD_POSE_STACKS.get();
        PoseStack pose = available.pollFirst();
        return pose == null ? new PoseStack() : pose;
    }

    private static void releaseWorldPose(PoseStack pose) {
        if (!pose.isEmpty()) {
            throw new IllegalStateException("released world pose stack must be at its root frame");
        }
        pose.setIdentity();
        WORLD_POSE_STACKS.get().offerFirst(pose);
    }

    static DynamicMeshAsset asset(ModelPart.Cube cube) {
        CubeTemplate template = template(cube);
        return template == null ? null : template.asset();
    }

    private static CubeTemplate template(ModelPart.Cube cube) {
        Objects.requireNonNull(cube, "cube");
        synchronized (ASSET_CACHE_LOCK) {
            expungeStaleAssets();
            IdentityWeakReference<ModelPart.Cube> lookup = new IdentityWeakReference<>(cube, null);
            CubeTemplate cached = CUBE_TEMPLATES.get(lookup);
            if (cached != null) {
                return cached;
            }
            DynamicMeshAsset built = buildAsset(cube);
            if (built != null) {
                cached = new CubeTemplate(built, LocalBounds.from(built.vertexPositions()));
                CUBE_TEMPLATES.put(new IdentityWeakReference<>(cube, STALE_CUBES), cached);
            }
            return cached;
        }
    }

    static int cachedAssetCount() {
        synchronized (ASSET_CACHE_LOCK) {
            expungeStaleAssets();
            return CUBE_TEMPLATES.size();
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
                    material.blendMode(),
                    material.lightEmission(),
                    material.foilMode(),
                    material.outlineRgba8(),
                    material.outlineOnly(),
                    material.alwaysOnTop(),
                    material.overlayCoords()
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
            CUBE_TEMPLATES.remove(stale);
        }
    }

    private static final class CubeTemplate {
        private final DynamicMeshAsset asset;
        private final LocalBounds localBounds;
        private MaterialPass cachedMaterial;
        private List<DynamicMeshInstance.FaceMaterial> cachedFaceMaterials;

        private CubeTemplate(DynamicMeshAsset asset, LocalBounds localBounds) {
            this.asset = Objects.requireNonNull(asset, "asset");
            this.localBounds = Objects.requireNonNull(localBounds, "localBounds");
        }

        private DynamicMeshAsset asset() {
            return asset;
        }

        private LocalBounds localBounds() {
            return localBounds;
        }

        private List<DynamicMeshInstance.FaceMaterial> faceMaterials(ModelPart.Cube cube, MaterialPass material) {
            if (!material.equals(cachedMaterial)) {
                cachedMaterial = material;
                cachedFaceMaterials = VanillaModelRenderStateAdapter.faceMaterials(cube, material);
            }
            return cachedFaceMaterials;
        }
    }

    private record LocalBounds(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        private static LocalBounds from(float[] positions) {
            float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
            float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
            for (int offset = 0; offset < positions.length; offset += 3) {
                minX = Math.min(minX, positions[offset]);
                minY = Math.min(minY, positions[offset + 1]);
                minZ = Math.min(minZ, positions[offset + 2]);
                maxX = Math.max(maxX, positions[offset]);
                maxY = Math.max(maxY, positions[offset + 1]);
                maxZ = Math.max(maxZ, positions[offset + 2]);
            }
            return new LocalBounds(minX, minY, minZ, maxX, maxY, maxZ);
        }

        private WorldBounds transform(Matrix4f matrix) {
            float worldMinX = Float.POSITIVE_INFINITY, worldMinY = Float.POSITIVE_INFINITY, worldMinZ = Float.POSITIVE_INFINITY;
            float worldMaxX = Float.NEGATIVE_INFINITY, worldMaxY = Float.NEGATIVE_INFINITY, worldMaxZ = Float.NEGATIVE_INFINITY;
            Vector3f point = new Vector3f();
            for (int corner = 0; corner < 8; corner++) {
                point.set(
                        (corner & 1) == 0 ? minX : maxX,
                        (corner & 2) == 0 ? minY : maxY,
                        (corner & 4) == 0 ? minZ : maxZ
                ).mulPosition(matrix);
                worldMinX = Math.min(worldMinX, point.x());
                worldMinY = Math.min(worldMinY, point.y());
                worldMinZ = Math.min(worldMinZ, point.z());
                worldMaxX = Math.max(worldMaxX, point.x());
                worldMaxY = Math.max(worldMaxY, point.y());
                worldMaxZ = Math.max(worldMaxZ, point.z());
            }
            return new WorldBounds(
                    (worldMinX + worldMaxX) * 0.5D,
                    (worldMinY + worldMaxY) * 0.5D,
                    (worldMinZ + worldMaxZ) * 0.5D,
                    Math.max(MIN_WORLD_EXTENT, (worldMaxX - worldMinX) * 0.5F),
                    Math.max(MIN_WORLD_EXTENT, (worldMaxY - worldMinY) * 0.5F),
                    Math.max(MIN_WORLD_EXTENT, (worldMaxZ - worldMinZ) * 0.5F)
            );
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
            DynamicMeshInstance.BlendMode blendMode,
            int lightEmission,
            int foilMode,
            int outlineRgba8,
            boolean outlineOnly,
            boolean alwaysOnTop,
            boolean overlayEnabled,
            int overlayCoords,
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
            blendMode = Objects.requireNonNull(blendMode, "blendMode");
            if (outlineOnly && ((outlineRgba8 >>> 24) & 0xFF) == 0) {
                throw new IllegalArgumentException("outline-only model pass requires a visible outline color");
            }
            DynamicMeshInstance.FaceMaterial.requireValidOverlayCoords(overlayCoords);
            uvTransform = Objects.requireNonNull(uvTransform, "uvTransform");
        }

        public MaterialPass withOverlayCoords(int nextOverlayCoords) {
            DynamicMeshInstance.FaceMaterial.requireValidOverlayCoords(nextOverlayCoords);
            int effectiveOverlayCoords = overlayEnabled
                    ? nextOverlayCoords
                    : DynamicMeshInstance.FaceMaterial.NO_OVERLAY_COORDS;
            if (overlayCoords == effectiveOverlayCoords) {
                return this;
            }
            return new MaterialPass(
                    textureId,
                    tintRgba8,
                    tinted,
                    alphaCutout,
                    blendMode,
                    lightEmission,
                    foilMode,
                    outlineRgba8,
                    outlineOnly,
                    alwaysOnTop,
                    overlayEnabled,
                    effectiveOverlayCoords,
                    uvTransform
            );
        }

        public boolean translucent() {
            return blendMode.translucent();
        }

        public MaterialPass withOutlineColor(int argb, boolean nextOutlineOnly) {
            int nextOutlineRgba8 = argb == 0 ? 0 : argbToRgba8(argb);
            if (outlineRgba8 == nextOutlineRgba8 && outlineOnly == nextOutlineOnly) {
                return this;
            }
            return new MaterialPass(
                    textureId,
                    tintRgba8,
                    tinted,
                    alphaCutout,
                    blendMode,
                    lightEmission,
                    foilMode,
                    nextOutlineRgba8,
                    nextOutlineOnly,
                    alwaysOnTop,
                    overlayEnabled,
                    overlayCoords,
                    uvTransform
            );
        }

        private static int argbToRgba8(int argb) {
            return ((argb >>> 16) & 0xFF)
                    | (((argb >>> 8) & 0xFF) << 8)
                    | ((argb & 0xFF) << 16)
                    | (argb & 0xFF00_0000);
        }

        public MaterialPass withAlwaysOnTop(boolean nextAlwaysOnTop) {
            if (alwaysOnTop == nextAlwaysOnTop) {
                return this;
            }
            return new MaterialPass(
                    textureId,
                    tintRgba8,
                    tinted,
                    alphaCutout,
                    blendMode,
                    lightEmission,
                    foilMode,
                    outlineRgba8,
                    outlineOnly,
                    nextAlwaysOnTop,
                    overlayEnabled,
                    overlayCoords,
                    uvTransform
            );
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
            return VanillaMaterialExtractor.packUv16(transformedU, transformedV);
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

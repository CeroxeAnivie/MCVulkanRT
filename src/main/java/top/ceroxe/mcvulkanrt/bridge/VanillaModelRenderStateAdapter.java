package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import top.ceroxe.mcvulkanrt.mixin.accessor.ModelPartAccessor;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAsset;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAssetIdAllocator;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;
import top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialPass;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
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
    private static final ThreadLocal<ArrayDeque<Matrix4f>> MATRIX_SCRATCHES =
            ThreadLocal.withInitial(ArrayDeque::new);

    private VanillaModelRenderStateAdapter() {
    }

    /**
     * Production classes are transformed by Mixin and take the zero-reflection
     * accessor path. Plain JVM self-tests intentionally run without a Mixin
     * environment, so they use cached VarHandles to the exact same final fields
     * instead of weakening the production contract or duplicating model state.
     */
    private static List<ModelPart.Cube> modelPartCubes(ModelPart part) {
        Objects.requireNonNull(part, "part");
        if ((Object) part instanceof ModelPartAccessor accessor) {
            return Objects.requireNonNull(accessor.mcvulkanrt$cubes(), "model part cubes");
        }
        return ModelPartFieldAccess.cubes(part);
    }

    private static Map<String, ModelPart> modelPartChildren(ModelPart part) {
        Objects.requireNonNull(part, "part");
        if ((Object) part instanceof ModelPartAccessor accessor) {
            return Objects.requireNonNull(accessor.mcvulkanrt$children(), "model part children");
        }
        return ModelPartFieldAccess.children(part);
    }

    public static List<CapturedCube> capture(
            Model<?> model,
            Object state,
            PoseStack.Pose submitPose,
            CameraRenderState camera,
            VanillaMaterialPass material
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
            VanillaMaterialPass material,
            CubeSink sink
    ) {
        captureInto(
                model,
                state,
                submitPose,
                camera,
                new Matrix4f(),
                SubmitTransformSpace.CAMERA_RELATIVE_WORLD,
                material,
                null,
                sink
        );
    }

    static void captureInto(
            Model<?> model,
            Object state,
            PoseStack.Pose submitPose,
            CameraRenderState camera,
            Matrix4fc submitPrefix,
            SubmitTransformSpace transformSpace,
            VanillaMaterialPass material,
            DecalProjection decalProjection,
            CubeSink sink
    ) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(submitPose, "submitPose");
        Objects.requireNonNull(camera, "camera");
        Objects.requireNonNull(submitPrefix, "submitPrefix");
        Objects.requireNonNull(transformSpace, "transformSpace");
        Objects.requireNonNull(material, "material");
        Objects.requireNonNull(sink, "sink");
        Vec3 cameraPosition = Objects.requireNonNull(camera.pos, "camera.pos");
        requireFinite(cameraPosition.x, "cameraPosition.x");
        requireFinite(cameraPosition.y, "cameraPosition.y");
        requireFinite(cameraPosition.z, "cameraPosition.z");

        setupAnimation(model, state);
        PoseStack capturePose = acquireWorldPose();
        PoseStack projectionPose = decalProjection == null ? null : acquireWorldPose();
        try {
            setWorldPose(
                    capturePose,
                    submitPose,
                    cameraPosition,
                    camera.viewRotationMatrix,
                    submitPrefix,
                    transformSpace
            );
            if (projectionPose != null) {
                projectionPose.mulPose(submitPose.pose());
            }
            captureMinecraftPartTree(
                    model.root(),
                    capturePose,
                    projectionPose,
                    material,
                    decalProjection,
                    new CubeOrdinal(),
                    sink
            );
            if (!capturePose.isEmpty()) {
                throw new IllegalStateException("vanilla model capture leaked a PoseStack frame");
            }
            if (projectionPose != null && !projectionPose.isEmpty()) {
                throw new IllegalStateException("vanilla decal projection leaked a PoseStack frame");
            }
        } finally {
            if (projectionPose != null) {
                releaseWorldPose(projectionPose);
            }
            releaseWorldPose(capturePose);
        }
    }

    static void captureInto(
            Model<?> model,
            Object state,
            PoseStack.Pose submitPose,
            CameraRenderState camera,
            Matrix4fc submitPrefix,
            VanillaMaterialPass material,
            DecalProjection decalProjection,
            CubeSink sink
    ) {
        captureInto(
                model,
                state,
                submitPose,
                camera,
                submitPrefix,
                SubmitTransformSpace.CAMERA_RELATIVE_WORLD,
                material,
                decalProjection,
                sink
        );
    }

    static void captureInto(
            Model<?> model,
            Object state,
            PoseStack.Pose submitPose,
            CameraRenderState camera,
            Matrix4fc submitPrefix,
            VanillaMaterialPass material,
            CubeSink sink
    ) {
        captureInto(model, state, submitPose, camera, submitPrefix, material, null, sink);
    }

    private static void captureMinecraftPartTree(
            ModelPart part,
            PoseStack poseStack,
            PoseStack projectionPoseStack,
            VanillaMaterialPass material,
            DecalProjection decalProjection,
            CubeOrdinal cubeOrdinal,
            CubeSink output
    ) {
        if (!part.visible) {
            reserveSubtreeOrdinals(part, cubeOrdinal);
            return;
        }
        poseStack.pushPose();
        if (projectionPoseStack != null) {
            projectionPoseStack.pushPose();
        }
        try {
            part.translateAndRotate(poseStack);
            if (projectionPoseStack != null) {
                part.translateAndRotate(projectionPoseStack);
            }
            Matrix4f objectToWorld = poseStack.last().pose();
            if (!part.skipDraw && invertible(objectToWorld)) {
                List<ModelPart.Cube> cubes = modelPartCubes(part);
                for (int cubeIndex = 0; cubeIndex < cubes.size(); cubeIndex++) {
                    int stableCubeOrdinal = cubeOrdinal.next();
                    ModelPart.Cube cube = Objects.requireNonNull(cubes.get(cubeIndex), "model cube");
                    CubeTemplate template = template(cube);
                    if (template == null) {
                        continue;
                    }
                    output.accept(
                            template.asset(),
                            affine(objectToWorld),
                            decalProjection == null
                                    ? template.faceMaterials(cube, material)
                                    : decalFaceMaterials(
                                            cube,
                                            template.faceMaterials(cube, material),
                                            projectionPoseStack.last(),
                                            decalProjection
                                    ),
                            stableCubeOrdinal
                    );
                }
            } else {
                cubeOrdinal.reserve(modelPartCubes(part).size());
            }
            for (Map.Entry<String, ModelPart> child
                    : modelPartChildren(part).entrySet()) {
                captureMinecraftPartTree(
                        child.getValue(),
                        poseStack,
                        projectionPoseStack,
                        material,
                        decalProjection,
                        cubeOrdinal,
                        output
                );
            }
        } finally {
            if (projectionPoseStack != null) {
                projectionPoseStack.popPose();
            }
            poseStack.popPose();
        }
    }

    private static void reserveSubtreeOrdinals(ModelPart part, CubeOrdinal cubeOrdinal) {
        cubeOrdinal.reserve(modelPartCubes(part).size());
        for (ModelPart child : modelPartChildren(part).values()) {
            reserveSubtreeOrdinals(child, cubeOrdinal);
        }
    }

    private static List<DynamicMeshInstance.FaceMaterial> decalFaceMaterials(
            ModelPart.Cube cube,
            List<DynamicMeshInstance.FaceMaterial> baseMaterials,
            PoseStack.Pose objectPose,
            DecalProjection projection
    ) {
        ModelPart.Polygon[] polygons = cube.polygons;
        ArrayList<DynamicMeshInstance.FaceMaterial> materials = new ArrayList<>(polygons.length);
        Vector3f transformedNormal = new Vector3f();
        Vector3f projectedPosition = new Vector3f();
        float[] projectedUv = new float[8];
        for (int faceIndex = 0; faceIndex < polygons.length; faceIndex++) {
            ModelPart.Polygon polygon = polygons[faceIndex];
            objectPose.transformNormal(polygon.normal(), transformedNormal);
            projection.projectNormal(transformedNormal);
            Direction direction = Direction.getApproximateNearest(
                    transformedNormal.x(), transformedNormal.y(), transformedNormal.z()
            );
            ModelPart.Vertex[] vertices = polygon.vertices();
            for (int vertexIndex = 0; vertexIndex < vertices.length; vertexIndex++) {
                ModelPart.Vertex vertex = vertices[vertexIndex];
                objectPose.pose().transformPosition(
                        vertex.worldX(), vertex.worldY(), vertex.worldZ(), projectedPosition
                );
                projection.projectPosition(projectedPosition);
                projectedPosition.rotateY((float) Math.PI)
                        .rotateX(-(float) Math.PI / 2.0F)
                        .rotate(direction.getRotation());
                projectedUv[vertexIndex * 2] = -projectedPosition.x();
                projectedUv[vertexIndex * 2 + 1] = -projectedPosition.y();
            }
            DynamicMeshInstance.SurfaceDecal decal = DynamicMeshInstance.SurfaceDecal.repeating(
                    projection.textureId(),
                    projectedUv[0], projectedUv[1], projectedUv[2], projectedUv[3],
                    projectedUv[4], projectedUv[5], projectedUv[6], projectedUv[7]
            );
            materials.add(baseMaterials.get(faceIndex).withDecal(decal));
        }
        return List.copyOf(materials);
    }

    static final class DecalProjection {
        private final int textureId;
        private final Matrix4f inversePose;
        private final Matrix3f inverseNormal;

        private DecalProjection(int textureId, Matrix4f inversePose, Matrix3f inverseNormal) {
            if (textureId <= 0) {
                throw new IllegalArgumentException("decal projection requires a registered texture");
            }
            this.textureId = textureId;
            this.inversePose = new Matrix4f(Objects.requireNonNull(inversePose, "inversePose"));
            this.inverseNormal = new Matrix3f(Objects.requireNonNull(inverseNormal, "inverseNormal"));
        }

        static DecalProjection from(PoseStack.Pose cameraPose, int textureId) {
            Objects.requireNonNull(cameraPose, "cameraPose");
            float poseDeterminant = cameraPose.pose().determinant();
            float normalDeterminant = cameraPose.normal().determinant();
            if (!Float.isFinite(poseDeterminant) || Math.abs(poseDeterminant) < 1.0E-8F
                    || !Float.isFinite(normalDeterminant) || Math.abs(normalDeterminant) < 1.0E-8F) {
                throw new IllegalArgumentException("crumbling camera pose must be invertible");
            }
            return new DecalProjection(
                    textureId,
                    new Matrix4f(cameraPose.pose()).invert(),
                    new Matrix3f(cameraPose.normal()).invert()
            );
        }

        int textureId() {
            return textureId;
        }

        void projectPosition(Vector3f position) {
            inversePose.transformPosition(position);
        }

        void projectNormal(Vector3f normal) {
            inverseNormal.transform(normal);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof DecalProjection that
                    && textureId == that.textureId
                    && inversePose.equals(that.inversePose)
                    && inverseNormal.equals(that.inverseNormal);
        }

        @Override
        public int hashCode() {
            int result = Integer.hashCode(textureId);
            result = 31 * result + inversePose.hashCode();
            return 31 * result + inverseNormal.hashCode();
        }
    }

    @FunctionalInterface
    public interface CubeSink {
        void accept(
                DynamicMeshAsset asset,
                DynamicMeshInstance.AffineTransform transform,
                List<DynamicMeshInstance.FaceMaterial> faceMaterials,
                int cubeOrdinal
        );
    }

    private static final class CubeOrdinal {
        private int value;

        int next() {
            return value++;
        }

        void reserve(int count) {
            value = Math.addExact(value, count);
        }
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
            VanillaMaterialPass material,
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
            setWorldPose(
                    capturePose,
                    submitPose,
                    cameraPosition,
                    cameraState.viewRotationMatrix,
                    new Matrix4f(),
                    SubmitTransformSpace.CAMERA_RELATIVE_WORLD
            );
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
            VanillaMaterialPass material,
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
                List<ModelPart.Cube> cubes = modelPartCubes(part);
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
                    : modelPartChildren(part).entrySet()) {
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
            VanillaMaterialPass material,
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
     * <p>Minecraft 26.2 world submission starts with an identity
     * {@link PoseStack} and appends {@code entityPos - cameraPos}; it therefore
     * needs only the camera translation restored. First-person submission is a
     * separate matrix domain whose stack starts with inverse model-view and is
     * paired with an explicit model-view prefix. Keeping those domains explicit
     * prevents view rotation from leaking into persistent TLAS transforms.</p>
     */
    static PoseStack worldPose(
            PoseStack.Pose submitPose,
            Vec3 cameraPosition
    ) {
        PoseStack result = new PoseStack();
        setWorldPose(
                result,
                submitPose,
                cameraPosition,
                new Matrix4f(),
                new Matrix4f(),
                SubmitTransformSpace.CAMERA_RELATIVE_WORLD
        );
        return result;
    }

    static DynamicMeshInstance.AffineTransform worldTransform(
            DynamicMeshInstance.AffineTransform submitTransform,
            CameraRenderState camera,
            Matrix4fc submitPrefix,
            SubmitTransformSpace transformSpace
    ) {
        Objects.requireNonNull(submitTransform, "submitTransform");
        CameraRenderState cameraState = Objects.requireNonNull(camera, "camera");
        Matrix4f objectToCamera = new Matrix4f(
                submitTransform.m00(), submitTransform.m10(), submitTransform.m20(), 0.0F,
                submitTransform.m01(), submitTransform.m11(), submitTransform.m21(), 0.0F,
                submitTransform.m02(), submitTransform.m12(), submitTransform.m22(), 0.0F,
                submitTransform.m03(), submitTransform.m13(), submitTransform.m23(), 1.0F
        );
        Matrix4f objectToWorld = objectToWorld(
                objectToCamera,
                Objects.requireNonNull(cameraState.pos, "camera.pos"),
                cameraState.viewRotationMatrix,
                submitPrefix,
                transformSpace
        );
        return affine(objectToWorld);
    }

    private static void setWorldPose(
            PoseStack destination,
            PoseStack.Pose submitPose,
            Vec3 cameraPosition,
            Matrix4fc viewRotationMatrix,
            Matrix4fc submitPrefix,
            SubmitTransformSpace transformSpace
    ) {
        Objects.requireNonNull(destination, "destination");
        if (!destination.isEmpty()) {
            throw new IllegalStateException("reused world pose stack must be at its root frame");
        }
        destination.setIdentity();
        destination.translate(
                finiteFloat(cameraPosition.x, "cameraPosition.x"),
                finiteFloat(cameraPosition.y, "cameraPosition.y"),
                finiteFloat(cameraPosition.z, "cameraPosition.z")
        );
        if (Objects.requireNonNull(transformSpace, "transformSpace")
                == SubmitTransformSpace.MODEL_VIEW_RELATIVE) {
            Matrix4f cameraToWorld = acquireMatrixScratch().set(Objects.requireNonNull(
                    viewRotationMatrix,
                    "viewRotationMatrix"
            ));
            try {
                float determinant = cameraToWorld.determinant();
                if (!Float.isFinite(determinant) || Math.abs(determinant) < 1.0E-8F) {
                    throw new IllegalArgumentException("camera view rotation matrix must be invertible");
                }
                destination.mulPose(cameraToWorld.invert());
            } finally {
                releaseMatrixScratch(cameraToWorld);
            }
        }
        destination.mulPose(Objects.requireNonNull(submitPrefix, "submitPrefix"));
        destination.mulPose(Objects.requireNonNull(submitPose, "submitPose").pose());
    }

    private static Matrix4f objectToWorld(
            Matrix4f objectToCamera,
            Vec3 cameraPosition,
            Matrix4fc viewRotationMatrix,
            Matrix4fc additionalPrefix,
            SubmitTransformSpace transformSpace
    ) {
        Matrix4f objectToWorld = new Matrix4f()
                .translation(
                        finiteFloat(cameraPosition.x, "cameraPosition.x"),
                        finiteFloat(cameraPosition.y, "cameraPosition.y"),
                        finiteFloat(cameraPosition.z, "cameraPosition.z")
                );
        if (Objects.requireNonNull(transformSpace, "transformSpace")
                == SubmitTransformSpace.MODEL_VIEW_RELATIVE) {
            Matrix4f cameraToWorld = new Matrix4f(Objects.requireNonNull(
                    viewRotationMatrix,
                    "viewRotationMatrix"
            ));
            float determinant = cameraToWorld.determinant();
            if (!Float.isFinite(determinant) || Math.abs(determinant) < 1.0E-8F) {
                throw new IllegalArgumentException("camera view rotation matrix must be invertible");
            }
            objectToWorld.mul(cameraToWorld.invert());
        }
        return objectToWorld
                .mul(Objects.requireNonNull(additionalPrefix, "additionalPrefix"))
                .mul(objectToCamera);
    }

    enum SubmitTransformSpace {
        CAMERA_RELATIVE_WORLD,
        MODEL_VIEW_RELATIVE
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

    private static Matrix4f acquireMatrixScratch() {
        Matrix4f matrix = MATRIX_SCRATCHES.get().pollFirst();
        return matrix == null ? new Matrix4f() : matrix;
    }

    private static void releaseMatrixScratch(Matrix4f matrix) {
        MATRIX_SCRATCHES.get().offerFirst(Objects.requireNonNull(matrix, "matrix").identity());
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
            VanillaMaterialPass material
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
        private VanillaMaterialPass cachedMaterial;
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

        private List<DynamicMeshInstance.FaceMaterial> faceMaterials(
                ModelPart.Cube cube,
                VanillaMaterialPass material
        ) {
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
            return List.copyOf(modelPartCubes(part));
        }

        @Override
        public List<ChildNode> children() {
            Map<String, ModelPart> children = modelPartChildren(part);
            ArrayList<ChildNode> nodes = new ArrayList<>(children.size());
            for (Map.Entry<String, ModelPart> entry : children.entrySet()) {
                nodes.add(new ChildNode(entry.getKey(), new MinecraftPartNode(entry.getValue())));
            }
            return List.copyOf(nodes);
        }
    }

    /** Lazy fallback: never initialized in a transformed Minecraft runtime. */
    private static final class ModelPartFieldAccess {
        private static final VarHandle CUBES = field("cubes", List.class);
        private static final VarHandle CHILDREN = field("children", Map.class);

        private ModelPartFieldAccess() {
        }

        @SuppressWarnings("unchecked")
        private static List<ModelPart.Cube> cubes(ModelPart part) {
            return Objects.requireNonNull((List<ModelPart.Cube>) CUBES.get(part), "model part cubes");
        }

        @SuppressWarnings("unchecked")
        private static Map<String, ModelPart> children(ModelPart part) {
            return Objects.requireNonNull((Map<String, ModelPart>) CHILDREN.get(part), "model part children");
        }

        private static VarHandle field(String name, Class<?> type) {
            try {
                MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(
                        ModelPart.class,
                        MethodHandles.lookup()
                );
                return lookup.findVarHandle(ModelPart.class, name, type);
            } catch (IllegalAccessException | NoSuchFieldException exception) {
                throw new ExceptionInInitializerError(exception);
            }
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

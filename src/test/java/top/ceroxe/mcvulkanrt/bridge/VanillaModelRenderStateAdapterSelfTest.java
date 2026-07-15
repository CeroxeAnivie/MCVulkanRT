package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAsset;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAssetIdAllocator;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/** Locks vanilla ModelPart hierarchy capture and shared-cube asset lifetime. */
public final class VanillaModelRenderStateAdapterSelfTest {
    private static final int STRESS_FRAMES = 4096;
    private static final int STRESS_INSTANCES = 96;

    private VanillaModelRenderStateAdapterSelfTest() {
    }

    public static void main(String[] args) {
        cachesImmutableCubeGeometryByIdentity();
        preservesHierarchyAndWorldCoordinates();
        removesCameraRotationFromWorldCapture();
        preservesVisibilityAndZeroScaleSemantics();
        preservesPerInstanceMaterialAndUvState();
        classifiesShaderDefinesWithoutRenderTypeNames();
        preservesExactVanillaBlendEquations();
        sustainsSharedCubeAnimationPressure();
        System.out.println("VanillaModelRenderStateAdapterSelfTest passed");
    }

    private static void cachesImmutableCubeGeometryByIdentity() {
        ModelPart.Cube cube = cube();
        DynamicMeshAsset first = VanillaModelRenderStateAdapter.asset(cube);
        DynamicMeshAsset second = VanillaModelRenderStateAdapter.asset(cube);
        require(first == second, "one ModelPart.Cube identity must resolve to one immutable asset");
        require(first.faceCount() == 6, "full vanilla cube must preserve six faces");
        require(first.triangleCount() == 12, "full vanilla cube must preserve twelve triangles");
        require(DynamicMeshAssetIdAllocator.domain(first.id())
                        == DynamicMeshAssetIdAllocator.Domain.MODEL_CUBE,
                "model cube asset must use the MODEL_CUBE ID domain");

        float originalX = first.vertexPositions()[0];
        ModelPart.Polygon original = cube.polygons[0];
        cube.polygons[0] = cube.polygons[1];
        requireNear(first.vertexPositions()[0], originalX,
                "asset geometry must not alias mutable vanilla polygon arrays");
        cube.polygons[0] = original;
    }

    private static void preservesHierarchyAndWorldCoordinates() {
        ModelPart.Cube sharedCube = cube();
        FakePart child = new FakePart(
                true,
                false,
                pose -> {
                    pose.translate(0.25F, 0.5F, -0.75F);
                    pose.scale(2.0F, 1.0F, 0.5F);
                },
                List.of(sharedCube),
                List.of()
        );
        FakePart root = new FakePart(
                true,
                false,
                pose -> {
                    pose.translate(1.0F, 2.0F, 3.0F);
                    pose.mulPose(new org.joml.Quaternionf().rotationY((float) (Math.PI * 0.5D)));
                },
                List.of(sharedCube),
                List.of(new VanillaModelRenderStateAdapter.ChildNode("child", child))
        );

        PoseStack submitPose = new PoseStack();
        submitPose.translate(-90.0D, 4.0D, -23.0D);
        Vec3 camera = new Vec3(100.0D, 60.0D, 20.0D);
        PoseStack worldPose = VanillaModelRenderStateAdapter.worldPose(
                submitPose.last().copy(),
                camera,
                new Matrix4f()
        );
        ArrayList<VanillaModelRenderStateAdapter.CapturedCube> captured = new ArrayList<>();
        VanillaModelRenderStateAdapter.capturePartTree(
                root,
                worldPose,
                material(),
                "root",
                captured
        );

        require(captured.size() == 2, "root and child cubes must both be captured");
        Matrix4f expectedRoot = new Matrix4f()
                .translation(100.0F, 60.0F, 20.0F)
                .mul(submitPose.last().pose())
                .translate(1.0F, 2.0F, 3.0F)
                .rotateY((float) (Math.PI * 0.5D));
        Matrix4f expectedChild = new Matrix4f(expectedRoot)
                .translate(0.25F, 0.5F, -0.75F)
                .scale(2.0F, 1.0F, 0.5F);
        assertTransform(captured.get(0).transform(), expectedRoot, "root transform");
        assertTransform(captured.get(1).transform(), expectedChild, "child transform");
        require(captured.get(0).asset() == captured.get(1).asset(),
                "hierarchy instances referencing one cube must share one BLAS asset");
        require(captured.get(1).partPath().equals("root/child"),
                "child path must preserve vanilla hierarchy identity");
    }

    private static void removesCameraRotationFromWorldCapture() {
        Vec3 camera = new Vec3(100.0D, 60.0D, 20.0D);
        Matrix4f firstViewRotation = new Matrix4f().rotateY((float) Math.toRadians(25.0D));
        Matrix4f secondViewRotation = new Matrix4f().rotateY((float) Math.toRadians(-70.0D));
        Matrix4f worldObject = new Matrix4f().translation(132.0F, 68.0F, -14.0F);

        PoseStack firstSubmit = new PoseStack();
        firstSubmit.mulPose(firstViewRotation);
        firstSubmit.translate(32.0F, 8.0F, -34.0F);
        PoseStack secondSubmit = new PoseStack();
        secondSubmit.mulPose(secondViewRotation);
        secondSubmit.translate(32.0F, 8.0F, -34.0F);

        Matrix4f firstWorld = new Matrix4f(VanillaModelRenderStateAdapter.worldPose(
                firstSubmit.last().copy(),
                camera,
                firstViewRotation
        ).last().pose());
        Matrix4f secondWorld = new Matrix4f(VanillaModelRenderStateAdapter.worldPose(
                secondSubmit.last().copy(),
                camera,
                secondViewRotation
        ).last().pose());
        requireMatrixNear(firstWorld, worldObject,
                "inverse view rotation must restore the original object-to-world transform");
        requireMatrixNear(secondWorld, worldObject,
                "camera yaw must not alter a stationary RT TLAS instance transform");
    }

    private static void preservesVisibilityAndZeroScaleSemantics() {
        ModelPart.Cube cube = cube();
        FakePart visibleChild = new FakePart(true, false, pose -> {
        }, List.of(cube), List.of());
        FakePart invisibleRoot = new FakePart(
                false,
                true,
                pose -> {
                },
                List.of(),
                List.of(new VanillaModelRenderStateAdapter.ChildNode("child", visibleChild))
        );
        require(capture(invisibleRoot).isEmpty(), "invisible parent must cull its complete subtree");

        FakePart skipDrawRoot = new FakePart(
                true,
                true,
                pose -> {
                },
                List.of(cube),
                List.of(new VanillaModelRenderStateAdapter.ChildNode("child", visibleChild))
        );
        require(capture(skipDrawRoot).size() == 1,
                "skipDraw must hide only the current part while preserving visible children");

        FakePart zeroScale = new FakePart(
                true,
                false,
                pose -> pose.scale(0.0F, 1.0F, 1.0F),
                List.of(cube),
                List.of()
        );
        require(capture(zeroScale).isEmpty(), "zero-scale vanilla parts must not create singular TLAS instances");
    }

    private static void preservesPerInstanceMaterialAndUvState() {
        ModelPart.Cube cube = cube();
        VanillaModelRenderStateAdapter.UvTransform uvTransform =
                VanillaModelMaterialResolver.uvTransform(new Matrix4f().translation(0.25F, -0.5F, 0.0F));
        VanillaModelRenderStateAdapter.MaterialPass material =
                new VanillaModelRenderStateAdapter.MaterialPass(
                        37,
                        0xCC33_2211,
                        true,
                        true,
                        DynamicMeshInstance.BlendMode.OPAQUE,
                        12,
                        2,
                        0xFF44_3322,
                        false,
                        false,
                        true,
                        3 << 16,
                        uvTransform
                );
        FakePart root = new FakePart(true, false, pose -> {
        }, List.of(cube), List.of());
        List<VanillaModelRenderStateAdapter.CapturedCube> captured = capture(root, material);
        DynamicMeshInstance.FaceMaterial faceMaterial = captured.get(0).faceMaterials().get(0);
        ModelPart.Vertex sourceVertex = cube.polygons[0].vertices()[0];
        require(faceMaterial.textureId() == 37, "model texture ID must remain instance data");
        require(faceMaterial.tintRgba8() == 0xCC33_2211 && faceMaterial.tinted(),
                "model tint must remain instance data");
        require(faceMaterial.alphaCutout() && faceMaterial.lightEmission() == 12,
                "model alpha and emission semantics must remain instance data");
        require(faceMaterial.foilMode() == 2, "model foil semantics must remain instance data");
        require(faceMaterial.outlineRgba8() == 0xFF44_3322 && !faceMaterial.outlineOnly(),
                "model outline semantics must remain instance data");
        require(faceMaterial.overlayCoords() == (3 << 16),
                "model hurt overlay coordinates must remain instance data");
        require(material().withOverlayCoords(3 << 16).overlayCoords()
                        == DynamicMeshInstance.FaceMaterial.NO_OVERLAY_COORDS,
                "a pipeline without Sampler1 overlay ownership must ignore submitted overlay coordinates");
        require(faceMaterial.uv0() == uvTransform.pack(sourceVertex.u(), sourceVertex.v()),
                "model UV transform must be evaluated without changing geometry identity");
    }

    private static void classifiesShaderDefinesWithoutRenderTypeNames() {
        ShaderDefines defines = ShaderDefines.builder()
                .define("ALPHA_CUTOUT", "0.1")
                .define("EMISSIVE")
                .build();
        require(VanillaModelMaterialResolver.hasShaderDefine(defines, "ALPHA_CUTOUT"),
                "valued shader defines must drive alpha-cutout semantics");
        require(VanillaModelMaterialResolver.hasShaderDefine(defines, "EMISSIVE"),
                "flag shader defines must drive emissive semantics");
        require(!VanillaModelMaterialResolver.hasShaderDefine(defines, "DISSOLVE"),
                "absent shader defines must not be inferred from render-type names");
    }

    private static void preservesExactVanillaBlendEquations() {
        require(VanillaModelMaterialResolver.classifyBlendFunction(Optional.empty())
                        == DynamicMeshInstance.BlendMode.OPAQUE,
                "a pipeline without blending must remain opaque");
        require(VanillaModelMaterialResolver.classifyBlendFunction(Optional.of(BlendFunction.TRANSLUCENT))
                        == DynamicMeshInstance.BlendMode.TRANSLUCENT,
                "straight-alpha translucency must retain its equation");
        require(VanillaModelMaterialResolver.classifyBlendFunction(
                        Optional.of(BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA))
                        == DynamicMeshInstance.BlendMode.PREMULTIPLIED_ALPHA,
                "premultiplied-alpha translucency must not collapse into straight alpha");
        require(VanillaModelMaterialResolver.classifyBlendFunction(Optional.of(BlendFunction.ADDITIVE))
                        == DynamicMeshInstance.BlendMode.ADDITIVE,
                "additive material passes must remain additive");
        require(VanillaModelMaterialResolver.classifyBlendFunction(Optional.of(BlendFunction.LIGHTNING))
                        == DynamicMeshInstance.BlendMode.LIGHTNING,
                "source-alpha additive lightning must remain distinct from one-plus-one additive");
        require(VanillaModelMaterialResolver.classifyBlendFunction(Optional.of(BlendFunction.GLINT))
                        == DynamicMeshInstance.BlendMode.OPAQUE,
                "glint remains a foil layer rather than replacing the base blend mode");
    }

    private static void sustainsSharedCubeAnimationPressure() {
        ModelPart.Cube sharedCube = cube();
        int[] phase = {0};
        ArrayList<VanillaModelRenderStateAdapter.ChildNode> children = new ArrayList<>(STRESS_INSTANCES);
        for (int instance = 0; instance < STRESS_INSTANCES; instance++) {
            int instanceIndex = instance;
            FakePart child = new FakePart(
                    true,
                    false,
                    pose -> {
                        float angle = phase[0] * 0.013F + instanceIndex * 0.071F;
                        pose.translate(instanceIndex % 12, instanceIndex / 12, (float) Math.sin(angle));
                        pose.mulPose(new org.joml.Quaternionf().rotationY(angle));
                    },
                    List.of(sharedCube),
                    List.of()
            );
            children.add(new VanillaModelRenderStateAdapter.ChildNode("part" + instance, child));
        }
        FakePart root = new FakePart(true, true, pose -> {
        }, List.of(), List.copyOf(children));
        DynamicMeshAsset expectedAsset = VanillaModelRenderStateAdapter.asset(sharedCube);
        Set<Long> frameChecksums = new HashSet<>();
        long started = System.nanoTime();
        for (int frame = 0; frame < STRESS_FRAMES; frame++) {
            phase[0] = frame;
            List<VanillaModelRenderStateAdapter.CapturedCube> captured = capture(root);
            require(captured.size() == STRESS_INSTANCES, "stress frame lost animated model instances");
            long checksum = 0L;
            for (VanillaModelRenderStateAdapter.CapturedCube cube : captured) {
                require(cube.asset() == expectedAsset, "animated transforms must not rebuild cube assets");
                checksum = checksum * 31L + Float.floatToRawIntBits(cube.transform().m03());
                checksum = checksum * 31L + Float.floatToRawIntBits(cube.transform().m23());
            }
            frameChecksums.add(checksum);
        }
        double elapsedSeconds = (System.nanoTime() - started) / 1_000_000_000.0D;
        require(frameChecksums.size() > STRESS_FRAMES / 2,
                "animated hierarchy stress must produce frame-varying TLAS transforms");
        System.out.println("Vanilla model stress: frames=" + STRESS_FRAMES
                + ", instancesPerFrame=" + STRESS_INSTANCES
                + ", capturesPerSecond=" + Math.round(STRESS_FRAMES / elapsedSeconds));
    }

    private static List<VanillaModelRenderStateAdapter.CapturedCube> capture(
            VanillaModelRenderStateAdapter.PartNode root
    ) {
        return capture(root, material());
    }

    private static List<VanillaModelRenderStateAdapter.CapturedCube> capture(
            VanillaModelRenderStateAdapter.PartNode root,
            VanillaModelRenderStateAdapter.MaterialPass material
    ) {
        ArrayList<VanillaModelRenderStateAdapter.CapturedCube> captured = new ArrayList<>();
        VanillaModelRenderStateAdapter.capturePartTree(
                root,
                new PoseStack(),
                material,
                "root",
                captured
        );
        return List.copyOf(captured);
    }

    private static VanillaModelRenderStateAdapter.MaterialPass material() {
        return new VanillaModelRenderStateAdapter.MaterialPass(
                0,
                0xFFFF_FFFF,
                false,
                false,
                DynamicMeshInstance.BlendMode.OPAQUE,
                0,
                0,
                0,
                false,
                false,
                false,
                DynamicMeshInstance.FaceMaterial.NO_OVERLAY_COORDS,
                VanillaModelRenderStateAdapter.UvTransform.identity()
        );
    }

    private static ModelPart.Cube cube() {
        return new ModelPart.Cube(
                0,
                0,
                -8.0F,
                -8.0F,
                -8.0F,
                16.0F,
                16.0F,
                16.0F,
                0.0F,
                0.0F,
                0.0F,
                false,
                64.0F,
                32.0F,
                EnumSet.allOf(Direction.class)
        );
    }

    private static void assertTransform(
            DynamicMeshInstance.AffineTransform actual,
            Matrix4f expected,
            String message
    ) {
        float[] values = {
                expected.m00(), expected.m10(), expected.m20(), expected.m30(),
                expected.m01(), expected.m11(), expected.m21(), expected.m31(),
                expected.m02(), expected.m12(), expected.m22(), expected.m32()
        };
        for (int index = 0; index < values.length; index++) {
            requireNear(actual.value(index), values[index], message + " element=" + index);
        }
    }

    private static void requireNear(float actual, float expected, String message) {
        if (Math.abs(actual - expected) > 1.0E-5F) {
            throw new AssertionError(message + ": expected=" + expected + ", actual=" + actual);
        }
    }

    private static void requireMatrixNear(Matrix4f actual, Matrix4f expected, String message) {
        float[] actualValues = new float[16];
        float[] expectedValues = new float[16];
        actual.get(actualValues);
        expected.get(expectedValues);
        for (int index = 0; index < actualValues.length; index++) {
            requireNear(actualValues[index], expectedValues[index], message + " element=" + index);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private record FakePart(
            boolean visible,
            boolean skipDraw,
            Consumer<PoseStack> transform,
            List<ModelPart.Cube> cubes,
            List<VanillaModelRenderStateAdapter.ChildNode> children
    ) implements VanillaModelRenderStateAdapter.PartNode {
        private FakePart {
            transform = java.util.Objects.requireNonNull(transform, "transform");
            cubes = List.copyOf(cubes);
            children = List.copyOf(children);
        }

        @Override
        public void applyTransform(PoseStack poseStack) {
            transform.accept(poseStack);
        }
    }
}

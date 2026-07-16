package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.SharedConstants;
import net.minecraft.client.renderer.entity.state.ItemEntityRenderState;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix4f;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAsset;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtBlendMode;
import top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection;

import java.util.ArrayList;
import java.util.List;

/** Replays the exact Minecraft 26.2 ItemEntityRenderer transform sequence. */
public final class VanillaItemRenderStateAdapterSelfTest {
    private static final float ITEM_MIN_HOVER_HEIGHT = 0.0625F;
    private static final float ITEM_BUNDLE_OFFSET_SCALE = 0.15F;

    private VanillaItemRenderStateAdapterSelfTest() {
    }

    public static void main(String[] args) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        matchesThreeDimensionalVanillaStackTransforms();
        matchesFlatVanillaStackTransforms();
        preservesStableIdentityLightAndSharedAsset();
        rejectsInvalidIdentityAndEmptyCount();
        System.out.println("VanillaItemRenderStateAdapterSelfTest passed");
    }

    private static void matchesThreeDimensionalVanillaStackTransforms() {
        ItemEntityRenderState state = itemState(5, 0x5A17, 37.25F, 0.7F);
        AABB bounds = new AABB(-0.35D, -0.2D, -0.3D, 0.35D, 0.8D, 0.3D);
        DynamicMeshAsset asset = meshAsset();
        List<DynamicRenderScene.DynamicPrimitive> primitives =
                VanillaItemRenderStateAdapter.createDroppedItemInstances(
                        42L,
                        state,
                        asset,
                        meshMaterials(),
                        bounds
                );

        Matrix4f base = vanillaBaseTransform(state, bounds);
        ArrayList<Matrix4f> expected = new ArrayList<>();
        expected.add(new Matrix4f(base));
        RandomSource random = RandomSource.create(state.seed);
        for (int copy = 1; copy < state.count; copy++) {
            expected.add(new Matrix4f(base).translate(
                    signedOffset(random, ITEM_BUNDLE_OFFSET_SCALE),
                    signedOffset(random, ITEM_BUNDLE_OFFSET_SCALE),
                    signedOffset(random, ITEM_BUNDLE_OFFSET_SCALE)
            ));
        }
        assertTransforms(primitives, expected, "3D item stack");
    }

    private static void matchesFlatVanillaStackTransforms() {
        ItemEntityRenderState state = itemState(4, 0x1234, 12.5F, 1.1F);
        AABB bounds = new AABB(-0.5D, 0.0D, -0.015625D, 0.5D, 1.0D, 0.015625D);
        DynamicMeshAsset asset = meshAsset();
        List<DynamicRenderScene.DynamicPrimitive> primitives =
                VanillaItemRenderStateAdapter.createDroppedItemInstances(
                        73L,
                        state,
                        asset,
                        meshMaterials(),
                        bounds
                );

        float offsetZ = (float) bounds.getZsize() * 1.5F;
        Matrix4f stacked = vanillaBaseTransform(state, bounds)
                .translate(0.0F, 0.0F, -(offsetZ * (state.count - 1) / 2.0F));
        ArrayList<Matrix4f> expected = new ArrayList<>();
        expected.add(new Matrix4f(stacked));
        stacked.translate(0.0F, 0.0F, offsetZ);
        RandomSource random = RandomSource.create(state.seed);
        for (int copy = 1; copy < state.count; copy++) {
            expected.add(new Matrix4f(stacked).translate(
                    signedOffset(random, ITEM_BUNDLE_OFFSET_SCALE * 0.5F),
                    signedOffset(random, ITEM_BUNDLE_OFFSET_SCALE * 0.5F),
                    0.0F
            ));
            stacked.translate(0.0F, 0.0F, offsetZ);
        }
        assertTransforms(primitives, expected, "flat item stack");
    }

    private static void preservesStableIdentityLightAndSharedAsset() {
        ItemEntityRenderState state = itemState(5, 99, 4.0F, 0.25F);
        state.lightCoords = 0x00D0_00A0;
        DynamicMeshAsset asset = meshAsset();
        List<DynamicRenderScene.DynamicPrimitive> primitives =
                VanillaItemRenderStateAdapter.createDroppedItemInstances(
                        0xFFFF_FFFFL,
                        state,
                        asset,
                        meshMaterials(),
                        new AABB(-0.5D, 0.0D, -0.25D, 0.5D, 1.0D, 0.25D)
                );

        require(primitives.size() == 5, "Minecraft rendered item amount must remain in the 1-5 range");
        for (int copy = 0; copy < primitives.size(); copy++) {
            DynamicRenderScene.DynamicPrimitive primitive = primitives.get(copy);
            require(primitive.id() == VanillaItemRenderStateAdapter.droppedItemPrimitiveId(0xFFFF_FFFFL, copy),
                    "dropped-item primitive id mismatch at copy " + copy);
            require(primitive.packedLight() == state.lightCoords,
                    "dropped-item packed light mismatch at copy " + copy);
            require(primitive.meshInstance().asset() == asset,
                    "all stack copies must share one immutable mesh asset");
            require(primitive.usesTlasGeometry(), "real dropped-item meshes must use TLAS geometry");
            require(!primitive.usesAnalyticFastPath(), "real dropped-item meshes must not be double-rendered analytically");
        }
    }

    private static void rejectsInvalidIdentityAndEmptyCount() {
        ItemEntityRenderState state = itemState(0, 1, 0.0F, 0.0F);
        List<DynamicRenderScene.DynamicPrimitive> empty =
                VanillaItemRenderStateAdapter.createDroppedItemInstances(
                        1L,
                        state,
                        meshAsset(),
                        meshMaterials(),
                        new AABB(-0.5D, 0.0D, -0.5D, 0.5D, 1.0D, 0.5D)
                );
        require(empty.isEmpty(), "zero rendered amount must produce no TLAS instances");
        expectFailure(() -> VanillaItemRenderStateAdapter.droppedItemPrimitiveId(-1L, 0));
        expectFailure(() -> VanillaItemRenderStateAdapter.droppedItemPrimitiveId(0x1_0000_0000L, 0));
        expectFailure(() -> VanillaItemRenderStateAdapter.droppedItemPrimitiveId(1L, 256));
    }

    private static ItemEntityRenderState itemState(int count, int seed, float ageInTicks, float bobOffset) {
        ItemEntityRenderState state = new ItemEntityRenderState();
        state.x = 12.25D;
        state.y = 63.5D;
        state.z = -7.75D;
        state.count = count;
        state.seed = seed;
        state.ageInTicks = ageInTicks;
        state.bobOffset = bobOffset;
        state.lightCoords = 0x00F0_00F0;
        return state;
    }

    private static Matrix4f vanillaBaseTransform(ItemEntityRenderState state, AABB bounds) {
        float minimumOffsetY = -(float) bounds.minY + ITEM_MIN_HOVER_HEIGHT;
        float bob = Mth.sin(state.ageInTicks / 10.0F + state.bobOffset) * 0.1F + 0.1F;
        return new Matrix4f()
                .translation((float) state.x, (float) state.y, (float) state.z)
                .translate(0.0F, bob + minimumOffsetY, 0.0F)
                .rotateY(ItemEntity.getSpin(state.ageInTicks, state.bobOffset));
    }

    private static float signedOffset(RandomSource random, float scale) {
        return (random.nextFloat() * 2.0F - 1.0F) * scale;
    }

    private static void assertTransforms(
            List<DynamicRenderScene.DynamicPrimitive> actual,
            List<Matrix4f> expected,
            String message
    ) {
        require(actual.size() == expected.size(), message + " copy count mismatch");
        for (int copy = 0; copy < expected.size(); copy++) {
            DynamicMeshInstance.AffineTransform actualTransform = actual.get(copy).meshInstance().transform();
            float[] expectedValues = affineValues(expected.get(copy));
            for (int element = 0; element < expectedValues.length; element++) {
                requireNear(actualTransform.value(element), expectedValues[element],
                        message + " copy=" + copy + " element=" + element);
            }
        }
    }

    private static float[] affineValues(Matrix4f matrix) {
        return new float[]{
                matrix.m00(), matrix.m10(), matrix.m20(), matrix.m30(),
                matrix.m01(), matrix.m11(), matrix.m21(), matrix.m31(),
                matrix.m02(), matrix.m12(), matrix.m22(), matrix.m32()
        };
    }

    private static DynamicMeshAsset meshAsset() {
        return new DynamicMeshAsset(
                9001L,
                1L,
                new float[]{
                        -0.5F, 0.0F, -0.5F,
                        0.5F, 0.0F, -0.5F,
                        0.5F, 1.0F, 0.5F,
                        -0.5F, 1.0F, 0.5F
                },
                new int[]{0, 1, 2, 0, 2, 3},
                List.of(new DynamicMeshAsset.Face(FaceDirection.POSITIVE_Y.ordinal(), true))
        );
    }

    private static List<DynamicMeshInstance.FaceMaterial> meshMaterials() {
        return List.of(new DynamicMeshInstance.FaceMaterial(
                1,
                0,
                1,
                2,
                3,
                0xFFFF_FFFF,
                false,
                false,
                RtBlendMode.OPAQUE,
                0,
                0,
                0,
                false,
                false,
                DynamicMeshInstance.FaceMaterial.NO_OVERLAY_COORDS
        ));
    }

    private static RuntimeException expectFailure(Runnable runnable) {
        try {
            runnable.run();
        } catch (RuntimeException ex) {
            return ex;
        }
        throw new AssertionError("expected failure");
    }

    private static void requireNear(float actual, float expected, String message) {
        if (Math.abs(actual - expected) > 1.0E-6F) {
            throw new AssertionError(message + ": expected=" + expected + ", actual=" + actual);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}

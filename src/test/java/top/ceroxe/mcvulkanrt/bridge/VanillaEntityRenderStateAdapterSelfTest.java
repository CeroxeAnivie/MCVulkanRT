package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.ItemEntityRenderState;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;

public final class VanillaEntityRenderStateAdapterSelfTest {
    private VanillaEntityRenderStateAdapterSelfTest() {
    }

    public static void main(String[] args) {
        preservesVanillaEntityBoundsAndLight();
        filtersInvisibleEntities();
        namespacesStableIdsByPrimitiveKind();
        distinguishesOutlineAndFireColorPolicies();
        System.out.println("VanillaEntityRenderStateAdapterSelfTest passed");
    }

    private static void preservesVanillaEntityBoundsAndLight() {
        EntityRenderState state = new EntityRenderState();
        state.x = 12.5D;
        state.y = 64.0D;
        state.z = -3.25D;
        state.boundingBoxWidth = 0.6F;
        state.boundingBoxHeight = 1.8F;
        state.lightCoords = 0x00D000A0;

        DynamicRenderScene.DynamicPrimitive primitive = VanillaEntityRenderStateAdapter.primitive(
                42L,
                "test-entity",
                state
        );
        require(primitive != null, "visible entity must produce an RT primitive");
        require(primitive.kind() == DynamicRenderScene.PrimitiveKind.ENTITY, "entity kind mismatch");
        require(primitive.geometryKind() == DynamicRenderScene.PrimitiveGeometryKind.IMPOSTOR,
                "first entity path must remain analytic and avoid BLAS churn");
        requireNear(primitive.radiusX(), 0.3F, "entity horizontal radius mismatch");
        requireNear(primitive.radiusY(), 0.9F, "entity vertical radius mismatch");
        requireNear(primitive.radiusZ(), 0.3F, "entity depth radius mismatch");
        requireNear((float) primitive.y(), 64.9F, "entity center must be lifted by half vanilla height");
        require(primitive.packedLight() == state.lightCoords, "entity packed light mismatch");
    }

    private static void filtersInvisibleEntities() {
        EntityRenderState state = new EntityRenderState();
        state.isInvisible = true;
        state.boundingBoxWidth = 1.0F;
        state.boundingBoxHeight = 1.0F;
        require(VanillaEntityRenderStateAdapter.primitive(7L, "hidden", state) == null,
                "invisible vanilla entities must not leak into RT output");
    }

    private static void namespacesStableIdsByPrimitiveKind() {
        EntityRenderState entityState = new EntityRenderState();
        entityState.boundingBoxWidth = 1.0F;
        entityState.boundingBoxHeight = 2.0F;
        ItemEntityRenderState itemState = new ItemEntityRenderState();
        itemState.boundingBoxWidth = 0.25F;
        itemState.boundingBoxHeight = 0.25F;

        DynamicRenderScene.DynamicPrimitive entity = VanillaEntityRenderStateAdapter.primitive(99L, "entity", entityState);
        DynamicRenderScene.DynamicPrimitive item = VanillaEntityRenderStateAdapter.primitive(99L, "item", itemState);
        require(entity.id() != item.id(), "entity and dropped-item IDs must not alias across primitive namespaces");
        require(item.kind() == DynamicRenderScene.PrimitiveKind.DROPPED_ITEM, "item state must map to dropped item");
        require(entity.id() == VanillaEntityRenderStateAdapter.primitiveId(entity.kind(), 99L),
                "entity primitive ID must remain deterministic");
    }

    private static void distinguishesOutlineAndFireColorPolicies() {
        int outlined = VanillaEntityRenderStateAdapter.stableRgba(
                "entity",
                DynamicRenderScene.PrimitiveKind.ENTITY,
                0x00112233,
                false
        );
        require(outlined == 0xFF332211, "outline ARGB must convert to shader RGBA packing");
        int normal = VanillaEntityRenderStateAdapter.stableRgba(
                "entity",
                DynamicRenderScene.PrimitiveKind.ENTITY,
                0,
                false
        );
        int burning = VanillaEntityRenderStateAdapter.stableRgba(
                "entity",
                DynamicRenderScene.PrimitiveKind.ENTITY,
                0,
                true
        );
        require(normal != burning, "fire animation state must remain visible in the RT material policy");
        require((burning & 0xFF) == 0xFF, "burning entity red channel must be saturated");
    }

    private static void requireNear(float actual, float expected, String message) {
        if (Math.abs(actual - expected) > 1.0E-5F) {
            throw new AssertionError(message + ": expected=" + expected + ", actual=" + actual);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}

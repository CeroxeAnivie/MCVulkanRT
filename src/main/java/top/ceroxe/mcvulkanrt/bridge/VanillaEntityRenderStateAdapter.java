package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.ItemClusterRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;

import java.util.Objects;

/**
 * Converts vanilla's frame-owned entity extraction result into immutable RT facts.
 *
 * <p>The first RT entity path deliberately uses analytic ellipsoids rather than
 * retaining Minecraft renderer/model objects. This preserves stable entity IDs,
 * vanilla visibility, bounding dimensions, and packed light without forcing
 * every animated entity through a BLAS rebuild. A later model-geometry path can
 * replace the same IDs with {@code MODEL} primitives without changing lifetime
 * or collector semantics.</p>
 */
public final class VanillaEntityRenderStateAdapter {
    private static final float MIN_RADIUS = 0.0625F;

    private VanillaEntityRenderStateAdapter() {
    }

    public static DynamicRenderScene.DynamicPrimitive primitive(Entity entity, EntityRenderState state) {
        Objects.requireNonNull(entity, "entity");
        return primitive(
                Integer.toUnsignedLong(entity.getId()),
                entity.getClass().getSimpleName(),
                state
        );
    }

    public static DynamicRenderScene.DynamicPrimitive primitive(
            long entityId,
            String fallbackDebugName,
            EntityRenderState state
    ) {
        if (entityId < 0L || entityId > 0xFFFF_FFFFL) {
            throw new IllegalArgumentException("entityId must be an unsigned 32-bit value");
        }
        Objects.requireNonNull(state, "state");
        if (state.isInvisible || !finitePosition(state)) {
            return null;
        }

        DynamicRenderScene.PrimitiveKind kind = state instanceof ItemClusterRenderState
                ? DynamicRenderScene.PrimitiveKind.DROPPED_ITEM
                : DynamicRenderScene.PrimitiveKind.ENTITY;
        float radiusX = Math.max(MIN_RADIUS, state.boundingBoxWidth * 0.5F);
        float radiusY = Math.max(MIN_RADIUS, state.boundingBoxHeight * 0.5F);
        float radiusZ = radiusX;
        if (state instanceof ItemClusterRenderState itemState && !itemState.item.isEmpty()) {
            AABB modelBounds = itemState.item.getModelBoundingBox();
            radiusX = positiveHalfExtent(modelBounds.getXsize(), radiusX);
            radiusY = positiveHalfExtent(modelBounds.getYsize(), radiusY);
            radiusZ = positiveHalfExtent(modelBounds.getZsize(), radiusZ);
        }

        String debugName = state.entityType == null
                ? Objects.requireNonNullElse(fallbackDebugName, "entity")
                : state.entityType.toShortString();
        int materialRgba = stableRgba(debugName, kind, state.outlineColor, state.displayFireAnimation);
        return new DynamicRenderScene.DynamicPrimitive(
                primitiveId(kind, entityId),
                kind,
                DynamicRenderScene.PrimitiveGeometryKind.IMPOSTOR,
                state.x,
                state.y + radiusY,
                state.z,
                0.0F,
                0.0F,
                0.0F,
                radiusX,
                radiusY,
                radiusZ,
                materialRgba,
                0,
                state.lightCoords,
                true,
                debugName
        );
    }

    static long primitiveId(DynamicRenderScene.PrimitiveKind kind, long entityId) {
        Objects.requireNonNull(kind, "kind");
        if (entityId < 0L || entityId > 0xFFFF_FFFFL) {
            throw new IllegalArgumentException("entityId must be an unsigned 32-bit value");
        }
        return ((long) kind.ordinal() + 1L) << 56 | entityId;
    }

    static int stableRgba(
            String debugName,
            DynamicRenderScene.PrimitiveKind kind,
            int outlineColor,
            boolean displayFireAnimation
    ) {
        if (outlineColor != 0) {
            return argbToRgba8(outlineColor | 0xFF00_0000);
        }
        int hash = Objects.requireNonNullElse(debugName, "entity").hashCode() ^ kind.ordinal() * 0x9E37_79B9;
        hash ^= hash >>> 16;
        int red = 72 + (hash & 0x9F);
        int green = 72 + ((hash >>> 8) & 0x9F);
        int blue = 72 + ((hash >>> 16) & 0x9F);
        if (displayFireAnimation) {
            red = 255;
            green = Math.max(green, 96);
            blue = Math.min(blue, 48);
        }
        return red | (green << 8) | (blue << 16) | 0xFF00_0000;
    }

    private static boolean finitePosition(EntityRenderState state) {
        return Double.isFinite(state.x) && Double.isFinite(state.y) && Double.isFinite(state.z);
    }

    private static float positiveHalfExtent(double extent, float fallback) {
        if (!Double.isFinite(extent) || extent <= 0.0D) {
            return fallback;
        }
        return Math.max(MIN_RADIUS, (float) extent * 0.5F);
    }

    private static int argbToRgba8(int argb) {
        int alpha = (argb >>> 24) & 0xFF;
        int red = (argb >>> 16) & 0xFF;
        int green = (argb >>> 8) & 0xFF;
        int blue = argb & 0xFF;
        return red | (green << 8) | (blue << 16) | (alpha << 24);
    }
}

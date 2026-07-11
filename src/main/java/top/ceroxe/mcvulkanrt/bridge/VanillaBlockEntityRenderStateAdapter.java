package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.core.BlockPos;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;

import java.util.Objects;

/** Converts vanilla's culled block-entity render state into a stable RT fact. */
public final class VanillaBlockEntityRenderStateAdapter {
    private static final long BLOCK_ENTITY_ID_NAMESPACE = 0x0300_0000_0000_0000L;

    private VanillaBlockEntityRenderStateAdapter() {
    }

    public static DynamicRenderScene.DynamicPrimitive primitive(BlockEntityRenderState state) {
        Objects.requireNonNull(state, "state");
        BlockPos position = Objects.requireNonNullElse(state.blockPos, BlockPos.ZERO);
        return primitive(position, state.getClass().getSimpleName(), state.lightCoords, state.breakProgress != null);
    }

    public static DynamicRenderScene.DynamicPrimitive primitive(
            BlockPos position,
            String debugName,
            int lightCoords,
            boolean breaking
    ) {
        Objects.requireNonNull(position, "position");
        String name = Objects.requireNonNullElse(debugName, "blockEntity");
        int materialRgba = stableRgba(name, breaking);
        return new DynamicRenderScene.DynamicPrimitive(
                primitiveId(position, name),
                DynamicRenderScene.PrimitiveKind.BLOCK_ENTITY,
                DynamicRenderScene.PrimitiveGeometryKind.IMPOSTOR,
                position.getX() + 0.5D,
                position.getY() + 0.5D,
                position.getZ() + 0.5D,
                0.0F,
                0.0F,
                0.0F,
                0.5F,
                0.5F,
                0.5F,
                materialRgba,
                0,
                lightCoords,
                true,
                name
        );
    }

    static long primitiveId(BlockPos position, String debugName) {
        Objects.requireNonNull(position, "position");
        long value = position.asLong() ^ Integer.toUnsignedLong(Objects.requireNonNullElse(debugName, "blockEntity").hashCode());
        value ^= value >>> 33;
        value *= 0xFF51AFD7ED558CCDL;
        value ^= value >>> 33;
        value *= 0xC4CEB9FE1A85EC53L;
        value ^= value >>> 33;
        return BLOCK_ENTITY_ID_NAMESPACE | (value & 0x00FF_FFFF_FFFF_FFFFL);
    }

    static int stableRgba(String debugName, boolean breaking) {
        int hash = Objects.requireNonNullElse(debugName, "blockEntity").hashCode();
        hash ^= hash >>> 16;
        int red = 80 + (hash & 0x7F);
        int green = 80 + ((hash >>> 8) & 0x7F);
        int blue = 80 + ((hash >>> 16) & 0x7F);
        if (breaking) {
            red = Math.min(255, red + 48);
            green = Math.max(32, green - 32);
            blue = Math.max(32, blue - 32);
        }
        return red | (green << 8) | (blue << 16) | 0xFF00_0000;
    }
}

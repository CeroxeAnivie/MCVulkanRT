package top.ceroxe.mcvulkanrt.integration.actor;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;

/**
 * Minecraft-only copier. Mutable Entity and RenderState references never leave these methods.
 */
public final class MinecraftActorRenderStateAdapter {
    private static final int FLAG_INVISIBLE = 1;
    private static final int FLAG_DISCRETE = 1 << 1;
    private static final int FLAG_FIRE = 1 << 2;
    private static final int FLAG_PASSENGER_OFFSET = 1 << 3;
    private static final int FLAG_NAME_TAG = 1 << 4;
    private static final int FLAG_SCORE_TEXT = 1 << 5;
    private static boolean capturingFrame;

    private MinecraftActorRenderStateAdapter() {
    }

    public static void beginFrame() {
        beginFrame(false);
    }

    public static void beginFrame(boolean netherLighting) {
        capturingFrame = McAuthorityObservers.beginActorFrame(
                netherLighting
                        ? RtActorDirectionalLightingProfile.NETHER
                        : RtActorDirectionalLightingProfile.DEFAULT
        );
        if (capturingFrame && !MinecraftActorModelCapture.beginFrame()) {
            capturingFrame = false;
            McAuthorityObservers.markActorStateFailure(
                    new IllegalStateException("actor model resource generation is unavailable")
            );
            McAuthorityObservers.abortActorFrame();
        }
    }

    public static void endFrame() {
        if (!capturingFrame) return;
        capturingFrame = false;
        if (MinecraftActorModelCapture.endFrame()) {
            McAuthorityObservers.endActorFrame();
        } else {
            McAuthorityObservers.abortActorFrame();
        }
    }

    public static void abortFrame() {
        if (!capturingFrame) return;
        capturingFrame = false;
        MinecraftActorModelCapture.abortFrame();
        McAuthorityObservers.abortActorFrame();
    }

    public static void captureTick(Entity entity) {
        try {
            if (!(entity.level() instanceof ClientLevel level)) return;
            AABB bounds = entity.getBoundingBox();
            var uuid = entity.getUUID();
            McAuthorityObservers.captureEntityCommon(
                    entity.getId(),
                    BuiltInRegistries.ENTITY_TYPE.getId(entity.getType()),
                    uuid.getMostSignificantBits(),
                    uuid.getLeastSignificantBits(),
                    SectionPos.asLong(
                            SectionPos.blockToSectionCoord(entity.getBlockX()),
                            SectionPos.blockToSectionCoord(entity.getBlockY()),
                            SectionPos.blockToSectionCoord(entity.getBlockZ())
                    ),
                    entity.getX(), entity.getY(), entity.getZ(),
                    entity.getYRot(), entity.getXRot(),
                    bounds.minX, bounds.minY, bounds.minZ,
                    bounds.maxX, bounds.maxY, bounds.maxZ,
                    LightCoordsUtil.getLightCoords(level, entity.blockPosition())
            );
        } catch (Throwable failure) {
            McAuthorityObservers.markActorStateFailure(failure);
        }
    }

    public static void captureVisible(Entity entity, EntityRenderState state) {
        if (!capturingFrame) return;
        try {
            ((RtEntityRenderStateIdentityCarrier) (Object) state).mcvulkanrt$setEntityId(entity.getId());
            var uuid = entity.getUUID();
            AABB bounds = entity.getBoundingBox();
            int flags = (state.isInvisible ? FLAG_INVISIBLE : 0)
                    | (state.isDiscrete ? FLAG_DISCRETE : 0)
                    | (state.displayFireAnimation ? FLAG_FIRE : 0)
                    | (state.passengerOffset != null ? FLAG_PASSENGER_OFFSET : 0)
                    | (state.nameTag != null ? FLAG_NAME_TAG : 0)
                    | (state.scoreText != null ? FLAG_SCORE_TEXT : 0);
            McAuthorityObservers.captureVisibleEntity(
                    entity.getId(),
                    BuiltInRegistries.ENTITY_TYPE.getId(entity.getType()),
                    uuid.getMostSignificantBits(),
                    uuid.getLeastSignificantBits(),
                    SectionPos.asLong(
                            SectionPos.blockToSectionCoord(entity.getBlockX()),
                            SectionPos.blockToSectionCoord(entity.getBlockY()),
                            SectionPos.blockToSectionCoord(entity.getBlockZ())
                    ),
                    state.x, state.y, state.z,
                    entity.getYRot(), entity.getXRot(),
                    bounds.minX, bounds.minY, bounds.minZ,
                    bounds.maxX, bounds.maxY, bounds.maxZ,
                    state.ageInTicks,
                    state.boundingBoxWidth, state.boundingBoxHeight, state.eyeHeight,
                    state.distanceToCameraSq, state.lightCoords, state.outlineColor, flags,
                    state.leashStates == null ? 0 : state.leashStates.size(),
                    state.shadowPieces.size(),
                    state.getClass().getName().hashCode()
            );
        } catch (Throwable failure) {
            McAuthorityObservers.markActorStateFailure(failure);
        }
    }

    public static void captureVisible(
            BlockEntity blockEntity,
            BlockEntityRenderState state,
            boolean globallyRendered
    ) {
        if (!capturingFrame) return;
        try {
            ((RtBlockEntityRenderStateIdentityCarrier) (Object) state)
                    .mcvulkanrt$setBlockPos(blockEntity.getBlockPos().asLong());
            int breakingProgress = state.breakProgress == null
                    ? -1 : state.breakProgress.progress();
            McAuthorityObservers.captureVisibleBlockEntity(
                    blockEntity.getBlockPos().asLong(),
                    BuiltInRegistries.BLOCK_ENTITY_TYPE.getId(blockEntity.getType()),
                    Block.getId(blockEntity.getBlockState()),
                    state.lightCoords,
                    breakingProgress,
                    state.getClass().getName().hashCode(),
                    globallyRendered
            );
        } catch (Throwable failure) {
            McAuthorityObservers.markActorStateFailure(failure);
        }
    }
}

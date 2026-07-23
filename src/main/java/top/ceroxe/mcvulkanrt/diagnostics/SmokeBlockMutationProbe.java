package top.ceroxe.mcvulkanrt.diagnostics;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import top.ceroxe.mcvulkanrt.MCVulkanRT;

/**
 * Executes one bounded remove/restore pair in a managed smoke world.
 *
 * <p>The probe is deliberately disabled unless the smoke launcher sets its
 * property. Both writes use {@link ClientLevel#setBlock(BlockPos, BlockState,
 * int, int)}, which is the same authoritative client mutation boundary used
 * by prediction and server verification. This gives the lifecycle recorder a
 * real mutation transaction without simulating mouse input.</p>
 */
public final class SmokeBlockMutationProbe {
    private static final String ENABLED_PROPERTY = "mcvulkanrt.smokeMutation.enabled";
    private static final int RESTORE_AFTER_FRAMES = 40;
    private static final int UPDATE_FLAGS = 3;
    private static final int UPDATE_LIMIT = 512;

    private static Phase phase = Phase.WAITING;
    private static BlockPos target;
    private static BlockState original;
    private static long removalFrame;

    private SmokeBlockMutationProbe() {
    }

    /** Runs on Minecraft's client thread after the frame's renderer publication. */
    public static void afterFrame(long frameSequence) {
        if (!Boolean.getBoolean(ENABLED_PROPERTY) || phase == Phase.COMPLETE) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft == null ? null : minecraft.level;
        if (level == null || minecraft.player == null) {
            return;
        }
        if (phase == Phase.WAITING) {
            target = findMutationTarget(level, minecraft.player.blockPosition());
            if (target == null) {
                return;
            }
            original = level.getBlockState(target);
            boolean changed = level.setBlock(target, Blocks.AIR.defaultBlockState(), UPDATE_FLAGS, UPDATE_LIMIT);
            if (!changed) {
                phase = Phase.COMPLETE;
                MCVulkanRT.LOGGER.warn("mcvulkanrt smoke mutation: stage=remove, result=rejected, target={}", target);
                return;
            }
            removalFrame = frameSequence;
            phase = Phase.REMOVED;
            MCVulkanRT.LOGGER.info(
                    "mcvulkanrt smoke mutation: stage=remove, result=accepted, target={}, original={}",
                    target,
                    original
            );
            return;
        }
        if (phase == Phase.REMOVED && frameSequence - removalFrame >= RESTORE_AFTER_FRAMES) {
            boolean changed = level.setBlock(target, original, UPDATE_FLAGS, UPDATE_LIMIT);
            phase = Phase.COMPLETE;
            MCVulkanRT.LOGGER.info(
                    "mcvulkanrt smoke mutation: stage=restore, result={}, target={}, original={}, waitedFrames={}",
                    changed ? "accepted" : "rejected",
                    target,
                    original,
                    frameSequence - removalFrame
            );
        }
    }

    private static BlockPos findMutationTarget(ClientLevel level, BlockPos playerPos) {
        for (int radius = 0; radius <= 2; radius++) {
            for (int offsetZ = -radius; offsetZ <= radius; offsetZ++) {
                for (int offsetX = -radius; offsetX <= radius; offsetX++) {
                    for (int y = playerPos.getY() - 1; y >= level.getMinY(); y--) {
                        BlockPos candidate = new BlockPos(playerPos.getX() + offsetX, y, playerPos.getZ() + offsetZ);
                        BlockState state = level.getBlockState(candidate);
                        if (!state.isAir() && state.getFluidState().isEmpty()) {
                            return candidate;
                        }
                    }
                }
            }
        }
        return null;
    }

    private enum Phase {
        WAITING,
        REMOVED,
        COMPLETE
    }
}

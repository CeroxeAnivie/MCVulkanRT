package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/**
 * Sole bridge owner of a successful Minecraft block-state mutation's affected
 * terrain sections.
 *
 * <p>The CFR contract is deliberately represented at this boundary: a
 * {@code false} result from {@code Level#setBlock} means no state transition
 * occurred and therefore produces no renderer fact. For a successful change,
 * vanilla dirties the block-space 3x3x3 neighborhood. Converting that compact
 * neighborhood to section coordinates, then deduplicating it, preserves every
 * boundary dependency without the old 3x3x3-section (27-section) flood.</p>
 *
 * <p>This owner does not capture voxels, schedule workers, or publish to the
 * renderer. {@link MinecraftSourceAdmissionOwner} remains the sole generation
 * owner. Its only external effect is an explicit request for each affected
 * section, which keeps mutation semantics independently testable.</p>
 */
final class MinecraftBlockMutationOwner {
    private final RefreshRequestSink refreshRequests;

    MinecraftBlockMutationOwner(RefreshRequestSink refreshRequests) {
        this.refreshRequests = Objects.requireNonNull(refreshRequests, "refreshRequests");
    }

    MutationObservation observeBlockStateChange(ClientLevel level, BlockPos position, boolean changed) {
        MutationObservation observation = plan(position, changed);
        if (level == null || !observation.applied()) {
            return MutationObservation.notApplied();
        }
        for (SectionKey section : observation.affectedSections()) {
            refreshRequests.requestMutationRefresh(level, section);
        }
        return observation;
    }

    /** Pure CFR-derived decision: no successful state transition means no renderer fact. */
    static MutationObservation plan(BlockPos position, boolean changed) {
        if (!changed || position == null) {
            return MutationObservation.notApplied();
        }
        return new MutationObservation(true, affectedSections(position));
    }

    /**
     * Returns the unique sections touched by vanilla's block-space dirty
     * neighborhood. This is pure so it can serve as an offline parity contract.
     */
    static List<SectionKey> affectedSections(BlockPos position) {
        Objects.requireNonNull(position, "position");
        LinkedHashSet<SectionKey> keys = new LinkedHashSet<>(8);
        for (long z = (long) position.getZ() - 1L; z <= (long) position.getZ() + 1L; z++) {
            for (long x = (long) position.getX() - 1L; x <= (long) position.getX() + 1L; x++) {
                for (long y = (long) position.getY() - 1L; y <= (long) position.getY() + 1L; y++) {
                    keys.add(new SectionKey(
                            blockToSectionCoord(x),
                            blockToSectionCoord(y),
                            blockToSectionCoord(z)
                    ));
                }
            }
        }
        return List.copyOf(keys);
    }

    private static int blockToSectionCoord(long blockCoordinate) {
        return Math.toIntExact(Math.floorDiv(blockCoordinate, 16L));
    }

    @FunctionalInterface
    interface RefreshRequestSink {
        void requestMutationRefresh(ClientLevel level, SectionKey section);
    }

    record MutationObservation(boolean applied, List<SectionKey> affectedSections) {
        MutationObservation {
            affectedSections = List.copyOf(Objects.requireNonNull(affectedSections, "affectedSections"));
            if (!applied && !affectedSections.isEmpty()) {
                throw new IllegalArgumentException("unapplied mutation cannot affect renderer sections");
            }
        }

        static MutationObservation notApplied() {
            return new MutationObservation(false, List.of());
        }
    }
}

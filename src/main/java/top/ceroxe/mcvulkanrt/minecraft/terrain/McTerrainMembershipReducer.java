package top.ceroxe.mcvulkanrt.minecraft.terrain;

import top.ceroxe.mcvulkanrt.minecraft.world.McDirtyReason;
import top.ceroxe.mcvulkanrt.minecraft.world.McWorldLedger;

import java.util.Objects;

/** Applies only membership facts; source extraction and renderer publication remain separate. */
public final class McTerrainMembershipReducer {
    private McTerrainMembershipReducer() {
    }

    public static void apply(McTerrainMembershipDelta delta, McWorldLedger ledger) {
        McTerrainMembershipDelta checked = Objects.requireNonNull(delta, "delta");
        McWorldLedger authority = Objects.requireNonNull(ledger, "ledger");
        for (var chunk : checked.retiredChunks()) {
            authority.retireChunk(chunk);
        }
        for (var entry : checked.enteredChunks().entrySet()) {
            authority.enterChunk(entry.getKey(), entry.getValue());
        }
        for (var entry : checked.changedSectionPresence().entrySet()) {
            if (entry.getValue()) {
                authority.enterSection(entry.getKey(), McDirtyReason.VANILLA_RENDER_DIRTY);
            } else {
                authority.retireSection(entry.getKey(), McDirtyReason.SECTION_BECAME_EMPTY);
            }
        }
    }
}

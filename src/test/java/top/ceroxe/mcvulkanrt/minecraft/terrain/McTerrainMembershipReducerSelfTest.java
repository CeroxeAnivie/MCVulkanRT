package top.ceroxe.mcvulkanrt.minecraft.terrain;

import top.ceroxe.mcvulkanrt.minecraft.world.McWorldChangeSet;
import top.ceroxe.mcvulkanrt.minecraft.world.McWorldLedger;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Map;
import java.util.Set;

/** Dependency-free proof that CFR tracking facts converge to one authoritative membership. */
public final class McTerrainMembershipReducerSelfTest {
    private McTerrainMembershipReducerSelfTest() {
    }

    public static void main(String[] args) {
        appliesChunkAndFinalSectionPresenceWithoutIndependentClocks();
        rejectsAmbiguousRedundantFacts();
        System.out.println("McTerrainMembershipReducerSelfTest passed");
    }

    private static void appliesChunkAndFinalSectionPresenceWithoutIndependentClocks() {
        McWorldLedger ledger = new McWorldLedger(Thread.currentThread());
        ledger.attachWorld();
        ChunkKey firstChunk = new ChunkKey(1, 1);
        ChunkKey secondChunk = new ChunkKey(2, 1);
        SectionKey first = new SectionKey(1, 0, 1);
        SectionKey second = new SectionKey(2, 0, 1);
        McTerrainMembershipReducer.apply(
                new McTerrainMembershipDelta(
                        Map.of(firstChunk, Set.of(first), secondChunk, Set.of(second)),
                        Set.of(),
                        Map.of()
                ),
                ledger
        );
        McWorldChangeSet initial = requirePublication(ledger.beginPublication());
        ledger.acknowledge(initial.leaseId());

        SectionKey successor = new SectionKey(2, 1, 1);
        McTerrainMembershipReducer.apply(
                new McTerrainMembershipDelta(
                        Map.of(),
                        Set.of(firstChunk),
                        Map.of(second, false, successor, true)
                ),
                ledger
        );
        McWorldChangeSet moved = requirePublication(ledger.beginPublication());
        require(moved.residentChunks().equals(Set.of(secondChunk)),
                "retirement and section transitions must share one chunk authority");
        require(moved.residentSections().equals(Set.of(successor)),
                "final Vanilla presence, not callback order, must define geometry membership");
    }

    private static void rejectsAmbiguousRedundantFacts() {
        ChunkKey chunk = new ChunkKey(3, 4);
        SectionKey section = new SectionKey(3, 0, 4);
        boolean failed = false;
        try {
            new McTerrainMembershipDelta(
                    Map.of(chunk, Set.of(section)),
                    Set.of(),
                    Map.of(section, true)
            );
        } catch (IllegalArgumentException expected) {
            failed = true;
        }
        require(failed, "chunk entry and per-section presence must not double-author the same fact");
    }

    private static McWorldChangeSet requirePublication(McWorldChangeSet publication) {
        if (publication == null) {
            throw new AssertionError("expected world publication");
        }
        return publication;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}

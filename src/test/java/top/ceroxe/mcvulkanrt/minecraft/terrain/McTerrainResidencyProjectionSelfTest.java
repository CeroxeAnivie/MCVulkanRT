package top.ceroxe.mcvulkanrt.minecraft.terrain;

import top.ceroxe.mcvulkanrt.minecraft.world.McWorldChangeSet;
import top.ceroxe.mcvulkanrt.minecraft.world.McWorldLedger;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.Set;

/** Proves Renderer Core receives complete authority and only net membership deltas. */
public final class McTerrainResidencyProjectionSelfTest {
    private McTerrainResidencyProjectionSelfTest() {
    }

    public static void main(String[] args) {
        projectsCompleteAuthorityAndNetDeltas();
        treatsIncarnationReplacementAsStableCoordinateMembership();
        System.out.println("McTerrainResidencyProjectionSelfTest passed");
    }

    private static void projectsCompleteAuthorityAndNetDeltas() {
        McWorldLedger ledger = new McWorldLedger(Thread.currentThread());
        ledger.attachWorld();
        ChunkKey chunk = new ChunkKey(1, -1);
        SectionKey section = new SectionKey(1, 2, -1);
        ledger.enterChunk(chunk, Set.of(section));
        McWorldChangeSet changes = requirePublication(ledger.beginPublication());
        TerrainResidencySnapshot projected = McTerrainResidencyProjection.project(changes);
        require(projected.residentChunks().equals(Set.of(chunk)),
                "renderer projection must carry complete chunk authority");
        require(projected.geometrySections().equals(Set.of(section)),
                "renderer projection must carry complete section authority");
        require(projected.enteredChunks().equals(Set.of(chunk)),
                "renderer projection must retain net chunk entry");
        require(projected.enteredSections().equals(Set.of(section)),
                "renderer projection must retain net geometry entry");
    }

    private static void treatsIncarnationReplacementAsStableCoordinateMembership() {
        McWorldLedger ledger = new McWorldLedger(Thread.currentThread());
        ledger.attachWorld();
        SectionKey section = new SectionKey(3, 4, 5);
        ledger.enterChunk(section.chunkKey(), Set.of(section));
        McWorldChangeSet initial = requirePublication(ledger.beginPublication());
        ledger.acknowledge(initial.leaseId());
        ledger.retireChunk(section.chunkKey());
        ledger.enterChunk(section.chunkKey(), Set.of(section));
        TerrainResidencySnapshot projected = McTerrainResidencyProjection.project(
                requirePublication(ledger.beginPublication())
        );
        require(projected.enteredChunks().isEmpty() && projected.retiredChunks().isEmpty(),
                "same-coordinate chunk replacement must not fake a membership transition");
        require(projected.enteredSections().isEmpty() && projected.retiredSections().isEmpty(),
                "renderer coordinate membership stays stable across bridge incarnation replacement");
        require(projected.geometrySections().equals(Set.of(section)),
                "replacement must still carry complete geometry authority");
    }

    private static McWorldChangeSet requirePublication(McWorldChangeSet publication) {
        if (publication == null) {
            throw new AssertionError("expected publication");
        }
        return publication;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}

package top.ceroxe.mcvulkanrt.minecraft.terrain;

import top.ceroxe.mcvulkanrt.minecraft.world.McCompileLane;
import top.ceroxe.mcvulkanrt.minecraft.world.McDirtyReason;
import top.ceroxe.mcvulkanrt.minecraft.world.McSectionCompileTicket;
import top.ceroxe.mcvulkanrt.minecraft.world.McWorldLedger;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.List;
import java.util.Set;

/** Verifies CFR dirty-source admission and bounded priority/backpressure behavior. */
public final class McTerrainSourceAdmissionSelfTest {
    private McTerrainSourceAdmissionSelfTest() {
    }

    public static void main(String[] args) {
        admitsOnlyResidentSourcesWithCompleteTickets();
        supersedesBySectionAndPreventsMutualStarvation();
        reportsEveryCapacityLossAsResyncRequired();
        System.out.println("McTerrainSourceAdmissionSelfTest passed");
    }

    private static void admitsOnlyResidentSourcesWithCompleteTickets() {
        McWorldLedger ledger = new McWorldLedger(Thread.currentThread());
        ledger.attachWorld();
        SectionKey live = new SectionKey(1, 2, 3);
        SectionKey empty = new SectionKey(1, 3, 3);
        ledger.enterChunk(live.chunkKey(), Set.of(live));
        McTerrainSourceAdmissionResult<String> result = McTerrainSourceAdmission.admit(
                new McTerrainSourceBatch<>(100L, List.of(
                        new McTerrainSourceFact<>(live, true, "live-region"),
                        new McTerrainSourceFact<>(empty, false, "empty-region")
                )),
                ledger
        );
        require(result.requests().size() == 1, "only live geometry may issue compile work");
        McSectionCompileRequest<String> request = result.requests().getFirst();
        require(request.interactive() && request.source().equals("live-region"),
                "player source and priority must remain paired");
        require(request.ticket().lane() == McCompileLane.FULL_SECTION,
                "CFR dirty region changes every section dependency");
        require(request.ticket().dirtyReasonMask() == McDirtyReason.PLAYER_MUTATION.bit(),
                "ticket must preserve player causality");
        require(result.skippedNonResidentSections().equals(Set.of(empty)),
                "dirty empty RenderSection must be typed as a nonresident skip");
    }

    private static void supersedesBySectionAndPreventsMutualStarvation() {
        McCompileRequestBacklog<String> backlog =
                new McCompileRequestBacklog<>(Thread.currentThread(), 8, 2);
        McSectionCompileRequest<String> old = request(1, false, "old");
        McSectionCompileRequest<String> replacement = request(1, true, "replacement");
        backlog.offer(old);
        McBacklogOfferResult<String> replaced = backlog.offer(replacement);
        require(replaced.outcome() == McBacklogOfferOutcome.REPLACED_SUPERSEDED,
                "same section/lane must coalesce to newest source generation");
        require(replaced.displacedRequest() == old, "caller must regain superseded source ownership");

        backlog.offer(request(2, false, "background"));
        backlog.offer(request(3, true, "interactive-1"));
        backlog.offer(request(4, true, "interactive-2"));
        require(backlog.poll().source().equals("replacement"), "promoted replacement stays interactive");
        require(backlog.poll().source().equals("interactive-1"), "interactive burst may continue to limit");
        require(backlog.poll().source().equals("background"),
                "background work must run after the bounded interactive burst");
    }

    private static void reportsEveryCapacityLossAsResyncRequired() {
        McCompileRequestBacklog<String> backlog =
                new McCompileRequestBacklog<>(Thread.currentThread(), 2, 1);
        backlog.offer(request(10, false, "background-1"));
        backlog.offer(request(11, false, "background-2"));
        McBacklogOfferResult<String> promoted = backlog.offer(request(12, true, "interactive"));
        require(promoted.outcome() == McBacklogOfferOutcome.EVICTED_BACKGROUND_RESYNC_REQUIRED,
                "interactive work may displace backlog but never hide the loss");
        require(promoted.outcome().resyncRequired(), "eviction must request authoritative recovery");
        McBacklogOfferResult<String> rejected = backlog.offer(request(13, false, "rejected"));
        require(rejected.outcome() == McBacklogOfferOutcome.REJECTED_RESYNC_REQUIRED,
                "full background backlog must reject rather than allocate without bound");
        require(rejected.displacedRequest().source().equals("rejected"),
                "caller must retain ownership of a rejected source");
    }

    private static McSectionCompileRequest<String> request(int coordinate, boolean interactive, String source) {
        SectionKey key = new SectionKey(coordinate, 0, 0);
        McSectionCompileTicket ticket = new McSectionCompileTicket(
                coordinate,
                new top.ceroxe.mcvulkanrt.minecraft.world.McWorldVersion(1L, 1L),
                new top.ceroxe.mcvulkanrt.minecraft.world.McSectionRevision(
                        1L, key, coordinate, 1L, 1L, 1L
                ),
                McCompileLane.FULL_SECTION,
                interactive ? McDirtyReason.PLAYER_MUTATION.bit() : McDirtyReason.VANILLA_RENDER_DIRTY.bit(),
                coordinate
        );
        return new McSectionCompileRequest<>(ticket, source, interactive);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}

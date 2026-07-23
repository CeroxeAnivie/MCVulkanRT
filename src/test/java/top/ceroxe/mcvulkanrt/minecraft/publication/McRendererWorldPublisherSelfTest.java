package top.ceroxe.mcvulkanrt.minecraft.publication;

import top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot.McSectionSnapshotCompilation;
import top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot.McSectionSnapshotDiagnostics;
import top.ceroxe.mcvulkanrt.minecraft.world.McCompileCompletion;
import top.ceroxe.mcvulkanrt.minecraft.world.McCompileCompletionCoordinator;
import top.ceroxe.mcvulkanrt.minecraft.world.McCompileCompletionMailbox;
import top.ceroxe.mcvulkanrt.minecraft.world.McCompileLane;
import top.ceroxe.mcvulkanrt.minecraft.world.McDirtyReason;
import top.ceroxe.mcvulkanrt.minecraft.world.McSectionCompileTicket;
import top.ceroxe.mcvulkanrt.minecraft.world.McWorldLedger;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldInvalidation;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldPublication;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Atomic lease retry and exact renderer-lane projection checks. */
public final class McRendererWorldPublisherSelfTest {
    private McRendererWorldPublisherSelfTest() {
    }

    public static void main(String[] args) {
        retriesExactLeaseAndAcknowledgesOnlyAfterRendererReturn();
        publishesDirtyWithoutPayloadAsInvalidationOnly();
        System.out.println("McRendererWorldPublisherSelfTest passed");
    }

    private static void retriesExactLeaseAndAcknowledgesOnlyAfterRendererReturn() {
        Thread owner = Thread.currentThread();
        McWorldLedger ledger = new McWorldLedger(owner);
        ledger.attachWorld();
        SectionKey backgroundKey = new SectionKey(3, 2, 5);
        SectionKey interactiveKey = new SectionKey(3, 3, 5);
        ledger.enterChunk(backgroundKey.chunkKey(), Set.of(backgroundKey, interactiveKey));
        McSectionCompileTicket background = ledger.issueCompileTicket(
                backgroundKey,
                McCompileLane.FULL_SECTION,
                McDirtyReason.VANILLA_RENDER_DIRTY.bit(),
                10L
        );
        McSectionCompileTicket interactive = ledger.issueCompileTicket(
                interactiveKey,
                McCompileLane.FULL_SECTION,
                McDirtyReason.PLAYER_MUTATION.bit(),
                11L
        );
        McCompileCompletionCoordinator<McSectionSnapshotCompilation> completions =
                coordinator(ledger, owner, 4);
        completions.offer(completion(background, 20L));
        completions.offer(completion(interactive, 21L));
        require(completions.drain(4, 22L).acceptedCompletions() == 2,
                "both current worker payloads must admit before publication");

        List<RendererWorldPublication> accepted = new ArrayList<>();
        int[] attempts = {0};
        McRendererWorldPublisher publisher = new McRendererWorldPublisher(completions, publication -> {
            if (attempts[0]++ == 0) {
                throw new IllegalStateException("intentional renderer rejection");
            }
            accepted.add(publication);
        });
        try {
            publisher.publishPending();
            throw new AssertionError("renderer failure unexpectedly acknowledged the lease");
        } catch (IllegalStateException expected) {
            require(expected.getMessage().contains("intentional"),
                    "test must observe the renderer failure, not an assembler defect");
        }
        require(completions.admittedCompletionCount() == 2,
                "failed publication must retain both exact payloads");

        RendererWorldPublication publication = publisher.publishPending();
        require(publication == accepted.getFirst(), "successful retry must publish one exact DTO");
        require(publication.foregroundChunkSnapshots().size() == 1
                        && publication.foregroundChunkSnapshots().getFirst().sections().getFirst()
                        .key().equals(backgroundKey),
                "background CFR source must use the foreground partial-replacement lane");
        require(publication.blockMutationSnapshots().size() == 1
                        && publication.blockMutationSnapshots().getFirst().key().equals(interactiveKey),
                "player source must retain the interactive block-mutation lane");
        require(publication.invalidations().size() == 1
                        && publication.invalidations().getFirst().kind()
                        == RendererWorldInvalidation.Kind.SECTION_RANGE_DIRTY,
                "background replacement must carry exact render-dirty causality");
        require(completions.admittedCompletionCount() == 0,
                "renderer return must acknowledge and release the exact lease payloads");
        require(publisher.publishPending() == null, "acknowledged facts must not republish");
    }

    private static void publishesDirtyWithoutPayloadAsInvalidationOnly() {
        Thread owner = Thread.currentThread();
        McWorldLedger ledger = new McWorldLedger(owner);
        ledger.attachWorld();
        SectionKey key = new SectionKey(8, 1, 13);
        ledger.enterChunk(key.chunkKey(), Set.of(key));
        McCompileCompletionCoordinator<McSectionSnapshotCompilation> completions =
                coordinator(ledger, owner, 2);
        List<RendererWorldPublication> accepted = new ArrayList<>();
        McRendererWorldPublisher publisher = new McRendererWorldPublisher(completions, accepted::add);
        publisher.publishPending();
        ledger.invalidateSection(key, top.ceroxe.mcvulkanrt.minecraft.world.McSectionDependency.ALL,
                McDirtyReason.RESOURCE_RELOAD);

        RendererWorldPublication publication = publisher.publishPending();
        require(publication != null && publication.foregroundChunkSnapshots().isEmpty()
                        && publication.blockMutationSnapshots().isEmpty(),
                "dirty authority without a completion must not invent source payload");
        require(publication.invalidations().size() == 1,
                "existing renderer source must still receive the exact dirty section invalidation");
    }

    private static McCompileCompletionCoordinator<McSectionSnapshotCompilation> coordinator(
            McWorldLedger ledger,
            Thread owner,
            int capacity
    ) {
        return new McCompileCompletionCoordinator<>(
                ledger,
                new McCompileCompletionMailbox<>(owner, capacity),
                capacity
        );
    }

    private static McCompileCompletion<McSectionSnapshotCompilation> completion(
            McSectionCompileTicket ticket,
            long completedNanos
    ) {
        SectionKey key = ticket.sectionRevision().sectionKey();
        return new McCompileCompletion<>(ticket, new McSectionSnapshotCompilation(
                new SectionVoxelSnapshot(
                        key,
                        new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                        new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                        true,
                        false
                ),
                new McSectionSnapshotDiagnostics(0, 0, 0, 0, 0)
        ), completedNanos);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}

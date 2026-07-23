package top.ceroxe.mcvulkanrt.minecraft.publication;

import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainResidencyProjection;
import top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot.McSectionSnapshotCompilation;
import top.ceroxe.mcvulkanrt.minecraft.world.McCompileCompletion;
import top.ceroxe.mcvulkanrt.minecraft.world.McDirtyReason;
import top.ceroxe.mcvulkanrt.minecraft.world.McWorldChangeSet;
import top.ceroxe.mcvulkanrt.minecraft.world.McWorldPublicationLease;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldInvalidation;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldPublication;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Pure adapter from one payload-bearing MC authority lease to the renderer's public world DTO. */
public final class McRendererWorldPublicationAssembler {
    private static final int INTERACTIVE_MASK = McDirtyReason.PLAYER_MUTATION.bit()
            | McDirtyReason.BLOCK_MUTATION.bit();
    private static final Comparator<SectionVoxelSnapshot> SECTION_ORDER = Comparator
            .comparingInt((SectionVoxelSnapshot snapshot) -> snapshot.key().y())
            .thenComparingInt(snapshot -> snapshot.key().x())
            .thenComparingInt(snapshot -> snapshot.key().z());

    private McRendererWorldPublicationAssembler() {
    }

    public static RendererWorldPublication assemble(
            McWorldPublicationLease<McSectionSnapshotCompilation> lease
    ) {
        McWorldPublicationLease<McSectionSnapshotCompilation> checked =
                Objects.requireNonNull(lease, "lease");
        McWorldChangeSet changes = checked.changes();
        Map<ChunkKey, List<SectionVoxelSnapshot>> backgroundByChunk = new LinkedHashMap<>();
        List<SectionVoxelSnapshot> interactive = new ArrayList<>();
        List<RendererWorldInvalidation> invalidations = new ArrayList<>();

        for (McWorldChangeSet.SectionDelta delta : changes.sectionDeltas()) {
            boolean acceptedPayload = false;
            for (long request : delta.acceptedCompileRequests().values()) {
                McCompileCompletion<McSectionSnapshotCompilation> completion =
                        requireCompletion(checked, request, delta.sectionKey());
                SectionVoxelSnapshot snapshot = completion.payload().snapshot();
                int causes = completion.ticket().dirtyReasonMask();
                if ((causes & INTERACTIVE_MASK) != 0) {
                    interactive.add(snapshot);
                } else {
                    backgroundByChunk.computeIfAbsent(
                            snapshot.key().chunkKey(), ignored -> new ArrayList<>()
                    ).add(snapshot);
                    invalidations.add(sectionInvalidation(snapshot.key()));
                }
                acceptedPayload = true;
            }
            if (!acceptedPayload && requiresLiveInvalidation(delta)) {
                invalidations.add(sectionInvalidation(delta.sectionKey()));
            }
        }

        List<ChunkSnapshot> background = new ArrayList<>(backgroundByChunk.size());
        for (Map.Entry<ChunkKey, List<SectionVoxelSnapshot>> entry : backgroundByChunk.entrySet()) {
            List<SectionVoxelSnapshot> sections = entry.getValue();
            sections.sort(SECTION_ORDER);
            background.add(new ChunkSnapshot(entry.getKey(), sections.getFirst().key().y(), sections));
        }
        interactive.sort(SECTION_ORDER);
        return new RendererWorldPublication(
                changes.worldVersion().worldEpoch(),
                changes.lastEventSequence(),
                McTerrainResidencyProjection.project(changes),
                background,
                interactive,
                invalidations
        );
    }

    private static McCompileCompletion<McSectionSnapshotCompilation> requireCompletion(
            McWorldPublicationLease<McSectionSnapshotCompilation> lease,
            long request,
            SectionKey expectedSection
    ) {
        McCompileCompletion<McSectionSnapshotCompilation> completion =
                lease.acceptedCompletions().get(request);
        if (completion == null) {
            throw new IllegalStateException("accepted request has no publication payload: " + request);
        }
        SectionKey actual = completion.payload().snapshot().key();
        if (!actual.equals(expectedSection)) {
            throw new IllegalStateException(
                    "compiled snapshot belongs to another section: expected="
                            + expectedSection + ", actual=" + actual
            );
        }
        return completion;
    }

    private static boolean requiresLiveInvalidation(McWorldChangeSet.SectionDelta delta) {
        return delta.after() != null && !delta.entered();
    }

    private static RendererWorldInvalidation sectionInvalidation(SectionKey key) {
        return RendererWorldInvalidation.sectionRangeDirty(
                key.x(), key.y(), key.z(), key.x(), key.y(), key.z()
        );
    }
}

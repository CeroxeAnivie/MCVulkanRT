package top.ceroxe.mcvulkanrt.integration.authority;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;

import java.util.function.LongConsumer;

/** Owns G4 revision assignment and one bounded maintain call's fanout transaction. */
final class RtDependencyFanout {
    private static final int INITIAL_SOURCE_CAPACITY = 1 << 10;
    private static final int INITIAL_TARGET_CAPACITY = 1 << 11;

    private final RtChunkMembershipIndex chunks;
    private final RtAuthorityRegistryHealth health;
    private final RtReadySectionQueue readySections;
    private final RtAuthorityRevisionClock revisions = new RtAuthorityRevisionClock();
    private final LongOpenHashSet sourceScratch = new LongOpenHashSet(INITIAL_SOURCE_CAPACITY);
    private final LongOpenHashSet geometryTargets = new LongOpenHashSet(INITIAL_TARGET_CAPACITY);
    private final LongOpenHashSet shadingTargets = new LongOpenHashSet(INITIAL_TARGET_CAPACITY);
    private final LongOpenHashSet dependencyClosureShadingTargets =
            new LongOpenHashSet(INITIAL_TARGET_CAPACITY);
    private final LongOpenHashSet lightTargets = new LongOpenHashSet(INITIAL_TARGET_CAPACITY);
    private final LongOpenHashSet biomeTargets = new LongOpenHashSet(INITIAL_TARGET_CAPACITY);
    private final LongConsumer lightSourceCollector = this::addLightNeighborhoodForBatch;
    private final LongConsumer geometryApplier = this::applyGeometryTarget;
    private final LongConsumer biomeApplier = this::applyBiomeTarget;
    private final LongConsumer lightApplier = this::applyLightTarget;
    private final LongConsumer shadingApplier = this::applyShadingTarget;
    private boolean batchActive;
    private long batchLevelEpoch;
    private long geometryFanoutSections;
    private long shadingFanoutSections;
    private long lightFanoutSections;
    private long maximumFanoutSections;
    private long readyAdmissions;
    private long notReadyAdmissionsFiltered;
    private long neverNonEmptyAdmissionsFiltered;

    RtDependencyFanout(
            RtChunkMembershipIndex chunks,
            RtAuthorityRegistryHealth health,
            RtReadySectionQueue readySections
    ) {
        this.chunks = chunks;
        this.health = health;
        this.readySections = readySections;
    }

    void beginBatch() {
        if (batchActive) throw new IllegalStateException("G4 fanout batch is already active");
        clearBatch();
        batchActive = true;
    }

    /**
     * Publishes each domain at most once per Section for one single-writer maintain call.
     *
     * <p>All source events have already passed their generation/ticket checks. No legal reader can
     * observe their intermediate state before this method returns, so repeated per-event revision
     * bumps would add ready-queue pressure without preserving any Minecraft-visible fact.</p>
     */
    void commitBatch(long levelEpoch) {
        requireBatch();
        batchLevelEpoch = levelEpoch;
        try {
            geometryTargets.forEach(geometryApplier);
            biomeTargets.forEach(biomeApplier);
            lightTargets.forEach(lightApplier);
            shadingTargets.forEach(shadingApplier);
            recordFanout(Math.max(
                    Math.max(geometryTargets.size(), biomeTargets.size()),
                    Math.max(lightTargets.size(), shadingTargets.size())
            ));
        } finally {
            batchLevelEpoch = 0L;
            clearBatch();
            batchActive = false;
        }
    }

    /** Discards only unpublished fanout scratch; ticket and owner failure remains fail-closed. */
    void discardBatch() {
        clearBatch();
        batchActive = false;
    }

    void reset() {
        discardBatch();
    }

    void initializeFullChunk(RtChunkRecord chunk, long levelEpoch) {
        requireBatch();
        int chunkX = ChunkPos.getX(chunk.chunkKey);
        int chunkZ = ChunkPos.getZ(chunk.chunkKey);
        for (int index = 0; index < chunk.sectionCount; index++) {
            addGeometryAndShadingNeighborhood(
                    SectionPos.asLong(chunkX, chunk.minimumSectionY + index, chunkZ),
                    levelEpoch
            );
        }
        addBiomeColumns(chunk.chunkKey, levelEpoch);
    }

    boolean blockChanged(long blockPos, long capturedGeneration, long levelEpoch) {
        requireBatch();
        int sourceX = SectionPos.blockToSectionCoord(BlockPos.getX(blockPos));
        int sourceY = SectionPos.blockToSectionCoord(BlockPos.getY(blockPos));
        int sourceZ = SectionPos.blockToSectionCoord(BlockPos.getZ(blockPos));
        RtSectionRecord source = chunks.activeSection(
                SectionPos.asLong(sourceX, sourceY, sourceZ), levelEpoch
        );
        if (!matches(source, capturedGeneration)) return false;
        int minimumX = SectionPos.blockToSectionCoord(BlockPos.getX(blockPos) - 1);
        int maximumX = SectionPos.blockToSectionCoord(BlockPos.getX(blockPos) + 1);
        int minimumY = SectionPos.blockToSectionCoord(BlockPos.getY(blockPos) - 1);
        int maximumY = SectionPos.blockToSectionCoord(BlockPos.getY(blockPos) + 1);
        int minimumZ = SectionPos.blockToSectionCoord(BlockPos.getZ(blockPos) - 1);
        int maximumZ = SectionPos.blockToSectionCoord(BlockPos.getZ(blockPos) + 1);
        for (int z = minimumZ; z <= maximumZ; z++) {
            for (int y = minimumY; y <= maximumY; y++) {
                for (int x = minimumX; x <= maximumX; x++) {
                    addGeometryAndShadingTarget(SectionPos.asLong(x, y, z), levelEpoch);
                }
            }
        }
        return true;
    }

    boolean blockEntityChanged(long blockPos, long capturedGeneration, long levelEpoch) {
        requireBatch();
        long sectionKey = SectionPos.asLong(
                SectionPos.blockToSectionCoord(BlockPos.getX(blockPos)),
                SectionPos.blockToSectionCoord(BlockPos.getY(blockPos)),
                SectionPos.blockToSectionCoord(BlockPos.getZ(blockPos))
        );
        RtSectionRecord section = chunks.activeSection(sectionKey, levelEpoch);
        if (!matches(section, capturedGeneration)) return false;
        geometryTargets.add(sectionKey);
        shadingTargets.add(sectionKey);
        return true;
    }

    boolean biomeChanged(long chunkKey, long capturedGeneration, long levelEpoch) {
        requireBatch();
        RtChunkRecord chunk = chunks.activeChunk(chunkKey, levelEpoch);
        if (chunk == null || capturedGeneration < 0L
                || capturedGeneration > 0L && chunk.generation != capturedGeneration) return false;
        addBiomeColumns(chunkKey, levelEpoch);
        return true;
    }

    LongOpenHashSet beginLightSources() {
        requireBatch();
        sourceScratch.clear();
        return sourceScratch;
    }

    void addChunkLightSources(RtChunkRecord chunk, LongOpenHashSet target) {
        addChunkSections(chunk, target);
    }

    void addMaskedLightSources(RtLightTicketLedger.Entry entry, LongOpenHashSet target) {
        int chunkX = ChunkPos.getX(entry.chunkKey);
        int chunkZ = ChunkPos.getZ(entry.chunkKey);
        long mask = entry.sectionMask;
        while (mask != 0L) {
            int bit = Long.numberOfTrailingZeros(mask);
            target.add(SectionPos.asLong(chunkX, entry.minimumLightSection + bit, chunkZ));
            mask &= mask - 1L;
        }
    }

    void commitLightSources(LongOpenHashSet sources, long levelEpoch) {
        requireBatch();
        batchLevelEpoch = levelEpoch;
        sources.forEach(lightSourceCollector);
    }

    long lastRevision() {
        return revisions.last();
    }

    long geometryFanoutSections() {
        return geometryFanoutSections;
    }

    long shadingFanoutSections() {
        return shadingFanoutSections;
    }

    long lightFanoutSections() {
        return lightFanoutSections;
    }

    long maximumFanoutSections() {
        return maximumFanoutSections;
    }

    long readyAdmissions() {
        return readyAdmissions;
    }

    long notReadyAdmissionsFiltered() {
        return notReadyAdmissionsFiltered;
    }

    long neverNonEmptyAdmissionsFiltered() {
        return neverNonEmptyAdmissionsFiltered;
    }

    void resourceChanged(RtSectionRecord section) {
        requireBatch();
        if (!requiresAssetIdentity(section)) return;
        geometryTargets.add(section.sectionKey);
        shadingTargets.add(section.sectionKey);
        dependencyClosureShadingTargets.add(section.sectionKey);
    }

    private void addGeometryAndShadingNeighborhood(long source, long levelEpoch) {
        int sourceX = SectionPos.x(source);
        int sourceY = SectionPos.y(source);
        int sourceZ = SectionPos.z(source);
        for (int dz = -1; dz <= 1; dz++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    addGeometryAndShadingTarget(
                            SectionPos.asLong(sourceX + dx, sourceY + dy, sourceZ + dz),
                            levelEpoch
                    );
                }
            }
        }
    }

    private void addGeometryAndShadingTarget(long sectionKey, long levelEpoch) {
        RtSectionRecord section = chunks.activeSection(sectionKey, levelEpoch);
        if (section == null) return;
        geometryTargets.add(sectionKey);
        shadingTargets.add(sectionKey);
    }

    private void addLightNeighborhoodForBatch(long source) {
        int sourceX = SectionPos.x(source);
        int sourceY = SectionPos.y(source);
        int sourceZ = SectionPos.z(source);
        for (int dz = -1; dz <= 1; dz++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    long sectionKey = SectionPos.asLong(
                            sourceX + dx, sourceY + dy, sourceZ + dz
                    );
                    RtSectionRecord section = chunks.activeSection(sectionKey, batchLevelEpoch);
                    if (section == null) continue;
                    lightTargets.add(sectionKey);
                    shadingTargets.add(sectionKey);
                    dependencyClosureShadingTargets.add(sectionKey);
                }
            }
        }
    }

    private void addBiomeColumns(long chunkKey, long levelEpoch) {
        int centerX = ChunkPos.getX(chunkKey);
        int centerZ = ChunkPos.getZ(chunkKey);
        for (int z = centerZ - 1; z <= centerZ + 1; z++) {
            for (int x = centerX - 1; x <= centerX + 1; x++) {
                RtChunkRecord targetChunk = chunks.activeChunk(ChunkPos.pack(x, z), levelEpoch);
                if (targetChunk == null) continue;
                for (int index = 0; index < targetChunk.sectionCount; index++) {
                    long sectionKey = SectionPos.asLong(
                            x, targetChunk.minimumSectionY + index, z
                    );
                    RtSectionRecord section = chunks.activeSection(sectionKey, levelEpoch);
                    if (section == null) continue;
                    biomeTargets.add(sectionKey);
                    shadingTargets.add(sectionKey);
                }
            }
        }
    }

    private void applyGeometryTarget(long sectionKey) {
        RtSectionRecord section = chunks.activeSection(sectionKey, batchLevelEpoch);
        if (section == null) return;
        section.geometryInputRevision = revisions.next(health);
        geometryFanoutSections++;
    }

    private void applyBiomeTarget(long sectionKey) {
        RtSectionRecord section = chunks.activeSection(sectionKey, batchLevelEpoch);
        if (section != null) section.biomeTintRevision = revisions.next(health);
    }

    private void applyLightTarget(long sectionKey) {
        RtSectionRecord section = chunks.activeSection(sectionKey, batchLevelEpoch);
        if (section == null) return;
        section.lightRevision = revisions.next(health);
        lightFanoutSections++;
    }

    private void applyShadingTarget(long sectionKey) {
        RtSectionRecord section = chunks.activeSection(sectionKey, batchLevelEpoch);
        if (section == null) return;
        section.shadingInputRevision = revisions.next(health);
        shadingFanoutSections++;
        admitReady(section, dependencyClosureShadingTargets.contains(sectionKey));
    }

    private void admitReady(RtSectionRecord section, boolean requireDependencyClosure) {
        if (!RtContentReadiness.ready(section, chunks, section.levelEpoch)
                || requireDependencyClosure
                && !RtContentReadiness.dependenciesReady(section, chunks, section.levelEpoch)) {
            notReadyAdmissionsFiltered++;
            return;
        }
        if (section.empty && !section.everNonEmpty) {
            // This membership generation cannot own a G7 identity until MC observes geometry.
            neverNonEmptyAdmissionsFiltered++;
            return;
        }
        readyAdmissions++;
        if (!readySections.offer(section.sectionKey)) {
            health.failCapacity(readySections.capacity(), readySections.size() + 1L);
        }
    }

    /**
     * A never-non-empty membership generation cannot own a mesh/instance identity. Keeping it out
     * of G4 fanout is the exact lazy-EMPTY rule: an observed non-empty generation, including a
     * later non-empty-to-empty transition, remains on the full revision/removal path.
     */
    private static boolean requiresAssetIdentity(RtSectionRecord section) {
        return section != null && (!section.empty || section.everNonEmpty);
    }

    private static void addChunkSections(RtChunkRecord chunk, LongOpenHashSet target) {
        int chunkX = ChunkPos.getX(chunk.chunkKey);
        int chunkZ = ChunkPos.getZ(chunk.chunkKey);
        for (int index = 0; index < chunk.sectionCount; index++) {
            target.add(SectionPos.asLong(chunkX, chunk.minimumSectionY + index, chunkZ));
        }
    }

    private static boolean matches(RtSectionRecord section, long capturedGeneration) {
        return section != null && capturedGeneration >= 0L
                && (capturedGeneration == 0L || section.generation == capturedGeneration);
    }

    private void requireBatch() {
        if (!batchActive) throw new IllegalStateException("G4 fanout mutation requires a batch");
    }

    private void clearBatch() {
        sourceScratch.clear();
        geometryTargets.clear();
        shadingTargets.clear();
        dependencyClosureShadingTargets.clear();
        lightTargets.clear();
        biomeTargets.clear();
    }

    private void recordFanout(long affected) {
        if (affected > maximumFanoutSections) maximumFanoutSections = affected;
    }
}

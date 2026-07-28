package top.ceroxe.mcvulkanrt.integration.authority;

import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;

/** Owns G4 revision assignment and bounded Section fanout scratch storage. */
final class RtDependencyFanout {
    private final RtChunkMembershipIndex chunks;
    private final RtAuthorityRegistryHealth health;
    private final RtReadySectionQueue readySections;
    private final RtAuthorityRevisionClock revisions = new RtAuthorityRevisionClock();
    private final LongOpenHashSet sourceScratch = new LongOpenHashSet(1 << 10);
    private final LongOpenHashSet targetScratch = new LongOpenHashSet(1 << 11);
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

    void reset() {
        sourceScratch.clear();
        targetScratch.clear();
    }

    void initializeFullChunk(RtChunkRecord chunk, long levelEpoch) {
        sourceScratch.clear();
        addChunkSections(chunk, sourceScratch);
        bumpGeometryAndShadingNeighborhood(sourceScratch, levelEpoch);
        bumpBiomeColumns(chunk.chunkKey, levelEpoch);
    }

    boolean blockChanged(long blockPos, long capturedGeneration, long levelEpoch) {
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
        long affected = 0L;
        for (int z = minimumZ; z <= maximumZ; z++) {
            for (int y = minimumY; y <= maximumY; y++) {
                for (int x = minimumX; x <= maximumX; x++) {
                    RtSectionRecord target = chunks.activeSection(SectionPos.asLong(x, y, z), levelEpoch);
                    if (target == null) continue;
                    bumpGeometry(target);
                    bumpShading(target);
                    affected++;
                }
            }
        }
        recordFanout(affected);
        return true;
    }

    boolean blockEntityChanged(long blockPos, long capturedGeneration, long levelEpoch) {
        long sectionKey = SectionPos.asLong(
                SectionPos.blockToSectionCoord(BlockPos.getX(blockPos)),
                SectionPos.blockToSectionCoord(BlockPos.getY(blockPos)),
                SectionPos.blockToSectionCoord(BlockPos.getZ(blockPos))
        );
        RtSectionRecord section = chunks.activeSection(sectionKey, levelEpoch);
        if (!matches(section, capturedGeneration)) return false;
        bumpGeometry(section);
        bumpShading(section);
        recordFanout(1L);
        return true;
    }

    boolean biomeChanged(long chunkKey, long capturedGeneration, long levelEpoch) {
        RtChunkRecord chunk = chunks.activeChunk(chunkKey, levelEpoch);
        if (chunk == null || capturedGeneration < 0L
                || capturedGeneration > 0L && chunk.generation != capturedGeneration) return false;
        bumpBiomeColumns(chunkKey, levelEpoch);
        return true;
    }

    LongOpenHashSet beginLightSources() {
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
        if (sources.isEmpty()) return;
        collectNeighborhood(sources, targetScratch);
        LongIterator iterator = targetScratch.iterator();
        long affected = 0L;
        while (iterator.hasNext()) {
            RtSectionRecord target = chunks.activeSection(iterator.nextLong(), levelEpoch);
            if (target == null) continue;
            target.lightRevision = revisions.next(health);
            bumpShading(target, true);
            affected++;
        }
        lightFanoutSections += affected;
        recordFanout(affected);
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
        bumpGeometry(section);
        bumpShading(section, true);
    }

    private void bumpGeometryAndShadingNeighborhood(LongOpenHashSet sources, long levelEpoch) {
        collectNeighborhood(sources, targetScratch);
        LongIterator iterator = targetScratch.iterator();
        long affected = 0L;
        while (iterator.hasNext()) {
            RtSectionRecord target = chunks.activeSection(iterator.nextLong(), levelEpoch);
            if (target == null) continue;
            bumpGeometry(target);
            bumpShading(target);
            affected++;
        }
        recordFanout(affected);
    }

    private void bumpBiomeColumns(long chunkKey, long levelEpoch) {
        int centerX = ChunkPos.getX(chunkKey);
        int centerZ = ChunkPos.getZ(chunkKey);
        long affected = 0L;
        for (int z = centerZ - 1; z <= centerZ + 1; z++) {
            for (int x = centerX - 1; x <= centerX + 1; x++) {
                RtChunkRecord targetChunk = chunks.activeChunk(ChunkPos.pack(x, z), levelEpoch);
                if (targetChunk == null) continue;
                for (int index = 0; index < targetChunk.sectionCount; index++) {
                    RtSectionRecord section = chunks.activeSection(
                            SectionPos.asLong(x, targetChunk.minimumSectionY + index, z), levelEpoch
                    );
                    if (section == null) continue;
                    section.biomeTintRevision = revisions.next(health);
                    bumpShading(section);
                    affected++;
                }
            }
        }
        recordFanout(affected);
    }

    private static void collectNeighborhood(LongOpenHashSet sources, LongOpenHashSet targets) {
        targets.clear();
        LongIterator iterator = sources.iterator();
        while (iterator.hasNext()) {
            long source = iterator.nextLong();
            int sourceX = SectionPos.x(source);
            int sourceY = SectionPos.y(source);
            int sourceZ = SectionPos.z(source);
            for (int dz = -1; dz <= 1; dz++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        targets.add(SectionPos.asLong(sourceX + dx, sourceY + dy, sourceZ + dz));
                    }
                }
            }
        }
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

    private void bumpGeometry(RtSectionRecord section) {
        section.geometryInputRevision = revisions.next(health);
        geometryFanoutSections++;
    }

    private void bumpShading(RtSectionRecord section) {
        bumpShading(section, false);
    }

    private void bumpShading(RtSectionRecord section, boolean requireDependencyClosure) {
        section.shadingInputRevision = revisions.next(health);
        shadingFanoutSections++;
        if (!RtContentReadiness.ready(section, chunks, section.levelEpoch)
                || requireDependencyClosure
                && !RtContentReadiness.dependenciesReady(section, chunks, section.levelEpoch)) {
            notReadyAdmissionsFiltered++;
            return;
        }
        if (section.empty && !section.everNonEmpty) {
            // This exact membership generation has never contained geometry, so it cannot own a
            // G7 stable identity. Filtering here avoids moving known no-op air through G7's
            // time-bounded queue; a later non-empty observation makes the sticky bit true.
            neverNonEmptyAdmissionsFiltered++;
            return;
        }
        readyAdmissions++;
        if (!readySections.offer(section.sectionKey)) {
            health.failCapacity(readySections.capacity(), readySections.size() + 1L);
        }
    }

    private void recordFanout(long affected) {
        if (affected > maximumFanoutSections) maximumFanoutSections = affected;
    }
}

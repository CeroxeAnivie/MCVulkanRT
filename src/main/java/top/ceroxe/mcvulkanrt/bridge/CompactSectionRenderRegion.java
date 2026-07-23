package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import org.jspecify.annotations.Nullable;
import top.ceroxe.mcvulkanrt.renderer.scene.CapturedSectionVoxelTypes;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionBoundarySnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.Objects;

/**
 * Renderer-owned immutable source for RT-only section coverage.
 *
 * <p>Block states are frozen on Minecraft's render thread. Lighting and tint
 * deliberately retain vanilla's existing live-level semantics, matching
 * {@code RenderSectionRegion}; neither value is copied by {@code SectionCopy}.
 * The worker can therefore perform the expensive material translation without
 * observing later block mutations or retaining complete neighboring palettes.</p>
 */
public final class CompactSectionRenderRegion implements BlockAndTintGetter {
    private static final int BOUNDARY_MIN = -2;
    private static final int BOUNDARY_MAX = SectionVoxelSnapshot.SECTION_SIZE + 1;
    private static final ThreadLocal<CaptureScratchPool> CAPTURE_SCRATCH =
            ThreadLocal.withInitial(CaptureScratchPool::new);
    private static final ThreadLocal<SourceCaptureScratchPool> SOURCE_CAPTURE_SCRATCH =
            ThreadLocal.withInitial(SourceCaptureScratchPool::new);
    private static final SectionSourcePageCache SOURCE_PAGES = new SectionSourcePageCache();

    private final ClientLevel level;
    private final SectionKey key;
    private final CapturedSectionVoxelTypes blockStates;
    private final CardinalLighting cardinalLighting;
    private final LevelLightEngine lightEngine;
    private final int minY;
    private final int height;

    private CompactSectionRenderRegion(
            ClientLevel level,
            SectionKey key,
            CapturedSectionVoxelTypes blockStates
    ) {
        this.level = level;
        this.key = key;
        this.blockStates = blockStates;
        cardinalLighting = level.cardinalLighting();
        lightEngine = level.getLightEngine();
        minY = level.getMinY();
        height = level.getHeight();
    }

    public static CompactSectionRenderRegion capture(ClientLevel level, SectionKey key) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(key, "key");
        if (level.isDebug()) {
            CaptureScratchPool scratchPool = CAPTURE_SCRATCH.get();
            CapturedSectionVoxelTypes.Builder captured = scratchPool.acquire();
            try {
                captureDebugWorld(level, key, captured);
                return new CompactSectionRenderRegion(level, key, captured.build());
            } finally {
                scratchPool.release(captured);
            }
        }
        CapturedSectionVoxelTypes.SourcePage[] sourcePages =
                new CapturedSectionVoxelTypes.SourcePage[27];
        for (int sectionDeltaZ = -1; sectionDeltaZ <= 1; sectionDeltaZ++) {
            for (int sectionDeltaX = -1; sectionDeltaX <= 1; sectionDeltaX++) {
                LevelChunk chunk = level.getChunkSource().getChunk(
                        key.x() + sectionDeltaX,
                        key.z() + sectionDeltaZ,
                        ChunkStatus.FULL,
                        false
                );
                for (int sectionDeltaY = -1; sectionDeltaY <= 1; sectionDeltaY++) {
                    int sourceX = key.x() + sectionDeltaX;
                    int sourceY = key.y() + sectionDeltaY;
                    int sourceZ = key.z() + sectionDeltaZ;
                    LevelChunkSection section = sectionAt(chunk, sourceY);
                    sourcePages[sourcePageIndex(sectionDeltaX, sectionDeltaY, sectionDeltaZ)] =
                            resolveSourcePage(level, sourceX, sourceY, sourceZ, section);
                }
            }
        }
        return new CompactSectionRenderRegion(
                level,
                key,
                CapturedSectionVoxelTypes.fromSourcePages(sourcePages)
        );
    }

    /** Releases persistent source slots when Minecraft retires their owning chunk. */
    public static void forgetChunk(ChunkPos pos) {
        if (pos != null) {
            SOURCE_PAGES.forgetChunk(pos.x(), pos.z());
        }
    }

    /** Binds persistent source slots to the newly installed Minecraft world. */
    public static void worldChanged(ClientLevel level) {
        SOURCE_PAGES.selectWorld(Objects.requireNonNull(level, "level"));
    }

    /** Drops every source generation when Minecraft tears down its client level. */
    public static void clientLevelCleared() {
        SOURCE_PAGES.clear();
    }

    /** Snapshot used by the bridge ownership log to expose cache pressure. */
    static SectionSourcePageCache.Stats sourcePageCacheStats() {
        return SOURCE_PAGES.stats();
    }

    private static CapturedSectionVoxelTypes.SourcePage resolveSourcePage(
            ClientLevel level,
            int sectionX,
            int sectionY,
            int sectionZ,
            LevelChunkSection section
    ) {
        if (section == null) {
            /* Missing sections are not cached: a later stream-in must become visible immediately. */
            return AirSourcePage.PAGE;
        }
        if (!(section instanceof LevelChunkSectionRevision revisioned)) {
            throw new IllegalStateException("LevelChunkSection revision mixin is unavailable");
        }
        long revision = revisioned.mcvulkanrt$contentRevision();
        long packedSection = SectionPos.asLong(sectionX, sectionY, sectionZ);
        return SOURCE_PAGES.resolve(
                level,
                packedSection,
                section,
                revision,
                () -> captureSourcePage(section, sectionX, sectionY, sectionZ)
        );
    }

    private static CapturedSectionVoxelTypes.SourcePage captureSourcePage(
            LevelChunkSection section,
            int sectionX,
            int sectionY,
            int sectionZ
    ) {
        SourceCaptureScratchPool scratchPool = SOURCE_CAPTURE_SCRATCH.get();
        CapturedSectionVoxelTypes.SourcePageBuilder page = scratchPool.acquire();
        section.acquire();
        try {
            if (section.hasOnlyAir()) {
                return AirSourcePage.PAGE;
            }
            BlockState lastState = null;
            int lastStateId = 0;
            for (int y = 0; y < SectionVoxelSnapshot.SECTION_SIZE; y++) {
                for (int z = 0; z < SectionVoxelSnapshot.SECTION_SIZE; z++) {
                    for (int x = 0; x < SectionVoxelSnapshot.SECTION_SIZE; x++) {
                        BlockState state = section.getBlockState(x, y, z);
                        if (state == null) {
                            throw new IllegalStateException("chunk section returned null BlockState at section=("
                                    + sectionX + ", " + sectionY + ", " + sectionZ + ") local=("
                                    + x + ", " + y + ", " + z + ')');
                        }
                        if (state != lastState) {
                            lastState = state;
                            lastStateId = Block.getId(state);
                        }
                        page.setVoxelStateId(x, y, z, lastStateId);
                    }
                }
            }
            return page.build();
        } finally {
            section.release();
            scratchPool.release(page);
        }
    }

    private static int sourcePageIndex(int sectionDeltaX, int sectionDeltaY, int sectionDeltaZ) {
        return ((sectionDeltaZ + 1) * 3 + sectionDeltaY + 1) * 3 + sectionDeltaX + 1;
    }

    private static void captureDebugWorld(
            ClientLevel level,
            SectionKey key,
            CapturedSectionVoxelTypes.Builder captured
    ) {
        BlockPos.MutableBlockPos position = new BlockPos.MutableBlockPos();
        int originX = key.x() << 4;
        int originY = key.y() << 4;
        int originZ = key.z() << 4;
        BlockState lastState = null;
        int lastStateId = 0;
        for (int y = BOUNDARY_MIN; y <= BOUNDARY_MAX; y++) {
            for (int z = BOUNDARY_MIN; z <= BOUNDARY_MAX; z++) {
                for (int x = BOUNDARY_MIN; x <= BOUNDARY_MAX; x++) {
                    if (!insideCenter(x, y, z)
                            && !SectionBoundarySnapshot.containsLightCoordinate(x, y, z)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(position.set(originX + x, originY + y, originZ + z));
                    if (state == null) {
                        throw new IllegalStateException("debug level returned null BlockState at "
                                + key + " local=(" + x + ", " + y + ", " + z + ')');
                    }
                    if (state != lastState) {
                        lastState = state;
                        lastStateId = Block.getId(state);
                    }
                    captured.setVoxelStateId(x, y, z, lastStateId);
                }
            }
        }
    }

    private static LevelChunkSection sectionAt(LevelChunk chunk, int sectionY) {
        if (chunk == null) {
            return null;
        }
        int sectionIndex = chunk.getSectionIndexFromSectionY(sectionY);
        LevelChunkSection[] sections = chunk.getSections();
        return sectionIndex < 0 || sectionIndex >= sections.length ? null : sections[sectionIndex];
    }

    @Override
    public BlockState getBlockState(BlockPos position) {
        int x = position.getX() - (key.x() << 4);
        int y = position.getY() - (key.y() << 4);
        int z = position.getZ() - (key.z() << 4);
        int voxelTypeId = blockStates.voxelTypeIdAt(x, y, z);
        BlockState state = Block.stateById(voxelTypeId);
        if (state == null) {
            throw new IllegalStateException("captured block-state id is unknown: " + voxelTypeId + " at " + key);
        }
        return state;
    }

    @Override
    public FluidState getFluidState(BlockPos position) {
        return getBlockState(position).getFluidState();
    }

    @Override
    public CardinalLighting cardinalLighting() {
        return cardinalLighting;
    }

    @Override
    public LevelLightEngine getLightEngine() {
        return lightEngine;
    }

    @Override
    public int getBlockTint(BlockPos position, ColorResolver resolver) {
        return level.getBlockTint(position, resolver);
    }

    @Override
    public @Nullable BlockEntity getBlockEntity(BlockPos position) {
        return null;
    }

    @Override
    public int getHeight() {
        return height;
    }

    @Override
    public int getMinY() {
        return minY;
    }

    public long estimatedRetainedBytes() {
        return blockStates.estimatedRetainedBytes();
    }

    private static boolean insideCenter(int x, int y, int z) {
        return x >= 0 && x < SectionVoxelSnapshot.SECTION_SIZE
                && y >= 0 && y < SectionVoxelSnapshot.SECTION_SIZE
                && z >= 0 && z < SectionVoxelSnapshot.SECTION_SIZE;
    }

    /** Render-thread arena with isolated fallback builders for unexpected reentrant capture. */
    private static final class CaptureScratchPool {
        private final CapturedSectionVoxelTypes.Builder primary = CapturedSectionVoxelTypes.builder();
        private boolean primaryInUse;

        private CapturedSectionVoxelTypes.Builder acquire() {
            if (primaryInUse) {
                return CapturedSectionVoxelTypes.builder();
            }
            primaryInUse = true;
            primary.reset();
            return primary;
        }

        private void release(CapturedSectionVoxelTypes.Builder captured) {
            captured.reset();
            if (captured == primary) {
                primaryInUse = false;
            }
        }
    }

    private static final class SourceCaptureScratchPool {
        private final CapturedSectionVoxelTypes.SourcePageBuilder primary =
                CapturedSectionVoxelTypes.SourcePage.builder();
        private boolean primaryInUse;

        private CapturedSectionVoxelTypes.SourcePageBuilder acquire() {
            if (primaryInUse) {
                return CapturedSectionVoxelTypes.SourcePage.builder();
            }
            primaryInUse = true;
            primary.reset();
            return primary;
        }

        private void release(CapturedSectionVoxelTypes.SourcePageBuilder captured) {
            captured.reset();
            if (captured == primary) {
                primaryInUse = false;
            }
        }
    }

    private static final class AirSourcePage {
        private static final CapturedSectionVoxelTypes.SourcePage PAGE =
                CapturedSectionVoxelTypes.SourcePage.uniform(Block.getId(Blocks.AIR.defaultBlockState()));
    }

}

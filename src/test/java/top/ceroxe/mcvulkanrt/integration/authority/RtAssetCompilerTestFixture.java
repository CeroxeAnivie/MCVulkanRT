package top.ceroxe.mcvulkanrt.integration.authority;

import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;
import top.ceroxe.mcvulkanrt.integration.asset.RtResolvedFluidModel;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtBlockEntitySnapshotData;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtEntitySnapshotData;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCaptureTarget;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionSnapshot;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotCaptureResult;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotCaptureStatus;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFactory;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotSource;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCaptureAdmission;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCapturePreflight;

/** Produces real pooled G5 snapshots for detached G7 host tests. */
public final class RtAssetCompilerTestFixture implements AutoCloseable {
    private final RtContentDependencySelfTest.Fixture authorityFixture;
    private final RtAuthorityRegistry registry;
    private final RtSnapshotFactory factory;
    private final Source source;

    public RtAssetCompilerTestFixture(
            RtAssetResourceGeneration resources,
            boolean fillSection,
            boolean fluidAtOrigin
    ) {
        this(resources, true, fillSection, fluidAtOrigin);
    }

    public RtAssetCompilerTestFixture(
            RtAssetResourceGeneration resources,
            boolean includeOriginBlock,
            boolean fillSection,
            boolean fluidAtOrigin
    ) {
        this(resources, new Source(resources, includeOriginBlock, fillSection, fluidAtOrigin));
    }

    public RtAssetCompilerTestFixture(
            RtAssetResourceGeneration resources,
            RtAssetCompilerTestVolume volume
    ) {
        this(resources, new Source(resources, volume));
    }

    private RtAssetCompilerTestFixture(
            RtAssetResourceGeneration resources,
            Source source
    ) {
        RtContentDependencySelfTest.Fixture fixture = new RtContentDependencySelfTest.Fixture();
        authorityFixture = fixture;
        registry = fixture.registry;
        fixture.event(
                McAuthorityEventType.MODEL_RESOURCES_RELOADED,
                0, 0L, 0L, resources.generation(), 0L
        );
        fixture.flush();
        fixture.activateLevel();
        long chunkKey = ChunkPos.pack(0, 0);
        fixture.world.putChunk(chunkKey, -2, 5);
        for (int sectionY = -2; sectionY < 3; sectionY++) {
            fixture.world.setSectionEmpty(
                    SectionPos.asLong(0, sectionY, 0), source.emptyForAuthority()
            );
        }
        fixture.event(McAuthorityEventType.CHUNK_ADD_HINT, 0, chunkKey, 0L, 0L, 0L);
        long ticket = fixture.nextTicket();
        fixture.fullPacket(chunkKey, ticket);
        fixture.fullQueued(chunkKey, ticket, -3, 0b111_1111L);
        fixture.lightApplied(chunkKey, ticket, true);
        fixture.commitBoundary();
        fixture.flush();
        this.source = source;
        factory = new RtSnapshotFactory(
                registry,
                source,
                () -> 0L,
                () -> resources,
                4,
                64
        );
    }

    public RtSectionSnapshot capture() {
        return capture(SectionPos.asLong(0, 0, 0));
    }

    public RtSectionSnapshot capture(long sectionKey) {
        RtSnapshotCaptureResult<RtSectionSnapshot> result = factory.captureSection(sectionKey);
        if (result.status() != RtSnapshotCaptureStatus.CAPTURED) {
            throw new AssertionError("G7 fixture snapshot failed: " + result.status());
        }
        return result.snapshot();
    }

    public RtSectionCaptureAdmission preflightAdmission() {
        RtSectionCapturePreflight preflight = factory.preflightSection(
                SectionPos.asLong(0, 0, 0), new RtSectionCapturePreflight()
        );
        return preflight.admission();
    }

    RtAuthorityRegistry registry() {
        return registry;
    }

    RtSnapshotFactory factory() {
        return factory;
    }

    void changeBlockInsideSection(long sectionKey) {
        authorityFixture.blockChanged(new net.minecraft.core.BlockPos(
                net.minecraft.core.SectionPos.sectionToBlockCoord(
                        net.minecraft.core.SectionPos.x(sectionKey)
                ) + 8,
                net.minecraft.core.SectionPos.sectionToBlockCoord(
                        net.minecraft.core.SectionPos.y(sectionKey)
                ) + 8,
                net.minecraft.core.SectionPos.sectionToBlockCoord(
                        net.minecraft.core.SectionPos.z(sectionKey)
                ) + 8
        ));
        authorityFixture.flush();
    }

    void makeOriginSectionEmpty() {
        source.includeOriginBlock = false;
        for (int sectionY = -2; sectionY < 3; sectionY++) {
            long sectionKey = SectionPos.asLong(0, sectionY, 0);
            authorityFixture.world.setSectionEmpty(sectionKey, true);
            authorityFixture.event(
                    McAuthorityEventType.SECTION_EMPTINESS_HINT,
                    0, sectionKey, 0L, 0L, 0L
            );
        }
    }

    void makeOriginSectionNonEmpty() {
        source.includeOriginBlock = true;
        for (int sectionY = -2; sectionY < 3; sectionY++) {
            long sectionKey = SectionPos.asLong(0, sectionY, 0);
            authorityFixture.world.setSectionEmpty(sectionKey, false);
            authorityFixture.event(
                    McAuthorityEventType.SECTION_EMPTINESS_HINT,
                    0, sectionKey, 0L, 0L, 0L
            );
        }
    }

    void addReadyChunk(int chunkX, int chunkZ) {
        long chunkKey = ChunkPos.pack(chunkX, chunkZ);
        authorityFixture.world.putChunk(chunkKey, -2, 5);
        for (int sectionY = -2; sectionY < 3; sectionY++) {
            authorityFixture.world.setSectionEmpty(
                    SectionPos.asLong(chunkX, sectionY, chunkZ), false
            );
        }
        authorityFixture.event(McAuthorityEventType.CHUNK_ADD_HINT, 0, chunkKey, 0L, 0L, 0L);
        long ticket = authorityFixture.nextTicket();
        authorityFixture.fullPacket(chunkKey, ticket);
        authorityFixture.fullQueued(chunkKey, ticket, -3, 0b111_1111L);
        authorityFixture.lightApplied(chunkKey, ticket, true);
        authorityFixture.commitBoundary();
        authorityFixture.flush();
    }

    /** Replaces one ready Chunk through the real G3 unload/re-add generation protocol. */
    void replaceReadyChunkGeneration(int chunkX, int chunkZ) {
        long chunkKey = ChunkPos.pack(chunkX, chunkZ);
        authorityFixture.world.removeChunk(chunkKey);
        authorityFixture.event(McAuthorityEventType.CHUNK_REMOVED, 0, chunkKey, 0L, 0L, 0L);
        authorityFixture.flush();
        authorityFixture.world.putChunk(chunkKey, -2, 5);
        for (int sectionY = -2; sectionY < 3; sectionY++) {
            authorityFixture.world.setSectionEmpty(
                    SectionPos.asLong(chunkX, sectionY, chunkZ), false
            );
        }
        authorityFixture.event(McAuthorityEventType.CHUNK_ADD_HINT, 0, chunkKey, 0L, 0L, 0L);
        long ticket = authorityFixture.nextTicket();
        authorityFixture.fullPacket(chunkKey, ticket);
        authorityFixture.fullQueued(chunkKey, ticket, -3, 0b111_1111L);
        authorityFixture.lightApplied(chunkKey, ticket, true);
        authorityFixture.commitBoundary();
        authorityFixture.flush();
    }

    long sourcePreflightCalls() {
        return source.preflightCalls;
    }

    void unloadOriginChunk() {
        long chunkKey = net.minecraft.world.level.ChunkPos.pack(0, 0);
        authorityFixture.world.removeChunk(chunkKey);
        authorityFixture.event(McAuthorityEventType.CHUNK_REMOVED, 0, chunkKey, 0L, 0L, 0L);
        authorityFixture.flush();
    }

    void queueOriginBlockChange() {
        authorityFixture.blockChanged(new net.minecraft.core.BlockPos(8, 8, 8));
    }

    void flushAuthority() {
        authorityFixture.flush();
    }

    @Override
    public void close() {
        factory.close();
        if (factory.snapshot().gateFailed() || factory.snapshot().activeLeases() != 0) {
            throw new AssertionError("G7 fixture retained G5 lease debt: " + factory.snapshot());
        }
    }

    private static final class Source implements RtSnapshotSource {
        private final RtAssetResourceGeneration resources;
        private boolean includeOriginBlock;
        private final boolean fillSection;
        private final boolean fluidAtOrigin;
        private final RtAssetCompilerTestVolume volume;
        private final int airId = Block.getId(Blocks.AIR.defaultBlockState());
        private final int stoneId = Block.getId(Blocks.STONE.defaultBlockState());
        private final int emptyFluidId = Fluid.FLUID_STATE_REGISTRY.getId(Fluids.EMPTY.defaultFluidState());
        private final int waterFluidId = Fluid.FLUID_STATE_REGISTRY.getId(Fluids.WATER.defaultFluidState());
        private long preflightCalls;

        private Source(
                RtAssetResourceGeneration resources,
                boolean includeOriginBlock,
                boolean fillSection,
                boolean fluidAtOrigin
        ) {
            this.resources = resources;
            this.includeOriginBlock = includeOriginBlock;
            this.fillSection = fillSection;
            this.fluidAtOrigin = fluidAtOrigin;
            volume = null;
        }

        private Source(RtAssetResourceGeneration resources, RtAssetCompilerTestVolume volume) {
            this.resources = resources;
            this.volume = java.util.Objects.requireNonNull(volume, "volume");
            includeOriginBlock = false;
            fillSection = false;
            fluidAtOrigin = false;
        }

        @Override
        public RtSectionCaptureAdmission preflightSection(
                long sectionKey,
                RtAssetResourceGeneration ignored
        ) {
            preflightCalls++;
            if (volume != null) return preflightVolume();
            if (fluidAtOrigin) {
                RtResolvedFluidModel fluidModel = resources.fluidModel(waterFluidId);
                if (fluidModel == null) return RtSectionCaptureAdmission.BLOCKED_FLUID_ASSETS;
            }
            if (!includeOriginBlock && !fillSection) return RtSectionCaptureAdmission.EMPTY_SECTION;
            return RtSectionCaptureAdmission.CAPTURE_REQUIRED;
        }

        private boolean emptyForAuthority() {
            if (volume != null) return preflightVolume() == RtSectionCaptureAdmission.EMPTY_SECTION;
            return !includeOriginBlock && !fillSection && !fluidAtOrigin;
        }

        @Override
        public void captureSection(
                long sectionKey,
                RtAssetResourceGeneration ignored,
                RtSectionCaptureTarget target
        ) {
            if (volume != null) {
                captureVolume(target);
                return;
            }
            if (!includeOriginBlock && !fillSection && !fluidAtOrigin) {
                target.emptySection();
                return;
            }
            target.sectionShading(true, 0.5f, 1.0f, 0.8f, 0.8f, 0.6f, 0.6f);
            for (int z = -2; z <= 17; z++) {
                for (int y = -2; y <= 17; y++) {
                    for (int x = -2; x <= 17; x++) {
                        boolean center = x >= 0 && x < 16 && y >= 0 && y < 16 && z >= 0 && z < 16;
                        boolean stone = center && (fillSection
                                || includeOriginBlock && x == 0 && y == 0 && z == 0);
                        net.minecraft.world.level.block.state.BlockState state =
                                stone ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState();
                        target.aoOcclusion(x, y, z,
                                !state.isViewBlocking(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                                        || state.getLightDampening() == 0);
                        if (x < -1 || x > 16 || y < -1 || y > 16 || z < -1 || z > 16) continue;
                        int blockStateId = stone ? stoneId : airId;
                        int fluidStateId = fluidAtOrigin && x == 0 && y == 0 && z == 0
                                ? waterFluidId : emptyFluidId;
                        boolean full = state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                        target.voxel(x, y, z, blockStateId, fluidStateId, 0,
                                state.getShadeBrightness(EmptyBlockGetter.INSTANCE, BlockPos.ZERO),
                                full);
                        if (x >= 0 && x < 16 && y >= 0 && y < 16 && z >= 0 && z < 16) {
                            target.fluidSurface(x, y, z, 0xffffff, 0.0f, 0.0f);
                        }
                        if (center) {
                            target.centerVoxel(x, y, z, 1L);
                            int tintCount = resources.tintIndexCount(blockStateId);
                            target.modelTints(x, y, z, tintCount, 0, 0, 0, 0);
                        }
                    }
                }
            }
        }

        private RtSectionCaptureAdmission preflightVolume() {
            boolean payload = false;
            for (int z = 0; z < 16; z++) {
                for (int y = 0; y < 16; y++) {
                    for (int x = 0; x < 16; x++) {
                        int fluidStateId = volume.fluidStateId(x, y, z);
                        if (fluidStateId != emptyFluidId) {
                            payload = true;
                            RtResolvedFluidModel fluidModel = resources.fluidModel(fluidStateId);
                            if (fluidModel == null) return RtSectionCaptureAdmission.BLOCKED_FLUID_ASSETS;
                        }
                        int blockStateId = volume.blockStateId(x, y, z);
                        net.minecraft.world.level.block.state.BlockState state = Block.stateById(blockStateId);
                        if (state == null) return RtSectionCaptureAdmission.INVALID_SOURCE;
                        if (state.isAir()) continue;
                        payload = true;
                        try {
                            resources.possibleRequirements(blockStateId);
                        } catch (IndexOutOfBoundsException invalid) {
                            return RtSectionCaptureAdmission.INVALID_SOURCE;
                        }
                    }
                }
            }
            return payload ? RtSectionCaptureAdmission.CAPTURE_REQUIRED
                    : RtSectionCaptureAdmission.EMPTY_SECTION;
        }

        private void captureVolume(RtSectionCaptureTarget target) {
            target.sectionShading(volume.ambientOcclusionEnabled(),
                    0.5f, 1.0f, 0.8f, 0.8f, 0.6f, 0.6f);
            for (int z = -2; z <= 17; z++) {
                for (int y = -2; y <= 17; y++) {
                    for (int x = -2; x <= 17; x++) {
                        target.aoOcclusion(x, y, z, volume.aoTranslucent(x, y, z));
                        if (x < -1 || x > 16 || y < -1 || y > 16 || z < -1 || z > 16) continue;
                        int blockStateId = volume.blockStateId(x, y, z);
                        target.voxel(x, y, z, blockStateId, volume.fluidStateId(x, y, z),
                                volume.packedLight(x, y, z), volume.shadeBrightness(x, y, z),
                                volume.collisionShapeFullBlock(x, y, z));
                        boolean center = x >= 0 && x < 16 && y >= 0 && y < 16 && z >= 0 && z < 16;
                        if (!center) continue;
                        target.fluidSurface(x, y, z, volume.fluidTintRgb(x, y, z),
                                volume.fluidFlowX(x, y, z), volume.fluidFlowZ(x, y, z));
                        target.centerVoxel(x, y, z, 1L);
                        int tintCount = resources.tintIndexCount(blockStateId);
                        target.modelTints(x, y, z, tintCount,
                                volume.modelTint(x, y, z, 0), volume.modelTint(x, y, z, 1),
                                volume.modelTint(x, y, z, 2), volume.modelTint(x, y, z, 3));
                    }
                }
            }
        }

        @Override
        public RtEntitySnapshotData captureEntity(int entityId) {
            return null;
        }

        @Override
        public RtBlockEntitySnapshotData captureBlockEntity(long blockPos) {
            return null;
        }
    }
}

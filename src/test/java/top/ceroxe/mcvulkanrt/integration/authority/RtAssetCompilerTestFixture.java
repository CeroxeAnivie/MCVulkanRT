package top.ceroxe.mcvulkanrt.integration.authority;

import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtBlockEntitySnapshotData;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtEntitySnapshotData;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCaptureTarget;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionSnapshot;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotCaptureResult;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotCaptureStatus;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFactory;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotSource;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCaptureAdmission;
import top.ceroxe.mcvulkanrt.integration.asset.RtSectionAssetRequirements;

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
        fixture.event(McAuthorityEventType.CHUNK_ADD_HINT, 0, chunkKey, 0L, 0L, 0L);
        long ticket = fixture.nextTicket();
        fixture.fullPacket(chunkKey, ticket);
        fixture.fullQueued(chunkKey, ticket, -3, 0b111_1111L);
        fixture.lightApplied(chunkKey, ticket, true);
        fixture.commitBoundary();
        fixture.flush();
        source = new Source(resources, includeOriginBlock, fillSection, fluidAtOrigin);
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
        private final int airId = Block.getId(Blocks.AIR.defaultBlockState());
        private final int stoneId = Block.getId(Blocks.STONE.defaultBlockState());
        private final int emptyFluidId = Fluid.FLUID_STATE_REGISTRY.getId(Fluids.EMPTY.defaultFluidState());
        private final int waterFluidId = Fluid.FLUID_STATE_REGISTRY.getId(Fluids.WATER.defaultFluidState());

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
        }

        @Override
        public RtSectionCaptureAdmission preflightSection(
                long sectionKey,
                RtAssetResourceGeneration ignored
        ) {
            if (fluidAtOrigin) return RtSectionCaptureAdmission.BLOCKED_FLUID_ASSETS;
            if (!includeOriginBlock && !fillSection) return RtSectionCaptureAdmission.EMPTY_SECTION;
            int requirements = resources.possibleRequirements(stoneId);
            if (RtSectionAssetRequirements.requiresAmbientOcclusion(requirements)) {
                return RtSectionCaptureAdmission.BLOCKED_AMBIENT_OCCLUSION;
            }
            if (RtSectionAssetRequirements.requiresAnimationClock(requirements)) {
                return RtSectionCaptureAdmission.BLOCKED_ANIMATION_CLOCK;
            }
            return RtSectionCaptureAdmission.CAPTURE_REQUIRED;
        }

        @Override
        public void captureSection(
                long sectionKey,
                RtAssetResourceGeneration ignored,
                RtSectionCaptureTarget target
        ) {
            if (!includeOriginBlock && !fillSection && !fluidAtOrigin) {
                target.emptySection();
                return;
            }
            for (int z = -1; z <= 16; z++) {
                for (int y = -1; y <= 16; y++) {
                    for (int x = -1; x <= 16; x++) {
                        boolean center = x >= 0 && x < 16 && y >= 0 && y < 16 && z >= 0 && z < 16;
                        boolean stone = center && (fillSection
                                || includeOriginBlock && x == 0 && y == 0 && z == 0);
                        int blockStateId = stone ? stoneId : airId;
                        int fluidStateId = fluidAtOrigin && x == 0 && y == 0 && z == 0
                                ? waterFluidId : emptyFluidId;
                        target.voxel(x, y, z, blockStateId, fluidStateId, 0);
                        if (center) {
                            target.centerVoxel(x, y, z, 1L);
                            int tintCount = resources.tintIndexCount(blockStateId);
                            target.modelTints(x, y, z, tintCount, 0, 0, 0, 0);
                        }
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

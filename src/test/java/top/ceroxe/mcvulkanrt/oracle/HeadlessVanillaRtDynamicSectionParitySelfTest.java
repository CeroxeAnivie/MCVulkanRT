package top.ceroxe.mcvulkanrt.oracle;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.client.ClientBootstrap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionGeometrySnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshBuilder;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMesher;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionNeighborhood;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionOracleReplay;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTraceComparator;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTriangleMesh;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

/**
 * No-window, same-coordinate dynamic BlockState parity gate.
 *
 * <p>Static cases cannot expose a stale renderer-owned cache: constructing a
 * new world for every state lets the wrong previous material, model variant,
 * fluid surface, light payload, or mesh disappear before it is observed. This
 * gate deliberately keeps SceneDatabase, SectionMeshCache, and the global
 * material catalog alive while one block repeatedly changes state. Every
 * accepted mutation is compiled by the target-Jar SectionCompiler and rebuilt
 * by the RT scene path from the same immutable snapshot.</p>
 */
public final class HeadlessVanillaRtDynamicSectionParitySelfTest {
    private static final int OWNER_LOCAL_X = 7;
    private static final int OWNER_LOCAL_Y = 8;
    private static final int OWNER_LOCAL_Z = 7;

    private HeadlessVanillaRtDynamicSectionParitySelfTest() {
    }

    public static void main(String[] args) {
        System.setProperty("java.awt.headless", "true");
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ClientBootstrap.bootstrap();
        Bootstrap.validate();
        SectionMesher.enableMinecraftFluidOcclusionShapes();
        VanillaMaterialExtractor.install();

        try (HeadlessVanillaModelOracle.BakedModels models = HeadlessVanillaModelOracle.load(
                HeadlessVanillaModelOracle.AtlasConfiguration.deterministicDefaults());
             VanillaMaterialExtractor.MaterialModelSourceScope ignored =
                     VanillaMaterialExtractor.installMaterialModelSource(modelSource(models))) {
            runDynamicSequence(models);
        }
    }

    private static VanillaMaterialExtractor.MaterialModelSource modelSource(
            HeadlessVanillaModelOracle.BakedModels models
    ) {
        return new VanillaMaterialExtractor.MaterialModelSource() {
            @Override
            public net.minecraft.client.renderer.block.dispatch.BlockStateModel blockModel(BlockState state) {
                return models.blockStateModels().get(state);
            }

            @Override
            public net.minecraft.client.renderer.block.FluidModel fluidModel(
                    net.minecraft.world.level.material.FluidState state
            ) {
                return models.fluidStateModels().get(state);
            }
        };
    }

    private static void runDynamicSequence(HeadlessVanillaModelOracle.BakedModels models) {
        SectionKey key = new SectionKey(-11, 2, 13);
        BlockPos owner = worldPosition(key, OWNER_LOCAL_X, OWNER_LOCAL_Y, OWNER_LOCAL_Z);
        BlockPos neighbor = owner.east();
        List<Transition> transitions = transitions(owner, neighbor);

        SceneDatabase database = new SceneDatabase();
        SectionMeshCache meshCache = new SectionMeshCache(new SectionMeshBuilder());
        SectionOracleReplay replay = new SectionOracleReplay();
        SectionVoxelSnapshot previousSnapshot = null;
        SceneDatabase.SectionNeighborhoodRevision previousInputRevision = null;
        SectionRenderTrace baselineStoneRt = null;
        long contentRevision = 0L;
        int comparedTransitions = 0;

        for (int index = 0; index < transitions.size(); index++) {
            Transition transition = transitions.get(index);
            String context = "transition=" + index + "(" + transition.name() + ")";
            if (transition.action() == Action.REMOVE) {
                require(previousSnapshot != null, context + " cannot remove an absent section");
                contentRevision++;
                applyRemoval(
                        models,
                        database,
                        meshCache,
                        replay,
                        key,
                        transition,
                        contentRevision,
                        context
                );
                previousSnapshot = null;
                previousInputRevision = null;
                continue;
            }

            SectionVoxelSnapshot offeredSnapshot = snapshot(key, transition);
            boolean sameContent = previousSnapshot != null
                    && previousSnapshot.hasSameVoxelContent(offeredSnapshot);
            require(
                    sameContent == (transition.action() == Action.NO_OP),
                    context + " action classification disagrees with exact snapshot content"
            );

            database.replaceBlockMutationSectionSnapshot(offeredSnapshot);
            SceneUpdateBatch batch = database.drainPendingUpdates();
            if (transition.action() == Action.NO_OP) {
                assertNoOpBatch(batch, key, context);
            } else {
                contentRevision++;
                assertMutationBatch(batch, key, offeredSnapshot, context);
            }

            SceneDatabase.SectionBuildInput input = database.snapshotSectionBuildInput(key);
            require(input != null, context + " must retain one buildable resident source");
            require(input.snapshot().hasSameVoxelContent(offeredSnapshot),
                    context + " SceneDatabase source differs from offered snapshot");

            if (transition.action() == Action.NO_OP) {
                require(input.revision().equals(previousInputRevision),
                        context + " no-op must not advance the exact neighborhood revision");
            } else if (previousInputRevision != null) {
                require(!input.revision().equals(previousInputRevision),
                        context + " changed snapshot must advance the exact neighborhood revision");
            }

            SectionTriangleMesh mesh;
            if (transition.action() == Action.NO_OP) {
                mesh = meshCache.snapshot(key);
                require(mesh != null, context + " no-op must reuse the committed mesh");
            } else {
                mesh = buildRtMesh(input);
                SectionMeshCache.ApplyResult apply = meshCache.applyPrepared(
                        Map.of(key, mesh), Set.of(), false);
                require(apply.builtInBatch() == 1 && meshCache.snapshot(key) != null,
                        context + " changed snapshot must replace exactly one cached mesh");
            }

            TracePair pair = compareFullParity(models, input.snapshot(), input.neighborhood(), mesh,
                    transition.ambientOcclusion(), contentRevision, context);
            applyReplay(replay, transition.eventKind(), key,
                    transition.action() != Action.NO_OP, contentRevision, pair, context);
            comparedTransitions++;

            if (transition.captureStoneBaseline()) {
                baselineStoneRt = pair.rt();
            }
            if (transition.requireStoneBaseline()) {
                require(baselineStoneRt != null, context + " has no initial stone baseline");
                SectionRenderTrace normalizedBaseline = withRevision(baselineStoneRt, contentRevision);
                SectionRenderTraceComparator.Result restored = SectionRenderTraceComparator.compare(
                        normalizedBaseline, pair.rt(), SectionRenderTraceComparator.Policy.full());
                require(restored.matches(), context + " restored stone retained stale dynamic data: "
                        + restored.firstDifference());
            }

            previousSnapshot = input.snapshot();
            previousInputRevision = input.revision();
        }

        require(comparedTransitions >= 10,
                "dynamic parity matrix must compare a substantial mutation sequence");
        System.out.println("strict headless Vanilla/RT dynamic section parity passed: transitions="
                + transitions.size() + ", compared=" + comparedTransitions
                + ", finalRevision=" + contentRevision);
    }

    private static void applyRemoval(
            HeadlessVanillaModelOracle.BakedModels models,
            SceneDatabase database,
            SectionMeshCache meshCache,
            SectionOracleReplay replay,
            SectionKey key,
            Transition transition,
            long contentRevision,
            String context
    ) {
        SectionVoxelSnapshot emptySnapshot = snapshot(key, transition);
        database.removeBlockMutationSectionSnapshot(key);
        SceneUpdateBatch batch = database.drainPendingUpdates();
        require(batch.removedSections().equals(Set.of(key)),
                context + " must publish the exact removed section");
        require(batch.sectionSnapshots().isEmpty(),
                context + " removal must not republish a stale source snapshot");
        require(batch.hasBatchBlockMutationSource() && batch.hasBatchSectionRemovalSource(),
                context + " removal provenance must retain block-mutation and section-removal flags");
        require(database.snapshotSectionBuildInput(key) == null,
                context + " removed section must not remain buildable");

        SectionMeshCache.ApplyResult removal = meshCache.applyPrepared(Map.of(), Set.of(key), false);
        require(removal.removedInBatch() == 1 && meshCache.snapshot(key) == null,
                context + " removal must evict the previously committed mesh");

        SectionNeighborhood neighborhood = SectionNeighborhood.fromSnapshots(
                key, Map.of(), emptySnapshot.capturedBoundary());
        SectionTriangleMesh emptyMesh = new SectionMeshBuilder().build(
                new SectionMesher().build(emptySnapshot, 0, 0, neighborhood));
        require(emptyMesh.triangleCount() == 0,
                context + " empty source unexpectedly produced RT geometry");
        TracePair emptyPair = compareFullParity(
                models,
                emptySnapshot,
                neighborhood,
                emptyMesh,
                transition.ambientOcclusion(),
                contentRevision,
                context
        );
        require(emptyPair.vanilla().quads().isEmpty() && emptyPair.rt().quads().isEmpty(),
                context + " removal must leave both renderers empty");

        SectionOracleReplay.Result replayResult = replay.apply(new SectionOracleReplay.Event(
                transition.eventKind(), List.of(key), List.of(), contentRevision, true));
        require(replayResult.accepted(), context + " causal removal replay failed: " + replayResult.reason());
    }

    private static SectionVoxelSnapshot snapshot(SectionKey key, Transition transition) {
        HeadlessVanillaSectionOracle.BrightnessQuery brightness = (layer, ignored) ->
                layer == LightLayer.SKY ? transition.skyLight() : transition.blockLight();
        return HeadlessVanillaSectionOracle.extractSnapshot(
                key,
                transition.blocks(),
                brightness,
                ignored -> transition.tintArgb()
        );
    }

    private static SectionTriangleMesh buildRtMesh(SceneDatabase.SectionBuildInput input) {
        SectionGeometrySnapshot geometry = new SectionMesher().build(
                input.snapshot(), 0, 0, input.neighborhood());
        return new SectionMeshBuilder().build(geometry);
    }

    private static TracePair compareFullParity(
            HeadlessVanillaModelOracle.BakedModels models,
            SectionVoxelSnapshot snapshot,
            SectionNeighborhood neighborhood,
            SectionTriangleMesh mesh,
            boolean ambientOcclusion,
            long contentRevision,
            String context
    ) {
        HeadlessVanillaSectionOracle.OwnedTrace owned =
                HeadlessVanillaSectionOracle.compileOwnedSnapshot(models, snapshot, ambientOcclusion);
        SectionRenderTrace vanilla = withRevision(owned.canonical(), contentRevision);
        SectionRenderTrace rt = SectionRenderTrace.rt(mesh, contentRevision);

        SectionRenderTraceComparator.Result geometry = SectionRenderTraceComparator.compare(
                vanilla, rt, SectionRenderTraceComparator.Policy.geometryOnly());
        require(geometry.matches(), context + " dynamic geometry mismatch: " + geometry.firstDifference());
        SectionRenderTraceComparator.Result full = SectionRenderTraceComparator.compare(
                vanilla, rt, SectionRenderTraceComparator.Policy.full());
        require(full.matches(), context + " dynamic full-data mismatch: " + full.firstDifference());
        require(neighborhood.centerKey().equals(snapshot.key()),
                context + " compared a neighborhood from another section");
        return new TracePair(vanilla, rt);
    }

    private static void applyReplay(
            SectionOracleReplay replay,
            SectionOracleReplay.EventKind eventKind,
            SectionKey key,
            boolean changed,
            long contentRevision,
            TracePair pair,
            String context
    ) {
        SectionOracleReplay.SectionUpdate update = new SectionOracleReplay.SectionUpdate(
                key,
                changed,
                contentRevision,
                contentRevision,
                contentRevision,
                pair.vanilla(),
                pair.rt()
        );
        SectionOracleReplay.Result result = replay.apply(new SectionOracleReplay.Event(
                eventKind, List.of(update), contentRevision, true));
        require(result.accepted(), context + " causal replay failed: " + result.reason());
    }

    private static void assertMutationBatch(
            SceneUpdateBatch batch,
            SectionKey key,
            SectionVoxelSnapshot expected,
            String context
    ) {
        require(batch.hasChanges() && batch.dirtySections().contains(key),
                context + " mutation did not dirty its resident section");
        require(batch.sectionSnapshots().get(key) != null
                        && batch.sectionSnapshots().get(key).hasSameVoxelContent(expected),
                context + " mutation batch did not carry the exact new source");
        int flags = batch.sourceFlagsForSection(key);
        require((flags & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0
                        && (flags & SceneUpdateBatch.SOURCE_DIRECT_CONTENT) != 0,
                context + " mutation batch lost direct block-state provenance");
    }

    private static void assertNoOpBatch(SceneUpdateBatch batch, SectionKey key, String context) {
        require(!batch.hasChanges(), context + " byte-identical state must not schedule a rebuild");
        require(!batch.sectionSnapshots().containsKey(key),
                context + " no-op must not republish an unchanged source");
        require(batch.sourceFlagsForSection(key) == 0,
                context + " no-op must not invent section source flags");
    }

    private static SectionRenderTrace withRevision(SectionRenderTrace trace, long revision) {
        return new SectionRenderTrace(
                trace.formatVersion(), trace.source(), trace.key(), revision, trace.quads());
    }

    private static List<Transition> transitions(BlockPos owner, BlockPos neighbor) {
        BlockState stone = Blocks.STONE.defaultBlockState();
        BlockState glass = Blocks.GLASS.defaultBlockState();
        BlockState waterStill = Blocks.WATER.defaultBlockState();
        BlockState waterFlowing = waterStill.setValue(LiquidBlock.LEVEL, 3);
        BlockState lampOff = Blocks.REDSTONE_LAMP.defaultBlockState()
                .setValue(BlockStateProperties.LIT, false);
        BlockState lampOn = lampOff.setValue(BlockStateProperties.LIT, true);
        Map<BlockPos, BlockState> stoneOnly = Map.of(owner, stone);

        return List.of(
                new Transition("load-stone", Action.MUTATE, SectionOracleReplay.EventKind.LOAD,
                        stoneOnly, 0, 15, 0xffff_ffff, true, true, false),
                new Transition("stone-no-op", Action.NO_OP, SectionOracleReplay.EventKind.WAIT_STABLE,
                        stoneOnly, 0, 15, 0xffff_ffff, true, false, false),
                new Transition("stone-to-glass", Action.MUTATE, SectionOracleReplay.EventKind.SOURCE_MUTATION,
                        Map.of(owner, glass), 0, 15, 0xffff_ffff, true, false, false),
                new Transition("glass-to-stone", Action.MUTATE, SectionOracleReplay.EventKind.SOURCE_MUTATION,
                        stoneOnly, 0, 15, 0xffff_ffff, true, false, true),
                new Transition("place-occluding-neighbor", Action.MUTATE, SectionOracleReplay.EventKind.PLACE,
                        Map.of(owner, stone, neighbor, stone), 0, 15, 0xffff_ffff, true, false, false),
                new Transition("dig-occluding-neighbor", Action.MUTATE, SectionOracleReplay.EventKind.DIG,
                        stoneOnly, 0, 15, 0xffff_ffff, true, false, true),
                new Transition("block-and-sky-light-update", Action.MUTATE,
                        SectionOracleReplay.EventKind.NEIGHBOR_LIGHT,
                        stoneOnly, 12, 9, 0xffff_ffff, true, false, false),
                new Transition("stone-to-still-water", Action.MUTATE, SectionOracleReplay.EventKind.FLUID_TICK,
                        Map.of(owner, waterStill), 0, 15, 0xff3f_76e4, true, false, false),
                new Transition("still-to-flowing-water", Action.MUTATE, SectionOracleReplay.EventKind.FLUID_TICK,
                        Map.of(owner, waterFlowing), 0, 15, 0xff3f_76e4, true, false, false),
                new Transition("water-to-lava", Action.MUTATE, SectionOracleReplay.EventKind.FLUID_TICK,
                        Map.of(owner, Blocks.LAVA.defaultBlockState()), 0, 0, 0xffff_ffff, true, false, false),
                new Transition("lava-to-lamp-off", Action.MUTATE, SectionOracleReplay.EventKind.SOURCE_MUTATION,
                        Map.of(owner, lampOff), 0, 15, 0xffff_ffff, true, false, false),
                new Transition("lamp-off-to-lit", Action.MUTATE, SectionOracleReplay.EventKind.SOURCE_MUTATION,
                        Map.of(owner, lampOn), 0, 15, 0xffff_ffff, true, false, false),
                new Transition("dig-owner", Action.REMOVE, SectionOracleReplay.EventKind.DIG,
                        Map.of(), 0, 15, 0xffff_ffff, true, false, false),
                new Transition("replace-stone-after-removal", Action.MUTATE, SectionOracleReplay.EventKind.PLACE,
                        stoneOnly, 0, 15, 0xffff_ffff, true, false, true)
        );
    }

    private static BlockPos worldPosition(SectionKey key, int localX, int localY, int localZ) {
        return new BlockPos(
                (key.x() << 4) + localX,
                (key.y() << 4) + localY,
                (key.z() << 4) + localZ
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private enum Action {
        MUTATE,
        NO_OP,
        REMOVE
    }

    private record Transition(
            String name,
            Action action,
            SectionOracleReplay.EventKind eventKind,
            Map<BlockPos, BlockState> blocks,
            int blockLight,
            int skyLight,
            int tintArgb,
            boolean ambientOcclusion,
            boolean captureStoneBaseline,
            boolean requireStoneBaseline
    ) {
        private Transition {
            name = Objects.requireNonNull(name, "name");
            action = Objects.requireNonNull(action, "action");
            eventKind = Objects.requireNonNull(eventKind, "eventKind");
            blocks = Map.copyOf(Objects.requireNonNull(blocks, "blocks"));
            if (blockLight < 0 || blockLight > 15 || skyLight < 0 || skyLight > 15) {
                throw new IllegalArgumentException("transition light values must be in [0, 15]");
            }
            if (action == Action.REMOVE && !blocks.isEmpty()) {
                throw new IllegalArgumentException("remove transition must describe an empty section");
            }
            if (captureStoneBaseline && requireStoneBaseline) {
                throw new IllegalArgumentException("one transition cannot capture and require the baseline");
            }
        }
    }

    private record TracePair(SectionRenderTrace vanilla, SectionRenderTrace rt) {
        private TracePair {
            vanilla = Objects.requireNonNull(vanilla, "vanilla");
            rt = Objects.requireNonNull(rt, "rt");
        }
    }
}

package top.ceroxe.mcvulkanrt.oracle;

import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexSorting;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Objects;
import java.util.function.ToIntFunction;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import sun.misc.Unsafe;
import top.ceroxe.mcvulkanrt.bridge.VanillaCompiledSectionTraceCapture;
import top.ceroxe.mcvulkanrt.bridge.ChunkSectionExtractor;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionBoundarySnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTraceComparator;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTraceSemantics;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferSnapshot;
import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorSnapshot;

/** Runs the target Jar's SectionCompiler against an explicitly controlled world snapshot. */
final class HeadlessVanillaSectionOracle {
    private HeadlessVanillaSectionOracle() {
    }

    static SectionRenderTrace compile(
            HeadlessVanillaModelOracle.BakedModels models,
            SectionKey key,
            Map<BlockPos, BlockState> blocks,
            int blockLight,
            int skyLight,
            boolean ambientOcclusion
    ) {
        return compile(models, key, blocks, blockLight, skyLight, ambientOcclusion, ignored -> -1);
    }

    /**
     * Replays the immutable renderer snapshot through the target Jar's section
     * compiler. Boundary samples are required for vanilla culling/AO probes;
     * absent boundary data remains an explicit air fallback rather than a live
     * world read.
     */
    static SectionRenderTrace compileSnapshot(
            HeadlessVanillaModelOracle.BakedModels models,
            SectionVoxelSnapshot snapshot,
            boolean ambientOcclusion
    ) {
        Objects.requireNonNull(snapshot, "snapshot");
        SectionKey key = snapshot.key();
        Map<BlockPos, BlockState> states = snapshotStates(snapshot);
        return compile(
                models,
                key,
                states,
                (layer, position) -> snapshotBrightness(snapshot, layer, position),
                ambientOcclusion,
                position -> snapshotTintLayerZero(snapshot, position)
        );
    }

    static OwnedTrace compileOwnedSnapshot(
            HeadlessVanillaModelOracle.BakedModels models,
            SectionVoxelSnapshot snapshot,
            boolean ambientOcclusion
    ) {
        return compileOwnedSnapshot(models, snapshot, ambientOcclusion, false);
    }

    static OwnedTrace compileOwnedSnapshot(
            HeadlessVanillaModelOracle.BakedModels models,
            SectionVoxelSnapshot snapshot,
            boolean ambientOcclusion,
            boolean cutoutLeaves
    ) {
        Objects.requireNonNull(snapshot, "snapshot");
        return compileOwnedBlocks(
                models,
                snapshot.key(),
                snapshotStates(snapshot),
                (layer, position) -> snapshotBrightness(snapshot, layer, position),
                ambientOcclusion,
                cutoutLeaves,
                position -> snapshotTintLayerZero(snapshot, position)
        );
    }

    static SectionVoxelSnapshot extractSnapshot(
            SectionKey key,
            Map<BlockPos, BlockState> blocks,
            BrightnessQuery brightness,
            ToIntFunction<BlockPos> blockTint
    ) {
        Objects.requireNonNull(key, "key");
        HeadlessRenderSectionRegion region = HeadlessRenderSectionRegion.create(
                key,
                Objects.requireNonNull(blocks, "blocks"),
                Objects.requireNonNull(brightness, "brightness"),
                Objects.requireNonNull(blockTint, "blockTint")
        );
        return new ChunkSectionExtractor().extractCompiledSection(
                region,
                SectionPos.of(key.x(), key.y(), key.z())
        );
    }

    static SectionRenderTrace compile(
            HeadlessVanillaModelOracle.BakedModels models,
            SectionKey key,
            Map<BlockPos, BlockState> blocks,
            int blockLight,
            int skyLight,
            boolean ambientOcclusion,
            ToIntFunction<BlockPos> blockTint
    ) {
        return compile(
                models,
                key,
                blocks,
                (layer, ignored) -> layer == LightLayer.BLOCK ? blockLight : skyLight,
                ambientOcclusion,
                blockTint
        );
    }

    static SectionRenderTrace compile(
            HeadlessVanillaModelOracle.BakedModels models,
            SectionKey key,
            Map<BlockPos, BlockState> blocks,
            BrightnessQuery brightness,
            boolean ambientOcclusion,
            ToIntFunction<BlockPos> blockTint
    ) {
        return compile(models, key, blocks, brightness, ambientOcclusion, false, blockTint);
    }

    private static SectionRenderTrace compile(
            HeadlessVanillaModelOracle.BakedModels models,
            SectionKey key,
            Map<BlockPos, BlockState> blocks,
            BrightnessQuery brightness,
            boolean ambientOcclusion,
            boolean cutoutLeaves,
            ToIntFunction<BlockPos> blockTint
    ) {
        Objects.requireNonNull(models, "models");
        Objects.requireNonNull(key, "key");
        HeadlessRenderSectionRegion region = HeadlessRenderSectionRegion.create(
                key, blocks, brightness, blockTint);
        SectionCompiler compiler = new SectionCompiler(
                ambientOcclusion,
                cutoutLeaves,
                models.blockStateModels(),
                models.fluidStateModels(),
                BlockColors.createDefault());
        try (SectionBufferBuilderPack buffers = new SectionBufferBuilderPack()) {
            SectionCompiler.Results results = compiler.compile(
                    SectionPos.of(key.x(), key.y(), key.z()),
                    region,
                    VertexSorting.DISTANCE_TO_ORIGIN,
                    buffers);
            try {
                return VanillaCompiledSectionTraceCapture.capture(key, results.renderedLayers);
            } finally {
                results.release();
            }
        }
    }

    /**
     * Captures block ownership before MeshData erases it, while requiring the
     * owned replay to remain byte-semantically equivalent to SectionCompiler.
     */
    static OwnedTrace compileOwnedBlocks(
            HeadlessVanillaModelOracle.BakedModels models,
            SectionKey key,
            Map<BlockPos, BlockState> blocks,
            BrightnessQuery brightness,
            boolean ambientOcclusion,
            ToIntFunction<BlockPos> blockTint
    ) {
        return compileOwnedBlocks(models, key, blocks, brightness, ambientOcclusion, false, blockTint);
    }

    private static OwnedTrace compileOwnedBlocks(
            HeadlessVanillaModelOracle.BakedModels models,
            SectionKey key,
            Map<BlockPos, BlockState> blocks,
            BrightnessQuery brightness,
            boolean ambientOcclusion,
            boolean cutoutLeaves,
            ToIntFunction<BlockPos> blockTint
    ) {
        SectionRenderTrace authoritative = compile(
                models, key, blocks, brightness, ambientOcclusion, cutoutLeaves, blockTint);
        HeadlessRenderSectionRegion region = HeadlessRenderSectionRegion.create(key, blocks, brightness, blockTint);
        ModelBlockRenderer renderer = new ModelBlockRenderer(ambientOcclusion, true, BlockColors.createDefault());
        java.util.ArrayList<OwnedQuad> owned = new java.util.ArrayList<>();
        int originX = key.x() << 4;
        int originY = key.y() << 4;
        int originZ = key.z() << 4;
        for (int y = 0; y < SectionVoxelSnapshot.SECTION_SIZE; y++) {
            for (int z = 0; z < SectionVoxelSnapshot.SECTION_SIZE; z++) {
                for (int x = 0; x < SectionVoxelSnapshot.SECTION_SIZE; x++) {
                    BlockPos position = new BlockPos(originX + x, originY + y, originZ + z);
                    BlockState state = region.getBlockState(position);
                    if (state.isAir()) continue;
                    int voxelTypeId = Block.getId(state);
                    int sourceBlockIndex = SectionVoxelSnapshot.localBlockIndex(x, y, z);
                    int blockLightEmission = state.getLightEmission();
                    if (!state.getFluidState().isEmpty()) {
                        owned.addAll(decodeOwnedFluid(
                                key,
                                voxelTypeId,
                                sourceBlockIndex,
                                region,
                                position,
                                state,
                                models.fluidStateModels()));
                    }
                    if (state.getRenderShape() != RenderShape.MODEL) continue;
                    int capturedTint = blockTint.applyAsInt(position);
                    boolean forceOpaque = ModelBlockRenderer.forceOpaque(cutoutLeaves, state);
                    renderer.tesselateBlock(
                            (offsetX, offsetY, offsetZ, quad, instance) -> owned.add(decodeOwnedQuad(
                                    key, voxelTypeId, blockLightEmission, capturedTint,
                                    sourceBlockIndex, forceOpaque, offsetX, offsetY, offsetZ, quad, instance)),
                            x, y, z, region, position, state,
                            models.blockStateModels().get(state), state.getSeed(position));
                }
            }
        }
        SectionRenderTrace enriched = new SectionRenderTrace(
                SectionRenderTrace.FORMAT_VERSION,
                SectionRenderTrace.Source.VANILLA_COMPILED,
                key,
                -1L,
                owned.stream().map(OwnedQuad::trace).toList());
        SectionRenderTraceComparator.Result comparison = SectionRenderTraceComparator.compare(
                authoritative, enriched, SectionRenderTraceComparator.Policy.full());
        if (!comparison.matches()) {
            throw new IllegalStateException("owned vanilla emission diverged from SectionCompiler: "
                    + comparison.firstDifference());
        }
        SectionRenderTrace canonical = new SectionRenderTrace(
                SectionRenderTrace.FORMAT_VERSION,
                SectionRenderTrace.Source.VANILLA_COMPILED,
                key,
                -1L,
                canonicalQuads(owned)
        );
        return new OwnedTrace(authoritative, enriched, canonical, List.copyOf(owned));
    }

    /**
     * Converts Vanilla's raster-specific fluid back-face duplication into one two-sided surface.
     *
     * <p>{@code FluidRenderer.addFace} writes a second quad with reversed winding for every
     * double-sided fluid face. Vulkan RT disables triangle-facing culling for section instances
     * and flips the hit normal toward the incoming ray, so retaining both primitives would add
     * identical intersections and overdraw without adding visibility. The authoritative and
     * enriched traces above remain untouched; only the renderer-neutral canonical trace folds a
     * pair after proving that every position-bound attribute is the exact reverse of its front
     * face. A malformed or merely coincident pair is therefore never discarded.</p>
     */
    private static List<SectionRenderTrace.Quad> canonicalQuads(List<OwnedQuad> owned) {
        java.util.ArrayList<SectionRenderTrace.Quad> canonical = new java.util.ArrayList<>(owned.size());
        for (int index = 0; index < owned.size(); index++) {
            SectionRenderTrace.Quad front = canonicalQuad(owned.get(index));
            canonical.add(front);
            if (index + 1 >= owned.size()) {
                continue;
            }
            SectionRenderTrace.Quad back = canonicalQuad(owned.get(index + 1));
            if (isExactFluidBackFace(front, back)) {
                index++;
            }
        }
        return List.copyOf(canonical);
    }

    private static boolean isExactFluidBackFace(
            SectionRenderTrace.Quad front,
            SectionRenderTrace.Quad back
    ) {
        if (front.mediumAmount() <= 0 || back.mediumAmount() <= 0
                || front.layer() != back.layer()
                || front.voxelTypeId() != back.voxelTypeId()
                || front.textureId() != back.textureId()
                || front.materialFlags() != back.materialFlags()
                || front.sourceBlockIndex() != back.sourceBlockIndex()
                || front.tintIndex() != back.tintIndex()
                || front.mediumTypeId() != back.mediumTypeId()
                || front.mediumAmount() != back.mediumAmount()
                || front.fluidFlowX() != back.fluidFlowX()
                || front.fluidFlowZ() != back.fluidFlowZ()
                || front.fluidOverlay() != back.fluidOverlay()) {
            return false;
        }
        return reverseVertexEquals(front.positions(), back.positions(), 3)
                && reverseVertexEquals(front.uv0(), back.uv0(), 2)
                && reverseVertexEquals(front.colors(), back.colors(), 1)
                && reverseVertexEquals(front.lightmaps(), back.lightmaps(), 1)
                && reverseVertexEquals(front.shadeFactors(), back.shadeFactors(), 1)
                && reverseVertexEquals(front.fluidHeights(), back.fluidHeights(), 1);
    }

    /** Vanilla emits a back face as [v0, v3, v2, v1], retaining v0 as the cyclic anchor. */
    private static boolean reverseVertexEquals(int[] front, int[] back, int stride) {
        if (front.length != back.length || front.length != 4 * stride) {
            return false;
        }
        int[] reverseOrder = {0, 3, 2, 1};
        for (int vertex = 0; vertex < 4; vertex++) {
            int sourceOffset = reverseOrder[vertex] * stride;
            int targetOffset = vertex * stride;
            for (int component = 0; component < stride; component++) {
                if (front[sourceOffset + component] != back[targetOffset + component]) {
                    return false;
                }
            }
        }
        return true;
    }

    private static OwnedQuad decodeOwnedQuad(
            SectionKey key,
            int voxelTypeId,
            int blockLightEmission,
            int capturedTint,
            int sourceBlockIndex,
            boolean forceOpaque,
            float x,
            float y,
            float z,
            net.minecraft.client.resources.model.geometry.BakedQuad quad,
            QuadInstance instance
    ) {
        net.minecraft.client.renderer.chunk.ChunkSectionLayer layer = forceOpaque
                ? net.minecraft.client.renderer.chunk.ChunkSectionLayer.SOLID
                : quad.materialInfo().layer();
        try (ByteBufferBuilder backing = new ByteBufferBuilder(layer.bufferSize())) {
            BufferBuilder builder = new BufferBuilder(backing, PrimitiveTopology.QUADS, layer.vertexFormat());
            builder.putBlockBakedQuad(x, y, z, quad, instance);
            try (MeshData mesh = builder.buildOrThrow()) {
                SectionRenderTrace decoded = VanillaCompiledSectionTraceCapture.capture(key, Map.of(layer, mesh));
                if (decoded.quads().size() != 1) {
                    throw new IllegalStateException("one vanilla BakedQuad must decode to one trace quad");
                }
                SectionRenderTrace.Quad raw = decoded.quads().getFirst();
                int tintIndex = quad.materialInfo().tintIndex();
                int albedoTintArgb = quad.materialInfo().isTinted()
                        ? opaqueArgb(capturedTint)
                        : 0xffff_ffff;
                int[] canonicalColors = new int[]{
                        instance.getColor(0), instance.getColor(1),
                        instance.getColor(2), instance.getColor(3)
                };
                SectionRenderTrace.Quad enriched = new SectionRenderTrace.Quad(
                        raw.layer(), voxelTypeId, SectionRenderTrace.UNKNOWN, quad.materialInfo().flags(),
                        raw.positions(), raw.normalOct16(), raw.uv0(), raw.colors(), raw.lightmaps(),
                        sourceBlockIndex, faceDirection(quad.direction()),
                        tintIndex, SectionTraceSemantics.exactShadeFactors(canonicalColors, albedoTintArgb),
                        SectionRenderTrace.UNKNOWN, 0,
                        SectionRenderTrace.UNKNOWN, SectionRenderTrace.UNKNOWN, SectionRenderTrace.UNKNOWN,
                        SectionTraceSemantics.unknownValues(4));
                return new OwnedQuad(
                        enriched,
                        quad.materialInfo().sprite(),
                        Math.max(blockLightEmission, quad.materialInfo().lightEmission()),
                        albedoTintArgb,
                        localSpriteUv16(quad, quad.materialInfo().sprite()),
                        canonicalColors);
            }
        }
    }

    private static List<OwnedQuad> decodeOwnedFluid(
            SectionKey key,
            int voxelTypeId,
            int sourceBlockIndex,
            HeadlessRenderSectionRegion region,
            BlockPos position,
            BlockState state,
            net.minecraft.client.renderer.block.FluidStateModelSet fluidModels
    ) {
        FluidModel model = fluidModels.get(state.getFluidState());
        java.util.EnumMap<net.minecraft.client.renderer.chunk.ChunkSectionLayer, ByteBufferBuilder> backing =
                new java.util.EnumMap<>(net.minecraft.client.renderer.chunk.ChunkSectionLayer.class);
        java.util.EnumMap<net.minecraft.client.renderer.chunk.ChunkSectionLayer, BufferBuilder> builders =
                new java.util.EnumMap<>(net.minecraft.client.renderer.chunk.ChunkSectionLayer.class);
        try {
            new FluidRenderer(fluidModels).tesselate(region, position, layer -> builders.computeIfAbsent(layer, ignored -> {
                ByteBufferBuilder buffer = new ByteBufferBuilder(layer.bufferSize());
                backing.put(layer, buffer);
                return new BufferBuilder(buffer, PrimitiveTopology.QUADS, layer.vertexFormat());
            }), state, state.getFluidState());
            java.util.ArrayList<OwnedQuad> result = new java.util.ArrayList<>();
            for (Map.Entry<net.minecraft.client.renderer.chunk.ChunkSectionLayer, BufferBuilder> entry : builders.entrySet()) {
                try (MeshData mesh = entry.getValue().buildOrThrow()) {
                    SectionRenderTrace trace = VanillaCompiledSectionTraceCapture.capture(key, Map.of(entry.getKey(), mesh));
                    for (SectionRenderTrace.Quad raw : trace.quads()) {
                        net.minecraft.client.renderer.texture.TextureAtlasSprite sprite = resolveFluidSprite(raw, model);
                        int tintArgb = model.tintSource() == null
                                ? 0xffff_ffff
                                : opaqueArgb(model.tintSource().colorInWorld(state, region, position));
                        FluidState fluidState = state.getFluidState();
                        net.minecraft.world.phys.Vec3 flow = fluidState.getFlow(region, position);
                        int[] canonicalColors = allBlack(raw.colors())
                                ? SectionTraceSemantics.unknownValues(4)
                                : canonicalArgbColors(raw.colors());
                        int faceDirection = SectionTraceSemantics.faceDirection(raw.positions());
                        int overlay = model.overlayMaterial() != null
                                && sprite == model.overlayMaterial().sprite() ? 1 : 0;
                        SectionRenderTrace.Quad enriched = new SectionRenderTrace.Quad(
                                raw.layer(), voxelTypeId, SectionRenderTrace.UNKNOWN,
                                raw.layer() == RtTextureCatalog.RENDER_LAYER_TRANSLUCENT ? 1 : 0,
                                raw.positions(), raw.normalOct16(), raw.uv0(), raw.colors(), raw.lightmaps(),
                                sourceBlockIndex, faceDirection,
                                SectionRenderTrace.UNKNOWN,
                                SectionTraceSemantics.exactShadeFactors(canonicalColors, tintArgb),
                                ChunkSectionExtractor.mediumTypeFamilyId(fluidState.getType()),
                                fluidState.getAmount(),
                                ChunkSectionExtractor.quantizeFluidFlow(flow == null ? 0.0D : flow.x),
                                ChunkSectionExtractor.quantizeFluidFlow(flow == null ? 0.0D : flow.z),
                                overlay,
                                SectionTraceSemantics.fluidHeights(raw.positions(), sourceBlockIndex));
                        result.add(new OwnedQuad(
                                enriched,
                                sprite,
                                state.getLightEmission(),
                                tintArgb,
                                localSpriteUv16(raw.uv0(), sprite),
                                canonicalColors
                        ));
                    }
                }
            }
            return List.copyOf(result);
        } finally {
            backing.values().forEach(ByteBufferBuilder::close);
        }
    }

    private static net.minecraft.client.renderer.texture.TextureAtlasSprite resolveFluidSprite(
            SectionRenderTrace.Quad quad,
            FluidModel model
    ) {
        java.util.ArrayList<net.minecraft.client.renderer.texture.TextureAtlasSprite> candidates = new java.util.ArrayList<>();
        candidates.add(model.stillMaterial().sprite());
        candidates.add(model.flowingMaterial().sprite());
        if (model.overlayMaterial() != null) {
            candidates.add(model.overlayMaterial().sprite());
        }
        int[] uv = quad.uv0();
        for (net.minecraft.client.renderer.texture.TextureAtlasSprite candidate : candidates) {
            boolean contains = true;
            for (int vertex = 0; vertex < 4; vertex++) {
                double u = uv[vertex * 2] / 65535.0;
                double v = uv[vertex * 2 + 1] / 65535.0;
                contains &= u >= candidate.getU0() - 2.0 / 65535.0
                        && u <= candidate.getU1() + 2.0 / 65535.0
                        && v >= candidate.getV0() - 2.0 / 65535.0
                        && v <= candidate.getV1() + 2.0 / 65535.0;
            }
            if (contains) {
                return candidate;
            }
        }
        throw new IllegalStateException("fluid quad UV does not belong to a vanilla fluid sprite");
    }

    private static SectionRenderTrace.Quad canonicalQuad(OwnedQuad owned) {
        SectionRenderTrace.Quad raw = owned.trace();
        return new SectionRenderTrace.Quad(
                raw.layer(), raw.voxelTypeId(), SectionRenderTrace.UNKNOWN, raw.materialFlags(),
                raw.positions(), raw.normalOct16(), owned.canonicalUv0(),
                owned.canonicalVertexColors(), raw.lightmaps(), raw.sourceBlockIndex(), raw.faceDirection(),
                raw.tintIndex(), raw.shadeFactors(), raw.mediumTypeId(), raw.mediumAmount(),
                raw.fluidFlowX(), raw.fluidFlowZ(), raw.fluidOverlay(), raw.fluidHeights()
        );
    }

    private static int[] canonicalArgbColors(int[] rawAbgr) {
        int[] argb = new int[rawAbgr.length];
        for (int index = 0; index < rawAbgr.length; index++) {
            int color = rawAbgr[index];
            argb[index] = color & 0xff00_ff00
                    | (color & 0x00ff_0000) >>> 16
                    | (color & 0x0000_00ff) << 16;
        }
        return argb;
    }

    /** Fluid vertex formats in the target jar may expose a zero-filled color slot. */
    private static boolean allBlack(int[] values) {
        for (int value : values) {
            if ((value & 0x00ff_ffff) != 0) {
                return false;
            }
        }
        return true;
    }

    private static int faceDirection(net.minecraft.core.Direction direction) {
        int stepX = direction.getStepX();
        int stepY = direction.getStepY();
        int stepZ = direction.getStepZ();
        for (top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection candidate
                : top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection.values()) {
            if (candidate.stepX() == stepX && candidate.stepY() == stepY && candidate.stepZ() == stepZ) {
                return candidate.ordinal();
            }
        }
        throw new IllegalArgumentException("unsupported vanilla face direction: " + direction);
    }

    private static int[] localSpriteUv16(
            int[] atlasUv16,
            net.minecraft.client.renderer.texture.TextureAtlasSprite sprite
    ) {
        double u0 = sprite.getU0();
        double u1 = sprite.getU1();
        double v0 = sprite.getV0();
        double v1 = sprite.getV1();
        double extentU = u1 - u0;
        double extentV = v1 - v0;
        if (!(extentU > 0.0) || !(extentV > 0.0)) {
            throw new IllegalArgumentException("sprite has an invalid atlas extent: " + sprite);
        }
        int[] local = new int[atlasUv16.length];
        for (int vertex = 0; vertex < 4; vertex++) {
            double atlasU = atlasUv16[vertex * 2] / 65535.0;
            double atlasV = atlasUv16[vertex * 2 + 1] / 65535.0;
            local[vertex * 2] = quantizeUv16((atlasU - u0) / extentU);
            local[vertex * 2 + 1] = quantizeUv16((atlasV - v0) / extentV);
        }
        return local;
    }

    private static int[] localSpriteUv16(
            net.minecraft.client.resources.model.geometry.BakedQuad quad,
            net.minecraft.client.renderer.texture.TextureAtlasSprite sprite
    ) {
        double u0 = sprite.getU0();
        double u1 = sprite.getU1();
        double v0 = sprite.getV0();
        double v1 = sprite.getV1();
        double extentU = u1 - u0;
        double extentV = v1 - v0;
        if (!(extentU > 0.0) || !(extentV > 0.0)) {
            throw new IllegalArgumentException("sprite has an invalid atlas extent: " + sprite);
        }
        int[] local = new int[8];
        for (int vertex = 0; vertex < 4; vertex++) {
            long packed = quad.packedUV(vertex);
            double atlasU = Float.intBitsToFloat((int) (packed >>> 32));
            double atlasV = Float.intBitsToFloat((int) packed);
            local[vertex * 2] = quantizeUv16((atlasU - u0) / extentU);
            local[vertex * 2 + 1] = quantizeUv16((atlasV - v0) / extentV);
        }
        return local;
    }

    private static int quantizeUv16(double value) {
        if (!Double.isFinite(value)) {
            return SectionRenderTrace.UNKNOWN;
        }
        return (int) Math.round(Math.max(0.0, Math.min(1.0, value)) * 65535.0);
    }

    record OwnedTrace(
            SectionRenderTrace authoritative,
            SectionRenderTrace enriched,
            SectionRenderTrace canonical,
            List<OwnedQuad> quads
    ) {
    }

    record OwnedQuad(
            SectionRenderTrace.Quad trace,
            net.minecraft.client.renderer.texture.TextureAtlasSprite sprite,
            int lightEmission,
            int albedoTintArgb,
            int[] canonicalUv0,
            int[] canonicalVertexColors
    ) {
        OwnedQuad {
            canonicalUv0 = canonicalUv0.clone();
            canonicalVertexColors = canonicalVertexColors.clone();
        }

        @Override
        public int[] canonicalUv0() {
            return canonicalUv0.clone();
        }

        @Override
        public int[] canonicalVertexColors() {
            return canonicalVertexColors.clone();
        }
    }

    static RtGBufferSnapshot rasterizeOwnedBlocks(
            OwnedTrace owned,
            HeadlessVanillaSemanticRasterizer.Camera camera,
            int width,
            int height,
            long frameSequence,
            int cameraMediumId,
            int fixedAnimationFrame
    ) {
        Objects.requireNonNull(owned, "owned");
        java.util.ArrayList<HeadlessVanillaSemanticRasterizer.QuadSemantic> semantics = new java.util.ArrayList<>(
                owned.quads().size());
        for (OwnedQuad quad : owned.quads()) {
            int[] rgbaColors = new int[4];
            java.util.Arrays.fill(rgbaColors, argbToRgba8(quad.albedoTintArgb()));
            semantics.add(new HeadlessVanillaSemanticRasterizer.QuadSemantic(
                    quad.trace().voxelTypeId(),
                    quad.trace().layer(),
                    quad.trace().uv0(),
                    rgbaColors,
                    quad.trace().lightmaps(),
                    atlasSampler(quad.sprite(), fixedAnimationFrame),
                    alphaCutoff(quad.trace().layer()),
                    grayscaleRgba8(quad.lightEmission())
            ));
        }
        return HeadlessVanillaSemanticRasterizer.rasterize(
                owned.enriched(), semantics, camera, width, height, frameSequence, cameraMediumId);
    }

    static ForwardColorSnapshot rasterizeForwardColor(
            OwnedTrace owned,
            HeadlessVanillaSemanticRasterizer.Camera camera,
            int width,
            int height,
            long frameSequence,
            int fixedAnimationFrame,
            int clearRgba8
    ) {
        return rasterizeForwardColor(
                owned, camera, width, height, frameSequence, fixedAnimationFrame, clearRgba8, null);
    }

    static ForwardColorSnapshot rasterizeForwardColor(
            OwnedTrace owned,
            HeadlessVanillaSemanticRasterizer.Camera camera,
            int width,
            int height,
            long frameSequence,
            int fixedAnimationFrame,
            int clearRgba8,
            HeadlessVanillaSemanticRasterizer.ForwardShading shading
    ) {
        Objects.requireNonNull(owned, "owned");
        java.util.ArrayList<HeadlessVanillaSemanticRasterizer.QuadSemantic> semantics = new java.util.ArrayList<>(
                owned.quads().size());
        for (OwnedQuad quad : owned.quads()) {
            int[] finalColors = quad.canonicalVertexColors();
            for (int vertex = 0; vertex < finalColors.length; vertex++) {
                finalColors[vertex] = argbToRgba8(finalColors[vertex]);
            }
            semantics.add(new HeadlessVanillaSemanticRasterizer.QuadSemantic(
                    quad.trace().voxelTypeId(),
                    quad.trace().layer(),
                    quad.trace().uv0(),
                    finalColors,
                    quad.trace().lightmaps(),
                    atlasSampler(quad.sprite(), fixedAnimationFrame),
                    alphaCutoff(quad.trace().layer()),
                    grayscaleRgba8(quad.lightEmission())
            ));
        }
        return HeadlessVanillaSemanticRasterizer.rasterizeForwardColor(
                owned.enriched(), semantics, camera, width, height, frameSequence, clearRgba8, shading);
    }

    private static HeadlessVanillaSemanticRasterizer.TextureSampler atlasSampler(
            net.minecraft.client.renderer.texture.TextureAtlasSprite sprite,
            int fixedAnimationFrame
    ) {
        double u0 = sprite.getU0();
        double u1 = sprite.getU1();
        double v0 = sprite.getV0();
        double v1 = sprite.getV1();
        if (!(u1 > u0) || !(v1 > v0)) {
            throw new IllegalArgumentException("sprite has an invalid atlas extent: " + sprite);
        }
        if (fixedAnimationFrame < 0) {
            throw new IllegalArgumentException("fixed animation frame must not be negative");
        }
        com.mojang.blaze3d.platform.NativeImage image = originalImage(sprite.contents());
        int frameColumns = image.getWidth() / sprite.contents().width();
        int frameRows = image.getHeight() / sprite.contents().height();
        int frameCount = Math.multiplyExact(frameColumns, frameRows);
        int physicalFrame = fixedAnimationFrame % frameCount;
        int frameX = physicalFrame % frameColumns;
        int frameY = physicalFrame / frameColumns;
        return (atlasU, atlasV) -> {
            double localU = Math.max(0.0, Math.min(0.99999994, (atlasU - u0) / (u1 - u0)));
            double localV = Math.max(0.0, Math.min(0.99999994, (atlasV - v0) / (v1 - v0)));
            int x = Math.min(sprite.contents().width() - 1, (int) Math.floor(localU * sprite.contents().width()));
            int y = Math.min(sprite.contents().height() - 1, (int) Math.floor(localV * sprite.contents().height()));
            return argbToRgba8(image.getPixel(
                    frameX * sprite.contents().width() + x,
                    frameY * sprite.contents().height() + y));
        };
    }

    private static int alphaCutoff(int layer) {
        return switch (layer) {
            case 0 -> 0;
            case 1 -> 128;
            case 2 -> 26;
            default -> throw new IllegalArgumentException("unknown vanilla chunk layer " + layer);
        };
    }

    private static com.mojang.blaze3d.platform.NativeImage originalImage(
            net.minecraft.client.renderer.texture.SpriteContents contents
    ) {
        try {
            Field imageField = net.minecraft.client.renderer.texture.SpriteContents.class.getDeclaredField("originalImage");
            imageField.setAccessible(true);
            return (com.mojang.blaze3d.platform.NativeImage) imageField.get(contents);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("cannot read target-Jar sprite pixels", failure);
        }
    }

    private static int opaqueArgb(int color) {
        if (color == SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR) {
            throw new IllegalArgumentException("tinted vanilla quad has no captured tint value");
        }
        return (color & 0x00ff_ffff) | 0xff00_0000;
    }

    private static int argbToRgba8(int argb) {
        int red = (argb >>> 16) & 0xff;
        int green = (argb >>> 8) & 0xff;
        int blue = argb & 0xff;
        int alpha = (argb >>> 24) & 0xff;
        return red | (green << 8) | (blue << 16) | (alpha << 24);
    }

    private static int grayscaleRgba8(int lightEmission) {
        int value = Math.max(0, Math.min(15, lightEmission)) * 17;
        return value | (value << 8) | (value << 16) | 0xff000000;
    }

    @FunctionalInterface
    interface BrightnessQuery {
        int brightness(LightLayer layer, BlockPos position);
    }

    private static Map<BlockPos, BlockState> snapshotStates(SectionVoxelSnapshot snapshot) {
        SectionKey key = snapshot.key();
        SectionBoundarySnapshot boundary = snapshot.capturedBoundary();
        java.util.HashMap<BlockPos, BlockState> states = new java.util.HashMap<>();
        int originX = key.x() << 4;
        int originY = key.y() << 4;
        int originZ = key.z() << 4;
        for (int y = -1; y <= SectionVoxelSnapshot.SECTION_SIZE; y++) {
            for (int z = -1; z <= SectionVoxelSnapshot.SECTION_SIZE; z++) {
                for (int x = -1; x <= SectionVoxelSnapshot.SECTION_SIZE; x++) {
                    int stateId;
                    if (insideSection(x, y, z)) {
                        stateId = snapshot.voxelTypeIdAt(x, y, z);
                    } else if (boundary != null && SectionBoundarySnapshot.containsGeometryCoordinate(x, y, z)) {
                        stateId = boundary.voxelTypeIdAt(x, y, z);
                    } else {
                        continue;
                    }
                    BlockState state = net.minecraft.world.level.block.Block.stateById(stateId);
                    if (state == null) {
                        throw new IllegalArgumentException("snapshot contains an unknown vanilla BlockState ID "
                                + stateId + " at section=" + key + " local=(" + x + ',' + y + ',' + z + ')');
                    }
                    states.put(new BlockPos(originX + x, originY + y, originZ + z), state);
                }
            }
        }
        return Map.copyOf(states);
    }

    private static int snapshotBrightness(SectionVoxelSnapshot snapshot, LightLayer layer, BlockPos position) {
        int packed = snapshotPackedLight(snapshot, position);
        return layer == LightLayer.SKY ? (packed >>> 4) & 0xF : packed & 0xF;
    }

    private static int snapshotTintLayerZero(SectionVoxelSnapshot snapshot, BlockPos position) {
        int x = position.getX() - (snapshot.key().x() << 4);
        int y = position.getY() - (snapshot.key().y() << 4);
        int z = position.getZ() - (snapshot.key().z() << 4);
        return insideSection(x, y, z)
                ? snapshot.blockTintLayerColorAt(x, y, z, 0)
                : SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR;
    }

    private static int snapshotPackedLight(SectionVoxelSnapshot snapshot, BlockPos position) {
        int x = position.getX() - (snapshot.key().x() << 4);
        int y = position.getY() - (snapshot.key().y() << 4);
        int z = position.getZ() - (snapshot.key().z() << 4);
        if (insideSection(x, y, z)) {
            return SectionVoxelSnapshot.packedLight(snapshot.mapColorAt(x, y, z));
        }
        SectionBoundarySnapshot boundary = snapshot.capturedBoundary();
        if (boundary != null && SectionBoundarySnapshot.containsLightCoordinate(x, y, z)) {
            return SectionVoxelSnapshot.packedLight(boundary.packedMapColorAt(x, y, z));
        }
        return 0;
    }

    private static boolean insideSection(int x, int y, int z) {
        return x >= 0 && x < SectionVoxelSnapshot.SECTION_SIZE
                && y >= 0 && y < SectionVoxelSnapshot.SECTION_SIZE
                && z >= 0 && z < SectionVoxelSnapshot.SECTION_SIZE;
    }

    /**
     * RenderSectionRegion's concrete constructor only copies ClientLevel state;
     * SectionCompiler itself uses its virtual BlockAndTintGetter methods. Bypass
     * that unrelated client allocation and override every world query instead.
     */
    private static final class HeadlessRenderSectionRegion extends RenderSectionRegion {
        private static final Unsafe UNSAFE = findUnsafe();

        private Map<Long, BlockState> blocks;
        private BrightnessQuery brightness;
        private ToIntFunction<BlockPos> blockTint;

        private HeadlessRenderSectionRegion() {
            super(null, 0, 0, 0, null);
        }

        private static HeadlessRenderSectionRegion create(
                SectionKey key,
                Map<BlockPos, BlockState> source,
                BrightnessQuery brightness,
                ToIntFunction<BlockPos> blockTint
        ) {
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(brightness, "brightness");
            Objects.requireNonNull(blockTint, "blockTint");
            try {
                HeadlessRenderSectionRegion result = (HeadlessRenderSectionRegion) UNSAFE.allocateInstance(HeadlessRenderSectionRegion.class);
                HashMap<Long, BlockState> blocks = new HashMap<>(source.size());
                source.forEach((position, state) -> {
                    Objects.requireNonNull(position, "block position");
                    Objects.requireNonNull(state, "block state");
                    blocks.put(position.asLong(), state);
                });
                result.blocks = Map.copyOf(blocks);
                result.brightness = brightness;
                result.blockTint = blockTint;
                return result;
            } catch (InstantiationException failure) {
                throw new IllegalStateException("Cannot construct headless RenderSectionRegion", failure);
            }
        }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            return this.blocks.getOrDefault(pos.asLong(), Blocks.AIR.defaultBlockState());
        }

        @Override
        public FluidState getFluidState(BlockPos pos) {
            return this.getBlockState(pos).getFluidState();
        }

        @Override
        public int getBrightness(LightLayer layer, BlockPos pos) {
            int value = this.brightness.brightness(layer, pos);
            validateLight(value, "brightness");
            return value;
        }

        @Override
        public CardinalLighting cardinalLighting() {
            return CardinalLighting.DEFAULT;
        }

        @Override
        public LevelLightEngine getLightEngine() {
            return LevelLightEngine.EMPTY;
        }

        @Override
        public BlockEntity getBlockEntity(BlockPos pos) {
            return null;
        }

        @Override
        public int getBlockTint(BlockPos pos, ColorResolver colorResolver) {
            int tint = this.blockTint.applyAsInt(pos);
            /*
             * SectionVoxelSnapshot intentionally stores tint as renderer-neutral RGB24. Vanilla's
             * BlockTintSource contract is ARGB32 and QuadInstance.multiplyColor multiplies alpha as
             * well as RGB; replaying RGB24 verbatim would therefore fabricate fully transparent
             * vertices in the Oracle. Restore the implicit opaque alpha only at this host boundary.
             */
            return tint == SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR
                    ? tint
                    : tint | 0xff00_0000;
        }

        @Override
        public int getMinY() {
            return 0;
        }

        @Override
        public int getHeight() {
            return 256;
        }

        private static void validateLight(int value, String name) {
            if (value < 0 || value > 15) {
                throw new IllegalArgumentException(name + " must be in [0, 15]");
            }
        }

        private static Unsafe findUnsafe() {
            try {
                Field field = Unsafe.class.getDeclaredField("theUnsafe");
                field.setAccessible(true);
                return (Unsafe) field.get(null);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Headless SectionCompiler fixture requires Unsafe", failure);
            }
        }
    }
}

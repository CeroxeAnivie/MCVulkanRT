package top.ceroxe.mcvulkanrt.integration.asset;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.dispatch.SingleVariant;
import net.minecraft.client.renderer.block.dispatch.WeightedVariants;
import net.minecraft.client.renderer.block.dispatch.multipart.MultiPartModel;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.RandomSource;
import net.minecraft.util.random.Weighted;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3fc;
import top.ceroxe.mcvulkanrt.mixin.MultiPartModelAccessor;
import top.ceroxe.mcvulkanrt.mixin.SingleVariantAccessor;
import top.ceroxe.mcvulkanrt.mixin.SpriteContentsAccessor;
import top.ceroxe.mcvulkanrt.mixin.WeightedVariantsAccessor;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.TextureAsset;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Reload-thread freezer. Every Minecraft-owned value is copied before this method returns. */
final class RtAssetResourceCatalogBuilder {
    private final ModelManager modelManager;
    private final IdentityHashMap<BlockStateModel, RtResolvedModel> models = new IdentityHashMap<>();
    private final IdentityHashMap<BlockStateModel, Boolean> visiting = new IdentityHashMap<>();
    private final IdentityHashMap<BlockStateModelPart, Integer> partIds = new IdentityHashMap<>();
    private final ArrayList<RtResolvedPart> parts = new ArrayList<>();
    private final IdentityHashMap<TextureAtlasSprite, FrozenTexture> texturesBySprite =
            new IdentityHashMap<>();
    private final ArrayList<TextureAsset> textures = new ArrayList<>();
    private final Map<MaterialKey, MaterialAsset> materialsByKey = new HashMap<>();
    private final ArrayList<MaterialAsset> materials = new ArrayList<>();
    private final ArrayList<BlockStateModelPart> multipartScratch = new ArrayList<>();
    private long retainedPixelBytes;

    private RtAssetResourceCatalogBuilder(ModelManager modelManager) {
        this.modelManager = Objects.requireNonNull(modelManager, "modelManager");
    }

    static RtAssetResourceGeneration build(ModelManager modelManager, long generation) {
        if (generation <= 0L) throw new IllegalArgumentException("generation must be positive");
        long started = System.nanoTime();
        RtAssetResourceCatalogBuilder builder = new RtAssetResourceCatalogBuilder(modelManager);
        return builder.buildGeneration(generation, started);
    }

    private RtAssetResourceGeneration buildGeneration(long generation, long started) {
        int maximumStateId = 0;
        for (Block block : BuiltInRegistries.BLOCK) {
            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                maximumStateId = Math.max(maximumStateId, Block.getId(state));
            }
        }
        RtResolvedModel[] stateModels = new RtResolvedModel[Math.addExact(maximumStateId, 1)];
        BlockState[] blockStates = new BlockState[stateModels.length];
        int[][] tintIndices = new int[stateModels.length][];
        TintIndexCollector tintCollector = new TintIndexCollector();
        for (Block block : BuiltInRegistries.BLOCK) {
            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                int stateId = Block.getId(state);
                if (stateId < 0 || stateId >= stateModels.length || stateModels[stateId] != null) {
                    throw new IllegalStateException("block state registry IDs are invalid or duplicated");
                }
                blockStates[stateId] = state;
                stateModels[stateId] = freezeModel(modelManager.getBlockStateModelSet().get(state));
                tintCollector.reset();
                stateModels[stateId].collectAllParts(tintCollector);
                tintIndices[stateId] = tintCollector.snapshot();
            }
        }
        for (int stateId = 0; stateId < stateModels.length; stateId++) {
            if (stateModels[stateId] == null || blockStates[stateId] == null) {
                throw new IllegalStateException("block state registry contains an ID hole at " + stateId);
            }
        }
        long elapsed = Math.max(0L, System.nanoTime() - started);
        return new RtAssetResourceGeneration(
                generation, stateModels, blockStates,
                parts.toArray(RtResolvedPart[]::new),
                tintIndices,
                textures.toArray(TextureAsset[]::new),
                materials.toArray(MaterialAsset[]::new),
                retainedPixelBytes, elapsed
        );
    }

    private RtResolvedModel freezeModel(BlockStateModel model) {
        RtResolvedModel existing = models.get(model);
        if (existing != null) return existing;
        if (visiting.put(model, Boolean.TRUE) != null) {
            throw new IllegalStateException("baked block model graph contains a cycle");
        }
        try {
            RtResolvedModel frozen;
            if (model instanceof SingleVariant) {
                BlockStateModelPart part = ((SingleVariantAccessor) model).mcvulkanrt$model();
                frozen = new RtResolvedSingleModel(freezePart(part));
            } else if (model instanceof WeightedVariants) {
                List<Weighted<BlockStateModel>> entries =
                        ((WeightedVariantsAccessor) model).mcvulkanrt$list().unwrap();
                RtResolvedModel[] children = new RtResolvedModel[entries.size()];
                int[] weights = new int[entries.size()];
                for (int index = 0; index < entries.size(); index++) {
                    Weighted<BlockStateModel> entry = entries.get(index);
                    children[index] = freezeModel(entry.value());
                    weights[index] = entry.weight();
                }
                frozen = new RtResolvedWeightedModel(children, weights);
            } else if (model instanceof MultiPartModel) {
                MultiPartModelAccessor accessor = (MultiPartModelAccessor) model;
                List<BlockStateModel> selected = accessor.mcvulkanrt$models();
                if (selected == null) {
                    multipartScratch.clear();
                    model.collectParts(RandomSource.create(0L), multipartScratch);
                    selected = accessor.mcvulkanrt$models();
                }
                if (selected == null) throw new IllegalStateException("multipart model did not select its state subset");
                RtResolvedModel[] children = new RtResolvedModel[selected.size()];
                for (int index = 0; index < selected.size(); index++) {
                    children[index] = freezeModel(selected.get(index));
                }
                frozen = new RtResolvedMultipartModel(children);
            } else {
                throw new IllegalStateException("unsupported baked model implementation: " + model.getClass().getName());
            }
            models.put(model, frozen);
            return frozen;
        } finally {
            visiting.remove(model);
        }
    }

    private int freezePart(BlockStateModelPart part) {
        Integer existing = partIds.get(part);
        if (existing != null) return existing;
        int partId = parts.size();
        partIds.put(part, partId);
        RtResolvedQuad[][] buckets = new RtResolvedQuad[RtResolvedPart.UNCULLED_BUCKET + 1][];
        for (Direction direction : Direction.values()) {
            buckets[direction.ordinal()] = freezeQuads(part.getQuads(direction));
        }
        buckets[RtResolvedPart.UNCULLED_BUCKET] = freezeQuads(part.getQuads(null));
        parts.add(new RtResolvedPart(buckets, part.useAmbientOcclusion()));
        return partId;
    }

    private RtResolvedQuad[] freezeQuads(List<BakedQuad> source) {
        RtResolvedQuad[] result = new RtResolvedQuad[source.size()];
        for (int index = 0; index < source.size(); index++) result[index] = freezeQuad(source.get(index));
        return result;
    }

    private RtResolvedQuad freezeQuad(BakedQuad quad) {
        BakedQuad.MaterialInfo info = quad.materialInfo();
        FrozenTexture texture = freezeTexture(info.sprite());
        MaterialAsset material = freezeMaterial(texture, info.layer(), info.lightEmission());
        float[] positions = new float[12];
        float[] uvs = new float[8];
        float width = info.sprite().getU1() - info.sprite().getU0();
        float height = info.sprite().getV1() - info.sprite().getV0();
        if (!(width > 0.0F) || !(height > 0.0F)) {
            throw new IllegalStateException("baked quad references a zero-area sprite");
        }
        for (int vertex = 0; vertex < 4; vertex++) {
            Vector3fc position = quad.position(vertex);
            int positionBase = vertex * 3;
            positions[positionBase] = position.x();
            positions[positionBase + 1] = position.y();
            positions[positionBase + 2] = position.z();
            int uvBase = vertex * 2;
            uvs[uvBase] = (UVPair.unpackU(quad.packedUV(vertex)) - info.sprite().getU0()) / width;
            uvs[uvBase + 1] = (UVPair.unpackV(quad.packedUV(vertex)) - info.sprite().getV0()) / height;
        }
        return new RtResolvedQuad(
                positions, uvs, material.id(), info.tintIndex(), quad.direction().ordinal(),
                info.shade(), info.lightEmission(), texture.animated
        );
    }

    private FrozenTexture freezeTexture(TextureAtlasSprite sprite) {
        FrozenTexture existing = texturesBySprite.get(sprite);
        if (existing != null) return existing;
        SpriteContents contents = sprite.contents();
        NativeImage image = ((SpriteContentsAccessor) (Object) contents).mcvulkanrt$originalImage();
        int width = contents.width();
        int height = contents.height();
        byte[] rgba8 = new byte[Math.multiplyExact(Math.multiplyExact(width, height), 4)];
        int cursor = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int argb = image.getPixel(x, y);
                rgba8[cursor++] = (byte) (argb >>> 16);
                rgba8[cursor++] = (byte) (argb >>> 8);
                rgba8[cursor++] = (byte) argb;
                rgba8[cursor++] = (byte) (argb >>> 24);
            }
        }
        String logicalKey = sprite.atlasLocation() + "\u0000" + contents.name();
        long textureId = RtStableAssetIdLedger.texture(logicalKey);
        TextureAsset asset = TextureAsset.builder(textureId, width, height)
                .addressModes(TextureAsset.AddressMode.CLAMP_TO_EDGE, TextureAsset.AddressMode.CLAMP_TO_EDGE)
                .filter(TextureAsset.Filter.NEAREST)
                .pixelsRgba8(rgba8)
                .build();
        retainedPixelBytes = Math.addExact(retainedPixelBytes, rgba8.length);
        FrozenTexture frozen = new FrozenTexture(asset, logicalKey, contents.isAnimated());
        texturesBySprite.put(sprite, frozen);
        textures.add(asset);
        return frozen;
    }

    private MaterialAsset freezeMaterial(FrozenTexture texture, ChunkSectionLayer layer, int emission) {
        MaterialKey key = new MaterialKey(texture.asset.id(), layer, emission);
        MaterialAsset existing = materialsByKey.get(key);
        if (existing != null) return existing;
        String logicalKey = texture.logicalKey + '\u0000' + layer.label() + '\u0000' + emission;
        MaterialAsset.Builder builder = MaterialAsset.builder(RtStableAssetIdLedger.material(logicalKey))
                .baseColorTexture(texture.asset);
        switch (layer) {
            case SOLID -> builder.blendMode(MaterialAsset.BlendMode.OPAQUE);
            case CUTOUT -> builder.blendMode(MaterialAsset.BlendMode.MASKED).alphaCutoff(0.5F);
            case TRANSLUCENT -> builder.blendMode(MaterialAsset.BlendMode.TRANSLUCENT)
                    .transmission(1.0F).indexOfRefraction(1.5F);
        }
        if (emission > 0) builder.emissive(texture.asset, 0xffff_ffff, emission / 15.0F);
        MaterialAsset material = builder.build();
        materialsByKey.put(key, material);
        materials.add(material);
        return material;
    }

    private record FrozenTexture(TextureAsset asset, String logicalKey, boolean animated) {
    }

    private record MaterialKey(long textureId, ChunkSectionLayer layer, int emission) {
    }

    private final class TintIndexCollector implements RtPartCollector {
        private final int[] values = new int[RtAssetResourceGeneration.MAX_TINTS_PER_BLOCK];
        private int size;

        void reset() {
            size = 0;
        }

        @Override
        public void accept(int partId) {
            RtResolvedPart part = parts.get(partId);
            for (int bucket = 0; bucket <= RtResolvedPart.UNCULLED_BUCKET; bucket++) {
                for (RtResolvedQuad quad : part.rawQuads(bucket)) add(quad.tintIndex());
            }
        }

        int[] snapshot() {
            int[] copy = java.util.Arrays.copyOf(values, size);
            java.util.Arrays.sort(copy);
            return copy;
        }

        private void add(int value) {
            if (value < 0) return;
            for (int index = 0; index < size; index++) {
                if (values[index] == value) return;
            }
            if (size >= values.length) {
                throw new IllegalStateException("block state exceeds four distinct model tint indices");
            }
            values[size++] = value;
        }
    }
}

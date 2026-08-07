package top.ceroxe.mcvulkanrt.integration.asset;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.dispatch.SingleVariant;
import net.minecraft.client.renderer.block.dispatch.WeightedVariants;
import net.minecraft.client.renderer.block.dispatch.multipart.MultiPartModel;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureContents;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.data.AtlasIds;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.RandomSource;
import net.minecraft.util.random.Weighted;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import org.joml.Vector3fc;
import top.ceroxe.mcvulkanrt.mixin.MultiPartModelAccessor;
import top.ceroxe.mcvulkanrt.mixin.ModelManagerAccessor;
import top.ceroxe.mcvulkanrt.mixin.SingleVariantAccessor;
import top.ceroxe.mcvulkanrt.mixin.WeightedVariantsAccessor;
import top.ceroxe.mcvulkanrt.mixin.TextureAtlasAccessor;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.TextureAsset;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Reload-thread freezer. Every Minecraft-owned value is copied before this method returns. */
final class RtAssetResourceCatalogBuilder {
    private static final long MAXIMUM_ANIMATION_RETAINED_BYTES = 128L << 20;
    private static final Identifier RAIN_TEXTURE =
            Identifier.withDefaultNamespace("textures/environment/rain.png");
    private static final Identifier SNOW_TEXTURE =
            Identifier.withDefaultNamespace("textures/environment/snow.png");
    private static final Identifier WORLD_BORDER_TEXTURE =
            Identifier.withDefaultNamespace("textures/misc/forcefield.png");
    private static final Identifier ENTITY_SHADOW_TEXTURE =
            Identifier.withDefaultNamespace("textures/misc/shadow.png");
    private final ModelManager modelManager;
    private final ResourceManager resources;
    private final IdentityHashMap<BlockStateModel, RtResolvedModel> models = new IdentityHashMap<>();
    private final IdentityHashMap<BlockStateModel, Boolean> visiting = new IdentityHashMap<>();
    private final IdentityHashMap<BlockStateModelPart, Integer> partIds = new IdentityHashMap<>();
    private final ArrayList<RtResolvedPart> parts = new ArrayList<>();
    private final IdentityHashMap<TextureAtlasSprite, FrozenTexture> texturesBySprite =
            new IdentityHashMap<>();
    private final ArrayList<TextureAsset> textures = new ArrayList<>();
    /** Index-aligned with textures so other semantic domains can reuse the exact frozen asset. */
    private final ArrayList<String> textureLogicalKeys = new ArrayList<>();
    private final Map<MaterialKey, MaterialAsset> materialsByKey = new HashMap<>();
    private final ArrayList<MaterialAsset> materials = new ArrayList<>();
    /** Texture IDs retained for frame-time consumers outside the static model/material graph. */
    private final java.util.HashSet<Long> runtimeTextureOwners = new java.util.HashSet<>();
    private final ArrayList<RtAnimatedTextureTimeline> animatedTextures = new ArrayList<>();
    private final ArrayList<BlockStateModelPart> multipartScratch = new ArrayList<>();
    private long retainedPixelBytes;
    private long animationRetainedPixelBytes;

    private RtAssetResourceCatalogBuilder(ModelManager modelManager, ResourceManager resources) {
        this.modelManager = Objects.requireNonNull(modelManager, "modelManager");
        this.resources = Objects.requireNonNull(resources, "resources");
    }

    static RtAssetResourceGeneration build(
            ModelManager modelManager,
            ResourceManager resources,
            long generation
    ) {
        if (generation <= 0L) throw new IllegalArgumentException("generation must be positive");
        long started = System.nanoTime();
        RtAssetResourceCatalogBuilder builder =
                new RtAssetResourceCatalogBuilder(modelManager, resources);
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
        int maximumFluidStateId = 0;
        for (FluidState state : Fluid.FLUID_STATE_REGISTRY) {
            maximumFluidStateId = Math.max(maximumFluidStateId, Fluid.FLUID_STATE_REGISTRY.getId(state));
        }
        RtResolvedFluidModel[] fluidModels =
                new RtResolvedFluidModel[Math.addExact(maximumFluidStateId, 1)];
        for (FluidState state : Fluid.FLUID_STATE_REGISTRY) {
            int stateId = Fluid.FLUID_STATE_REGISTRY.getId(state);
            if (stateId < 0 || stateId >= fluidModels.length || fluidModels[stateId] != null) {
                throw new IllegalStateException("fluid state registry IDs are invalid or duplicated");
            }
            fluidModels[stateId] = freezeFluidModel(
                    modelManager.getFluidStateModelSet().get(state)
            );
        }
        for (int stateId = 0; stateId < fluidModels.length; stateId++) {
            if (fluidModels[stateId] == null) {
                throw new IllegalStateException("fluid state registry contains an ID hole at " + stateId);
            }
        }
        // Particles are selected only at frame extraction time and therefore are not reachable
        // from the block/fluid model graph above. Freeze their complete atlas identity now, while
        // the successful reload owns stable SpriteContents; first particle appearance must never
        // perform PNG I/O or copy live atlas pixels on the render thread.
        var atlasManager = ((ModelManagerAccessor) (Object) modelManager).mcvulkanrt$atlasManager();
        // FlameFeatureRenderer resolves these sprites dynamically rather than through the block
        // model graph, so make their transaction closure explicit as well.
        markRuntimeTexture(freezeTexture(atlasManager.get(ModelBakery.FIRE_0)));
        markRuntimeTexture(freezeTexture(atlasManager.get(ModelBakery.FIRE_1)));
        TextureAtlas particleAtlas = atlasManager.getAtlasOrThrow(AtlasIds.PARTICLES);
        for (TextureAtlasSprite sprite :
                ((TextureAtlasAccessor) (Object) particleAtlas).mcvulkanrt$sprites()) {
            markRuntimeTexture(freezeTexture(sprite));
        }
        // These are standalone resources rather than atlas sprites. Freezing them inside the
        // reload transaction prevents first-weather PNG I/O on the render owner and guarantees
        // that weather geometry and pixels always share one resource generation.
        freezeStandaloneTexture(RAIN_TEXTURE);
        freezeStandaloneTexture(SNOW_TEXTURE);
        freezeStandaloneTexture(WORLD_BORDER_TEXTURE);
        // ShadowFeatureRenderer resolves this texture outside both the block-model graph and the
        // particle atlas. Freezing it at reload makes a future decal transaction generation-safe;
        // it must never trigger first-use resource I/O on the render owner.
        freezeStandaloneTexture(ENTITY_SHADOW_TEXTURE);
        // Breaking overlays are selected by progress at the world-submit boundary, not by the
        // block model graph. Freeze the exact vanilla stage locations in the same generation so
        // a future surface-overlay batch never performs first-use I/O or mixes texture epochs.
        for (int progress = 0; progress < ModelBakery.DESTROY_STAGE_COUNT; progress++) {
            freezeStandaloneTexture(breakingTextureLocation(progress));
        }
        long elapsed = Math.max(0L, System.nanoTime() - started);
        return new RtAssetResourceGeneration(
                generation, stateModels, blockStates,
                parts.toArray(RtResolvedPart[]::new),
                tintIndices, fluidModels,
                textures.toArray(TextureAsset[]::new),
                materials.toArray(MaterialAsset[]::new),
                animatedTextures.toArray(RtAnimatedTextureTimeline[]::new),
                textureLogicalKeys.toArray(String[]::new),
                Set.copyOf(runtimeTextureOwners),
                retainedPixelBytes, elapsed
        );
    }

    static Identifier breakingTextureLocation(int progress) {
        if (progress < 0 || progress >= ModelBakery.DESTROY_STAGE_COUNT) {
            throw new IllegalArgumentException("breaking progress is out of range");
        }
        return ModelBakery.BREAKING_LOCATIONS.get(progress);
    }

    private RtResolvedFluidModel freezeFluidModel(FluidModel model) {
        FrozenTexture stillTexture = freezeTexture(model.stillMaterial().sprite());
        FrozenTexture flowingTexture = freezeTexture(model.flowingMaterial().sprite());
        MaterialAsset still = freezeMaterial(stillTexture, model.layer(), 0);
        MaterialAsset flowing = freezeMaterial(flowingTexture, model.layer(), 0);
        MaterialAsset overlay = null;
        boolean animated = stillTexture.animated || flowingTexture.animated;
        if (model.overlayMaterial() != null) {
            FrozenTexture overlayTexture = freezeTexture(model.overlayMaterial().sprite());
            overlay = freezeMaterial(overlayTexture, model.layer(), 0);
            animated |= overlayTexture.animated;
        }
        return new RtResolvedFluidModel(
                still.id(), flowing.id(), overlay == null ? -1L : overlay.id(),
                model.tintSource() != null, animated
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
        int width = contents.width();
        int height = contents.height();
        String logicalKey = sprite.atlasLocation() + "\u0000" + contents.name();
        long textureId = RtStableAssetIdLedger.texture(logicalKey);
        RtAnimatedTextureTimeline animation = RtSpriteAnimationFreezer.freeze(
                contents, logicalKey, textureId);
        TextureAsset asset;
        if (animation == null) {
            byte[] rgba8 = RtSpriteAnimationFreezer.copyStaticFrame(contents);
            asset = TextureAsset.builder(textureId, width, height)
                    .addressModes(TextureAsset.AddressMode.CLAMP_TO_EDGE,
                            TextureAsset.AddressMode.CLAMP_TO_EDGE)
                    .filter(TextureAsset.Filter.NEAREST)
                    .mipChainRgba8(RtSpriteAnimationFreezer.mipLevelCount(contents), rgba8)
                    .build();
            retainedPixelBytes = Math.addExact(retainedPixelBytes, rgba8.length);
        } else {
            asset = animation.initialTexture();
            animatedTextures.add(animation);
            animationRetainedPixelBytes = Math.addExact(
                    animationRetainedPixelBytes, animation.retainedPixelBytes());
            if (animationRetainedPixelBytes > MAXIMUM_ANIMATION_RETAINED_BYTES) {
                throw new IllegalStateException("resource generation exceeds the animation memory bound");
            }
            retainedPixelBytes = Math.addExact(
                    retainedPixelBytes, animation.retainedPixelBytes());
        }
        FrozenTexture frozen = new FrozenTexture(asset, logicalKey, animation != null);
        texturesBySprite.put(sprite, frozen);
        textures.add(asset);
        textureLogicalKeys.add(logicalKey);
        return frozen;
    }

    private void freezeStandaloneTexture(Identifier location) {
        try (TextureContents contents = TextureContents.load(resources, location)) {
            NativeImage image = contents.image();
            int width = image.getWidth();
            int height = image.getHeight();
            int pixelBytes = Math.toIntExact(Math.multiplyExact(
                    Math.multiplyExact((long) width, height), 4L
            ));
            byte[] rgba8 = new byte[pixelBytes];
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
            String logicalKey = location.toString();
            TextureAsset texture = TextureAsset.builder(
                            RtStableAssetIdLedger.texture(logicalKey), width, height
                    )
                    .addressModes(
                            contents.clamp() ? TextureAsset.AddressMode.CLAMP_TO_EDGE
                                    : TextureAsset.AddressMode.REPEAT,
                            contents.clamp() ? TextureAsset.AddressMode.CLAMP_TO_EDGE
                                    : TextureAsset.AddressMode.REPEAT
                    )
                    .filter(contents.blur() ? TextureAsset.Filter.LINEAR
                            : TextureAsset.Filter.NEAREST)
                    .pixelsRgba8(rgba8)
                    .build();
            textures.add(texture);
            textureLogicalKeys.add(logicalKey);
            runtimeTextureOwners.add(texture.id());
            retainedPixelBytes = Math.addExact(retainedPixelBytes, rgba8.length);
        } catch (Exception failure) {
            throw new IllegalStateException(
                    "failed to freeze required standalone texture " + location, failure
            );
        }
    }

    private void markRuntimeTexture(FrozenTexture texture) {
        runtimeTextureOwners.add(texture.asset.id());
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

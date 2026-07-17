package top.ceroxe.mcvulkanrt.oracle;

import java.io.BufferedReader;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.Stitcher;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.atlas.SpriteResourceLoader;
import net.minecraft.client.renderer.texture.atlas.SpriteSource;
import net.minecraft.client.renderer.texture.atlas.SpriteSourceList;
import net.minecraft.client.resources.model.BlockStateModelLoader;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.client.resources.model.ModelDiscovery;
import net.minecraft.client.resources.model.ResolvedModel;
import net.minecraft.client.resources.model.UnbakedModel;
import net.minecraft.client.resources.model.cuboid.CuboidModel;
import net.minecraft.client.resources.model.cuboid.MissingCuboidModel;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.client.resources.model.sprite.MaterialBaker;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.AtlasIds;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.VanillaPackResources;
import net.minecraft.server.packs.VanillaPackResourcesBuilder;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;

/**
 * No-window model host for the vanilla SectionCompiler oracle.
 *
 * <p>The normal {@code ModelManager.reload} path finishes by uploading a GPU
 * atlas. That is an intentional client-side ownership boundary, not a model
 * baking requirement. This host uses the same vanilla resource loaders,
 * block-state dispatcher, model discovery, material baker, and fluid model
 * factory, while retaining atlas sprite coordinates entirely in CPU memory.</p>
 *
 * <p>{@link AtlasConfiguration} is part of the oracle input. Its values must
 * match the captured client when UV atlas coordinates are compared. The
 * default test configuration deliberately disables mipmaps and anisotropy so
 * it is deterministic without constructing {@code Minecraft} for options.</p>
 */
final class HeadlessVanillaModelOracle implements AutoCloseable {
    private static final FileToIdConverter MODEL_LISTER = FileToIdConverter.json("models");
    private static final Executor DIRECT_EXECUTOR = Runnable::run;
    /* These are the atlas texture identities carried by baked vanilla quads. */
    private static final Identifier BLOCK_ATLAS_TEXTURE = Identifier.withDefaultNamespace("textures/atlas/blocks.png");
    private static final Identifier ITEM_ATLAS_TEXTURE = Identifier.withDefaultNamespace("textures/atlas/items.png");

    private final MultiPackResourceManager resources;
    private final AtlasSnapshot blockAtlas;
    private final AtlasSnapshot itemAtlas;

    private HeadlessVanillaModelOracle(MultiPackResourceManager resources, AtlasSnapshot blockAtlas, AtlasSnapshot itemAtlas) {
        this.resources = resources;
        this.blockAtlas = blockAtlas;
        this.itemAtlas = itemAtlas;
    }

    static BakedModels load(AtlasConfiguration atlasConfiguration) {
        Objects.requireNonNull(atlasConfiguration, "atlasConfiguration");
        VanillaPackResources vanillaPack = new VanillaPackResourcesBuilder()
                .pushJarResources()
                .exposeNamespace("minecraft")
                .build(new PackLocationInfo(
                        "headless-vanilla-oracle",
                        Component.literal("Headless Vanilla Oracle"),
                        PackSource.BUILT_IN,
                        java.util.Optional.empty()));
        MultiPackResourceManager resources = new MultiPackResourceManager(PackType.CLIENT_RESOURCES, List.of(vanillaPack));
        try {
            AtlasSnapshot blockAtlas = stitchAtlas(
                    resources,
                    AtlasIds.BLOCKS,
                    BLOCK_ATLAS_TEXTURE,
                    atlasConfiguration);
            AtlasSnapshot itemAtlas = stitchAtlas(
                    resources,
                    AtlasIds.ITEMS,
                    ITEM_ATLAS_TEXTURE,
                    atlasConfiguration);
            BlockStateModelLoader.LoadedModels blockStateModels = BlockStateModelLoader.loadBlockStates(resources, DIRECT_EXECUTOR).join();
            Map<Identifier, UnbakedModel> unbakedModels = loadBlockModels(resources);
            ModelDiscovery discovery = new ModelDiscovery(unbakedModels, MissingCuboidModel.missingModel());
            blockStateModels.models().values().forEach(discovery::addRoot);
            Map<Identifier, ResolvedModel> resolvedModels = discovery.resolve();

            CombinedAtlasMaterialBaker materials = new CombinedAtlasMaterialBaker(
                    blockAtlas.preparations(),
                    itemAtlas.preparations());
            ModelBakery bakery = new ModelBakery(
                    EntityModelSet.EMPTY,
                    new AtlasSprites(blockAtlas, itemAtlas),
                    null,
                    blockStateModels.models(),
                    Map.of(),
                    resolvedModels,
                    discovery.missingModel());
            ModelBakery.BakingResult baked = bakery.bakeModels(materials, DIRECT_EXECUTOR).join();
            materials.logMissingTextures();

            IdentityHashMap<BlockState, BlockStateModel> modelsByState = new IdentityHashMap<>(baked.blockStateModels());
            for (Block block : BuiltInRegistries.BLOCK) {
                for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                    modelsByState.putIfAbsent(state, baked.missingModels().block());
                }
            }
            Map<Fluid, FluidModel> fluidModels = FluidStateModelSet.bake(materials);
            materials.logMissingTextures();
            HeadlessVanillaModelOracle host = new HeadlessVanillaModelOracle(resources, blockAtlas, itemAtlas);
            return new BakedModels(host,
                    new BlockStateModelSet(modelsByState, baked.missingModels().block()),
                    new FluidStateModelSet(fluidModels, baked.missingModels().fluid()),
                    blockAtlas.preparations(),
                    itemAtlas.preparations());
        } catch (Throwable failure) {
            resources.close();
            throw failure;
        }
    }

    private static Map<Identifier, UnbakedModel> loadBlockModels(ResourceManager resources) {
        Map<Identifier, Resource> modelResources = MODEL_LISTER.listMatchingResources(resources);
        java.util.HashMap<Identifier, UnbakedModel> result = new java.util.HashMap<>(modelResources.size());
        for (Map.Entry<Identifier, Resource> entry : modelResources.entrySet()) {
            Identifier modelId = MODEL_LISTER.fileToId(entry.getKey());
            try (BufferedReader reader = entry.getValue().openAsReader()) {
                result.put(modelId, CuboidModel.fromStream(reader));
            } catch (Exception failure) {
                throw new IllegalStateException("Failed to load vanilla block model " + modelId, failure);
            }
        }
        return Map.copyOf(result);
    }

    private static AtlasSnapshot stitchAtlas(
            ResourceManager resources,
            Identifier atlasDefinition,
            Identifier atlasTexture,
            AtlasConfiguration configuration) {
        SpriteResourceLoader loader = SpriteResourceLoader.create(java.util.Set.of());
        List<SpriteContents> contents = new ArrayList<>();
        for (SpriteSource.Loader source : SpriteSourceList.load(resources, atlasDefinition).list(resources)) {
            SpriteContents sprite = source.get(loader);
            if (sprite != null) {
                contents.add(sprite);
            }
        }
        try {
            int mipLevel = configuration.maxMipLevel();
            Stitcher<SpriteContents> stitcher = new Stitcher<>(
                    configuration.maxTextureSize(),
                    configuration.maxTextureSize(),
                    mipLevel,
                    configuration.anisotropyBit());
            contents.forEach(stitcher::registerSprite);
            stitcher.stitch();
            int width = stitcher.getWidth();
            int height = stitcher.getHeight();
            java.util.HashMap<Identifier, TextureAtlasSprite> sprites = new java.util.HashMap<>();
            stitcher.gatherSprites((sprite, x, y, padding) ->
                    sprites.put(sprite.name(), new HeadlessTextureAtlasSprite(
                            atlasTexture,
                            sprite,
                            width,
                            height,
                            x,
                            y,
                            padding)));
            TextureAtlasSprite missing = sprites.get(net.minecraft.client.renderer.texture.MissingTextureAtlasSprite.getLocation());
            if (missing == null) {
                throw new IllegalStateException("Vanilla atlas " + atlasDefinition + " did not produce the missing sprite");
            }
            if (mipLevel > 0) {
                sprites.values().forEach(sprite -> sprite.contents().increaseMipLevel(mipLevel));
            }
            return new AtlasSnapshot(new SpriteLoader.Preparations(
                    width,
                    height,
                    mipLevel,
                    missing,
                    Map.copyOf(sprites),
                    CompletableFuture.completedFuture(null)));
        } catch (Throwable failure) {
            contents.forEach(SpriteContents::close);
            throw failure;
        }
    }

    @Override
    public void close() {
        this.blockAtlas.close();
        this.itemAtlas.close();
        this.resources.close();
    }

    record AtlasConfiguration(int maxTextureSize, int maxMipLevel, int anisotropyBit) {
        AtlasConfiguration {
            if (maxTextureSize <= 0 || Integer.bitCount(maxTextureSize) != 1) {
                throw new IllegalArgumentException("maxTextureSize must be a positive power of two");
            }
            if (maxMipLevel < 0 || maxMipLevel > 4) {
                throw new IllegalArgumentException("maxMipLevel must be in [0, 4]");
            }
            if (anisotropyBit < 0 || anisotropyBit > 5) {
                throw new IllegalArgumentException("anisotropyBit must be in [0, 5]");
            }
        }

        static AtlasConfiguration deterministicDefaults() {
            return new AtlasConfiguration(16_384, 0, 0);
        }
    }

    record BakedModels(
            HeadlessVanillaModelOracle owner,
            BlockStateModelSet blockStateModels,
            FluidStateModelSet fluidStateModels,
            SpriteLoader.Preparations blockAtlas,
            SpriteLoader.Preparations itemAtlas) implements AutoCloseable {
        @Override
        public void close() {
            this.owner.close();
        }
    }

    private record AtlasSnapshot(SpriteLoader.Preparations preparations) implements AutoCloseable {
        private TextureAtlasSprite get(net.minecraft.client.resources.model.sprite.SpriteId spriteId) {
            TextureAtlasSprite sprite = this.preparations.regions().get(spriteId.texture());
            if (sprite == null) {
                return this.preparations.missing();
            }
            return sprite;
        }

        @Override
        public void close() {
            IdentityHashMap<SpriteContents, Boolean> closed = new IdentityHashMap<>();
            for (TextureAtlasSprite sprite : this.preparations.regions().values()) {
                if (closed.put(sprite.contents(), Boolean.TRUE) == null) {
                    sprite.contents().close();
                }
            }
        }
    }

    private record AtlasSprites(AtlasSnapshot blockAtlas, AtlasSnapshot itemAtlas)
            implements net.minecraft.client.resources.model.sprite.SpriteGetter {
        @Override
        public TextureAtlasSprite get(net.minecraft.client.resources.model.sprite.SpriteId spriteId) {
            if (spriteId.atlasLocation().equals(BLOCK_ATLAS_TEXTURE)) {
                return this.blockAtlas.get(spriteId);
            }
            if (spriteId.atlasLocation().equals(ITEM_ATLAS_TEXTURE)) {
                return this.itemAtlas.get(spriteId);
            }
            throw new IllegalArgumentException("Unsupported headless atlas " + spriteId.atlasLocation());
        }
    }

    private static final class HeadlessTextureAtlasSprite extends TextureAtlasSprite {
        private HeadlessTextureAtlasSprite(Identifier atlasLocation, SpriteContents contents, int atlasWidth, int atlasHeight, int x, int y, int padding) {
            super(atlasLocation, contents, atlasWidth, atlasHeight, x, y, padding);
        }
    }

    private static final class CombinedAtlasMaterialBaker extends MaterialBaker {
        private final SpriteLoader.Preparations blockAtlas;
        private final SpriteLoader.Preparations itemAtlas;

        private CombinedAtlasMaterialBaker(SpriteLoader.Preparations blockAtlas, SpriteLoader.Preparations itemAtlas) {
            super(blockAtlas.missing());
            this.blockAtlas = blockAtlas;
            this.itemAtlas = itemAtlas;
        }

        @Override
        protected Material.Baked bake(Material material) {
            Material.Baked itemMaterial = bakeForAtlas(material, this.itemAtlas);
            return itemMaterial != null ? itemMaterial : bakeForAtlas(material, this.blockAtlas);
        }
    }
}

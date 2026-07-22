package top.ceroxe.mcvulkanrt.bridge.material;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.metadata.animation.AnimationFrame;
import net.minecraft.client.resources.metadata.animation.AnimationMetadataSection;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import net.minecraft.client.resources.metadata.texture.TextureMetadataSection;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.joml.Vector3fc;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.diagnostics.RtMaterialDiagnostics;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;
import top.ceroxe.mcvulkanrt.renderer.api.TextureAsset;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.FaceTexture;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.ModelQuad;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.ModelQuads;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.TextureCoordinateMapping;
import top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection;
import top.ceroxe.mcvulkanrt.mixin.accessor.SpriteContentsAccessor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Renderer-owned copy of Minecraft terrain sprite data used by the RT closest-hit shader.
 *
 * <p>The important boundary here is ownership: Minecraft objects are inspected only while resolving
 * a face, then discarded. The Vulkan backend receives stable integer records and texels, so resource
 * reload or chunk lifetime bugs cannot leave native code pointing at client objects.</p>
 */
/**
 * Minecraft-facing material extractor.
 *
 * <p>This is the only material component allowed to inspect Minecraft models,
 * atlas sprites, resources, or animation metadata. It converts them into
 * renderer-owned material facts and registers copied pixels with
 * {@link RtTextureCatalog}; consumers below the bridge never retain a client
 * object.</p>
 */
public final class VanillaMaterialExtractor {

    private static final Object LOCK = new Object();
    private static final MaterialCacheOwner CACHES = new MaterialCacheOwner();
    private static final ThreadLocal<ModelSelectionScratch> MODEL_SELECTION_SCRATCH =
            ThreadLocal.withInitial(ModelSelectionScratch::new);
    private static final ThreadLocal<BlockPos.MutableBlockPos> MODEL_SEED_POS =
            ThreadLocal.withInitial(BlockPos.MutableBlockPos::new);
    private static final int MAX_FACE_TEXTURE_CACHE_ENTRIES = 65_536;
    private static final int MAX_MODEL_QUAD_CACHE_ENTRIES = 65_536;
    private static final int QUAD_VERTEX_COUNT = 4;
    private static final FaceDirection[] MODEL_FACE_DIRECTIONS = FaceDirection.values();
    private static final int POSITION_COMPONENTS = 3;
    private static final int QUAD_POSITION_FLOATS = QUAD_VERTEX_COUNT * POSITION_COMPONENTS;
    private static final float SIMPLE_CUBE_POSITION_EPSILON = 1.0e-4F;
    private static final float[] UNIT_SCALE_CANDIDATES = {1.0F, 1.0F / 16.0F};
    private static final float[][] GENERATED_FACE_VERTICES = {
            {
                    0.0F, 0.0F, 0.0F,
                    0.0F, 0.0F, 1.0F,
                    0.0F, 1.0F, 1.0F,
                    0.0F, 1.0F, 0.0F
            },
            {
                    1.0F, 0.0F, 1.0F,
                    1.0F, 0.0F, 0.0F,
                    1.0F, 1.0F, 0.0F,
                    1.0F, 1.0F, 1.0F
            },
            {
                    0.0F, 0.0F, 0.0F,
                    1.0F, 0.0F, 0.0F,
                    1.0F, 0.0F, 1.0F,
                    0.0F, 0.0F, 1.0F
            },
            {
                    0.0F, 1.0F, 1.0F,
                    1.0F, 1.0F, 1.0F,
                    1.0F, 1.0F, 0.0F,
                    0.0F, 1.0F, 0.0F
            },
            {
                    1.0F, 0.0F, 0.0F,
                    0.0F, 0.0F, 0.0F,
                    0.0F, 1.0F, 0.0F,
                    1.0F, 1.0F, 0.0F
            },
            {
                    0.0F, 0.0F, 1.0F,
                    1.0F, 0.0F, 1.0F,
                    1.0F, 1.0F, 1.0F,
                    0.0F, 1.0F, 1.0F
            }
    };
    private static long revision;
    private static long animationTicks;
    /*
     * A texture generation is immutable once its revision is published.  The
     * material, section and far-field lanes may all request that generation in
     * one frame; rebuilding the flattened atlas for every consumer copied the
     * complete pixel set several times before any dirty decision was made.
     */

    static {
        int missingTextureId;
        long missingTextureRevision;
        synchronized (LOCK) {
            missingTextureId = addTextureLocked(
                    "mcvulkanrt:missing",
                    2,
                    2,
                    new int[]{
                            rgba8(255, 0, 255, 255),
                            rgba8(0, 0, 0, 255),
                            rgba8(0, 0, 0, 255),
                            rgba8(255, 0, 255, 255)
                    }
            );
            missingTextureRevision = revision;
        }
        RtMaterialDiagnostics.textureRegistered(
                missingTextureId,
                missingTextureRevision,
                1,
                "mcvulkanrt:missing",
                2,
                2,
                4,
                false,
                0
        );
    }

    private VanillaMaterialExtractor() {
    }

    /** Binds the Minecraft observation side to the renderer-owned fact API. */
    public static void install() {
        RtTextureCatalog.installMaterialFactResolver(new MaterialFacts());
    }

    /**
     * Temporarily supplies the exact baked-model generation used by a
     * no-window oracle. Callers must install this only while material
     * resolution is quiescent; closing the scope restores the live-client
     * provider even when comparison aborts on the first mismatch.
     */
    public static MaterialModelSourceScope installMaterialModelSource(MaterialModelSource source) {
        Objects.requireNonNull(source, "source");
        synchronized (LOCK) {
            MaterialModelSource previous = CACHES.materialModelSource;
            CACHES.materialModelSource = source;
            clearModelCachesLocked();
            return new MaterialModelSourceScope(source, previous);
        }
    }

    public interface MaterialModelSource {
        BlockStateModel blockModel(BlockState state);

        FluidModel fluidModel(FluidState state);

        default BlockModelLookup blockModelLookup(BlockState state) {
            return new BlockModelLookup(this, blockModel(state));
        }

        static MaterialModelSource client() {
            return new MaterialModelSource() {
                @Override
                public BlockStateModel blockModel(BlockState state) {
                    return blockModelLookup(state).model();
                }

                @Override
                public BlockModelLookup blockModelLookup(BlockState state) {
                    Minecraft minecraft = Minecraft.getInstance();
                    if (minecraft == null || minecraft.getModelManager() == null) {
                        return new BlockModelLookup(this, null);
                    }
                    BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
                    return new BlockModelLookup(models, models.get(state));
                }

                @Override
                public FluidModel fluidModel(FluidState state) {
                    Minecraft minecraft = Minecraft.getInstance();
                    return minecraft == null || minecraft.getModelManager() == null
                            || minecraft.getModelManager().getFluidStateModelSet() == null
                            ? null
                            : minecraft.getModelManager().getFluidStateModelSet().get(state);
                }
            };
        }
    }

    /**
     * One lookup from an immutable baked-model generation.
     *
     * <p>{@code generationIdentity} is an ownership token, not a diagnostic label. A source must
     * replace it whenever the model mapped to any block state can change. The Minecraft client
     * implementation uses {@link BlockStateModelSet}, whose mapping is immutable until resource
     * reload publishes a replacement set.</p>
     */
    public record BlockModelLookup(Object generationIdentity, BlockStateModel model) {
        public BlockModelLookup {
            Objects.requireNonNull(generationIdentity, "generationIdentity");
        }
    }

    public static final class MaterialModelSourceScope implements AutoCloseable {
        private final MaterialModelSource installed;
        private final MaterialModelSource previous;
        private boolean closed;

        private MaterialModelSourceScope(MaterialModelSource installed, MaterialModelSource previous) {
            this.installed = installed;
            this.previous = previous;
        }

        @Override
        public void close() {
            synchronized (LOCK) {
                if (closed) {
                    return;
                }
                if (CACHES.materialModelSource != installed) {
                    throw new IllegalStateException("material model source scopes must close in LIFO order");
                }
                CACHES.materialModelSource = previous;
                clearModelCachesLocked();
                closed = true;
            }
        }
    }

    private static void clearModelCachesLocked() {
        CACHES.faceTextures.clear();
        CACHES.modelQuads.clear();
        CACHES.modelPublications.clear();
        CACHES.modelSelections.clear();
        CACHES.positionedModelSelections.clear(PositionedModelSelectionCache.MissReason.MODEL_SOURCE_CHANGE);
        CACHES.activeModelGeneration = null;
    }

    /** Clears world-scoped model selection and position caches without changing the client source. */
    public static void resetWorldCaches() {
        synchronized (LOCK) {
            clearModelCachesLocked();
        }
    }

    /** Clears reload-sensitive derived caches; stable copied texture slots remain catalog-owned. */
    public static void resetClientCaches() {
        synchronized (LOCK) {
            clearModelCachesLocked();
            CACHES.textureSources.invalidateResources();
        }
    }

    /** Invalidates values derived from the resource manager after a successful reload commit. */
    public static void resourcesReloaded() {
        synchronized (LOCK) {
            clearModelCachesLocked();
            CACHES.textureSources.invalidateResources();
        }
    }

    private static long ensureModelGeneration(Object generationIdentity) {
        Objects.requireNonNull(generationIdentity, "generationIdentity");
        if (CACHES.activeModelGeneration == generationIdentity) {
            return CACHES.positionedModelSelections.generation();
        }
        int clearedPositions;
        String clearReason;
        long positionedGeneration;
        synchronized (LOCK) {
            if (CACHES.activeModelGeneration == generationIdentity) {
                return CACHES.positionedModelSelections.generation();
            }
            PositionedModelSelectionCache.MissReason missReason = CACHES.activeModelGeneration == null
                    ? PositionedModelSelectionCache.MissReason.MODEL_SOURCE_CHANGE
                    : PositionedModelSelectionCache.MissReason.RESOURCE_RELOAD;
            clearReason = missReason == PositionedModelSelectionCache.MissReason.RESOURCE_RELOAD
                    ? "resourceReload"
                    : "modelSourceChange";
            clearedPositions = CACHES.positionedModelSelections.size();
            CACHES.faceTextures.clear();
            CACHES.modelQuads.clear();
            CACHES.modelPublications.clear();
            CACHES.modelSelections.clear();
            CACHES.positionedModelSelections.clear(missReason);
            CACHES.activeModelGeneration = generationIdentity;
            positionedGeneration = CACHES.positionedModelSelections.generation();
        }
        if (clearedPositions > 0) {
            RtMaterialDiagnostics.textureResolutionCacheCleared(
                    "modelSelectionPosition",
                    clearReason,
                    clearedPositions,
                    65_536
            );
        }
        return positionedGeneration;
    }

    private static final class MaterialFacts implements RtTextureCatalog.MaterialFactResolver {
        @Override
        public RtTextureCatalog.FaceTexture resolveFaceTexture(int voxelTypeId, FaceDirection direction) {
            return VanillaMaterialExtractor.resolveFaceTexture(voxelTypeId, direction);
        }

        @Override
        public RtTextureCatalog.FaceTexture resolveFaceTexture(
                int voxelTypeId,
                FaceDirection direction,
                int worldX,
                int worldY,
                int worldZ
        ) {
            return VanillaMaterialExtractor.resolveFaceTexture(voxelTypeId, direction, worldX, worldY, worldZ);
        }

        @Override
        public RtTextureCatalog.FaceTexture resolveFluidTexture(
                int voxelTypeId,
                FaceDirection direction,
                int mediumAmount,
                boolean flowingSurface,
                boolean overlaySide
        ) {
            return VanillaMaterialExtractor.resolveFluidTexture(
                    voxelTypeId,
                    direction,
                    mediumAmount,
                    flowingSurface,
                    overlaySide
            );
        }

        @Override
        public RtTextureCatalog.ModelQuads resolveModelQuads(int voxelTypeId) {
            return VanillaMaterialExtractor.resolveModelQuads(voxelTypeId);
        }

        @Override
        public RtTextureCatalog.ModelQuads resolveModelQuads(
                int voxelTypeId,
                int worldX,
                int worldY,
                int worldZ
        ) {
            return VanillaMaterialExtractor.resolveModelQuads(voxelTypeId, worldX, worldY, worldZ);
        }
    }

    static FaceTexture resolveFaceTexture(int voxelTypeId, FaceDirection direction) {
        return resolveFaceTexture(voxelTypeId, direction, voxelTypeId, 0, 0, 0, false);
    }

    static FaceTexture resolveFaceTexture(
            int voxelTypeId,
            FaceDirection direction,
            int worldX,
            int worldY,
            int worldZ
    ) {
        BlockState state = Block.stateById(voxelTypeId);
        long modelSeed = modelSeed(voxelTypeId, state, worldX, worldY, worldZ);
        return resolveFaceTexture(voxelTypeId, direction, modelSeed, worldX, worldY, worldZ, true);
    }

    private static FaceTexture resolveFaceTexture(
            int voxelTypeId,
            FaceDirection direction,
            long modelSeed,
            int worldX,
            int worldY,
            int worldZ,
            boolean positioned
    ) {
        Objects.requireNonNull(direction, "direction");
        if (voxelTypeId < 0) {
            return observedBlockFaceTexture(
                    voxelTypeId,
                    direction,
                    "invalidBlockStateId",
                    FaceTexture.missing()
            );
        }
        BlockState state = Block.stateById(voxelTypeId);
        if (state == null) {
            return observedBlockFaceTexture(
                    voxelTypeId,
                    direction,
                    "missing:blockStateUnavailable",
                    FaceTexture.missing()
            );
        }

        ModelSelectionScratch scratch = MODEL_SELECTION_SCRATCH.get();
        try {
            MaterialModelSource source = CACHES.materialModelSource;
            BlockModelLookup modelLookup = source.blockModelLookup(state);
            long positionedGeneration = ensureModelGeneration(modelLookup.generationIdentity());
            BlockStateModel model = modelLookup.model();
            if (model == null) {
                return observedBlockFaceTexture(
                        voxelTypeId,
                        direction,
                        "missing:modelUnavailable",
                        FaceTexture.missing()
                );
            }
            SelectedModelPublication publication = positioned
                    ? selectModelPublication(
                            voxelTypeId,
                            modelSeed,
                            worldX,
                            worldY,
                            worldZ,
                            positionedGeneration,
                            modelLookup.generationIdentity(),
                            model,
                            scratch
                    )
                    : resolveModelPublication(
                            voxelTypeId,
                            modelSeed,
                            modelLookup.generationIdentity(),
                            model,
                            scratch
                    );
            return publication.faceTexture(direction);
        } catch (RuntimeException | LinkageError ex) {
            MCVulkanRT.LOGGER.warn(
                    "failed to select vanilla face model for voxelTypeId={}, face={}",
                    voxelTypeId,
                    direction,
                    ex
            );
            return observedBlockFaceTexture(
                    voxelTypeId,
                    direction,
                    "missing:" + ex.getClass().getSimpleName(),
                    FaceTexture.missing()
            );
        } finally {
            scratch.parts.clear();
        }
    }

    private static FaceTexture resolveFaceTexture(
            int voxelTypeId,
            FaceDirection direction,
            BlockStateModel model,
            List<BlockStateModelPart> selectedParts,
            ModelPrimitiveSelectionCache.SelectionKey selectionKey
    ) {
        ModelFaceKey key = new ModelFaceKey(selectionKey, direction);
        FaceTexture cached;
        int cacheEntries;
        synchronized (LOCK) {
            cached = CACHES.faceTextures.get(key);
            cacheEntries = CACHES.faceTextures.size();
        }
        RtMaterialDiagnostics.textureResolutionCacheAccess(
                "blockFace",
                cached != null,
                voxelTypeId,
                direction.ordinal(),
                cacheEntries,
                cached == null ? -1 : cached.textureId()
        );
        if (cached != null) {
            return cached;
        }

        return CACHES.faceTextureResolutions.run(
                key,
                () -> resolveAndCacheFaceTexture(
                        key,
                        voxelTypeId,
                        direction,
                        model,
                        selectedParts
                )
        );
    }

    static FaceTexture resolveFluidTexture(
            int voxelTypeId,
            FaceDirection direction,
            int mediumAmount,
            boolean flowingSurface,
            boolean overlaySide
    ) {
        Objects.requireNonNull(direction, "direction");
        if (voxelTypeId < 0 || mediumAmount <= 0) {
            return observedFluidTexture(
                    voxelTypeId,
                    direction,
                    mediumAmount,
                    flowingSurface,
                    overlaySide,
                    "invalidFluidInput",
                    FaceTexture.missing()
            );
        }
        BlockState state = Block.stateById(voxelTypeId);
        if (state == null) {
            return observedFluidTexture(
                    voxelTypeId,
                    direction,
                    mediumAmount,
                    flowingSurface,
                    overlaySide,
                    "missing:blockStateUnavailable",
                    FaceTexture.missing()
            );
        }
        try {
            FluidState fluidState = state.getFluidState();
            if (fluidState == null || fluidState.isEmpty()) {
                return observedFluidTexture(
                        voxelTypeId,
                        direction,
                        mediumAmount,
                        flowingSurface,
                        overlaySide,
                        "blockFaceFallback:fluidStateEmpty",
                        resolveFaceTexture(voxelTypeId, direction)
                );
            }
            FluidModel model = CACHES.materialModelSource.fluidModel(fluidState);
            if (model == null) {
                return observedFluidTexture(
                        voxelTypeId,
                        direction,
                        mediumAmount,
                        flowingSurface,
                        overlaySide,
                        "blockFaceFallback:fluidModelUnavailable",
                        resolveFaceTexture(voxelTypeId, direction)
                );
            }
            TextureAtlasSprite sprite;
            String materialSource;
            if (overlaySide && model.overlayMaterial() != null) {
                sprite = model.overlayMaterial().sprite();
                materialSource = "overlay";
            } else if (direction == FaceDirection.NEGATIVE_Y || (direction == FaceDirection.POSITIVE_Y && !flowingSurface)) {
                sprite = model.stillMaterial().sprite();
                materialSource = "still";
            } else {
                sprite = model.flowingMaterial().sprite();
                materialSource = "flowing";
            }
            return observedFluidTexture(
                    voxelTypeId,
                    direction,
                    mediumAmount,
                    flowingSurface,
                    overlaySide,
                    materialSource,
                    fluidFaceTextureFromSprite(sprite, model.tintSource() != null, model.layer())
            );
        } catch (RuntimeException | LinkageError ex) {
            MCVulkanRT.LOGGER.warn(
                    "failed to resolve vanilla fluid texture for voxelTypeId={}, face={}",
                    voxelTypeId,
                    direction,
                    ex
            );
            return observedFluidTexture(
                    voxelTypeId,
                    direction,
                    mediumAmount,
                    flowingSurface,
                    overlaySide,
                    "blockFaceFallback:" + ex.getClass().getSimpleName(),
                    resolveFaceTexture(voxelTypeId, direction)
            );
        }
    }

    static ModelQuads resolveModelQuads(int voxelTypeId) {
        return resolveModelQuads(voxelTypeId, voxelTypeId, 0, 0, 0, false);
    }

    static ModelQuads resolveModelQuads(int voxelTypeId, int worldX, int worldY, int worldZ) {
        BlockState state = Block.stateById(voxelTypeId);
        long modelSeed = modelSeed(voxelTypeId, state, worldX, worldY, worldZ);
        return resolveModelQuads(voxelTypeId, modelSeed, worldX, worldY, worldZ, true);
    }

    private static long modelSeed(int voxelTypeId, BlockState state, int worldX, int worldY, int worldZ) {
        if (state == null) {
            return voxelTypeId;
        }
        return state.getSeed(MODEL_SEED_POS.get().set(worldX, worldY, worldZ));
    }

    private static ModelQuads resolveModelQuads(
            int voxelTypeId,
            long modelSeed,
            int worldX,
            int worldY,
            int worldZ,
            boolean positioned
    ) {
        if (voxelTypeId < 0) {
            return observedModelQuads(
                    voxelTypeId,
                    "invalidBlockStateId",
                    0,
                    0,
                    0,
                    ModelQuads.generatedFaceFallback()
            );
        }
        BlockState state = Block.stateById(voxelTypeId);
        if (state == null) {
            return observedModelQuads(
                    voxelTypeId,
                    "generatedFallback:blockStateUnavailable",
                    0,
                    0,
                    0,
                    ModelQuads.generatedFaceFallback()
            );
        }

        ModelSelectionScratch scratch = MODEL_SELECTION_SCRATCH.get();
        try {
            MaterialModelSource source = CACHES.materialModelSource;
            BlockModelLookup modelLookup = source.blockModelLookup(state);
            long positionedGeneration = ensureModelGeneration(modelLookup.generationIdentity());
            BlockStateModel model = modelLookup.model();
            if (model == null) {
                return observedModelQuads(
                        voxelTypeId,
                        "generatedFallback:modelUnavailable",
                        0,
                        0,
                        0,
                        ModelQuads.generatedFaceFallback()
                );
            }
            SelectedModelPublication publication = positioned
                    ? selectModelPublication(
                            voxelTypeId,
                            modelSeed,
                            worldX,
                            worldY,
                            worldZ,
                            positionedGeneration,
                            modelLookup.generationIdentity(),
                            model,
                            scratch
                    )
                    : resolveModelPublication(
                            voxelTypeId,
                            modelSeed,
                            modelLookup.generationIdentity(),
                            model,
                            scratch
                    );
            return publication.modelQuads();
        } catch (RuntimeException | LinkageError ex) {
            MCVulkanRT.LOGGER.warn("failed to select vanilla model parts for voxelTypeId={}", voxelTypeId, ex);
            return observedModelQuads(
                    voxelTypeId,
                    "generatedFallback:" + ex.getClass().getSimpleName(),
                    0,
                    0,
                    0,
                    ModelQuads.generatedFaceFallback()
            );
        } finally {
            scratch.parts.clear();
        }
    }

    private static ModelQuads resolveModelQuads(
            int voxelTypeId,
            List<BlockStateModelPart> selectedParts,
            ModelPrimitiveSelectionCache.SelectionKey key
    ) {
        ModelQuads cached;
        int cacheEntries;
        synchronized (LOCK) {
            cached = CACHES.modelQuads.get(key);
            cacheEntries = CACHES.modelQuads.size();
        }
        RtMaterialDiagnostics.textureResolutionCacheAccess(
                "modelQuads",
                cached != null,
                voxelTypeId,
                -1,
                cacheEntries,
                cached == null ? -1 : cached.quads().size()
        );
        if (cached != null) {
            return cached;
        }

        return CACHES.modelQuadResolutions.run(
                key,
                () -> resolveAndCacheModelQuads(key, voxelTypeId, selectedParts)
        );
    }

    /**
     * Resolves the finite vanilla model selection before consulting the heavy
     * renderer-owned quad cache.
     *
     * <p>The section/local-block slot is the persistent scene identity. Its value is a canonical
     * finite permutation selected by the ordered identity of vanilla baked parts. Raw position
     * seeds never become cache keys, so a large world does not turn deterministic random input
     * into an unbounded material asset namespace.</p>
     */
    private static SelectedModelPublication selectModelPublication(
            int voxelTypeId,
            long modelSeed,
            int worldX,
            int worldY,
            int worldZ,
            long positionedGeneration,
            Object generationIdentity,
            BlockStateModel model,
            ModelSelectionScratch scratch
    ) {
        while (true) {
            SelectedModelPublication cached = CACHES.positionedModelSelections.find(
                    positionedGeneration,
                    voxelTypeId,
                    worldX,
                    worldY,
                    worldZ
            );
            if (cached != null) {
                return cached;
            }
            if (!CACHES.positionedModelSelections.isCurrent(positionedGeneration)) {
                // The worker captured its model before reload. Finish privately, but never let
                // that old client generation acquire a slot in the new page publication.
                return resolveModelPublication(
                        voxelTypeId,
                        modelSeed,
                        generationIdentity,
                        model,
                        scratch
                );
            }
            boolean owner = CACHES.positionedModelSelections.beginMiss(
                    positionedGeneration,
                    voxelTypeId,
                    worldX,
                    worldY,
                    worldZ
            );
            if (!owner) {
                continue;
            }
            try {
                SelectedModelPublication resolved = resolveModelPublication(
                        voxelTypeId,
                        modelSeed,
                        generationIdentity,
                        model,
                        scratch
                );
                CACHES.positionedModelSelections.publishMiss(
                        positionedGeneration,
                        voxelTypeId,
                        worldX,
                        worldY,
                        worldZ,
                        resolved
                );
                return resolved;
            } catch (RuntimeException | Error failure) {
                CACHES.positionedModelSelections.failMiss(
                        positionedGeneration,
                        voxelTypeId,
                        worldX,
                        worldY,
                        worldZ
                );
                throw failure;
            }
        }
    }

    private static SelectedModelPublication resolveModelPublication(
            int voxelTypeId,
            long modelSeed,
            Object generationIdentity,
            BlockStateModel model,
            ModelSelectionScratch scratch
    ) {
        scratch.parts.clear();
        scratch.random.setSeed(modelSeed);
        model.collectParts(scratch.random, scratch.parts);
        ModelPrimitiveSelectionCache.SelectionKey selectionKey =
                CACHES.modelSelections.resolve(voxelTypeId, model, scratch.parts);
        SelectedModelPublication cached;
        synchronized (LOCK) {
            cached = CACHES.modelPublications.get(selectionKey);
        }
        if (cached != null) {
            return cached;
        }
        return CACHES.modelPublicationResolutions.run(
                selectionKey,
                () -> resolveAndCacheModelPublication(
                        voxelTypeId,
                        generationIdentity,
                        model,
                        scratch.parts,
                        selectionKey
                )
        );
    }

    private static SelectedModelPublication resolveAndCacheModelPublication(
            int voxelTypeId,
            Object generationIdentity,
            BlockStateModel model,
            List<BlockStateModelPart> selectedParts,
            ModelPrimitiveSelectionCache.SelectionKey selectionKey
    ) {
        synchronized (LOCK) {
            SelectedModelPublication existing = CACHES.modelPublications.get(selectionKey);
            if (existing != null) {
                return existing;
            }
        }
        ModelQuads modelQuads = resolveModelQuads(voxelTypeId, selectedParts, selectionKey);
        FaceTexture particleTexture = faceTextureFromSprite(model.particleMaterial().sprite(), false);
        SelectedModelPublication resolved = new SelectedModelPublication(
                selectionKey,
                modelQuads,
                resolvePublicationFaceTextures(modelQuads, particleTexture)
        );
        synchronized (LOCK) {
            SelectedModelPublication existing = CACHES.modelPublications.get(selectionKey);
            if (existing != null) {
                return existing;
            }
            // A reload may finish while a worker is decoding the old client generation. The
            // worker may finish its already-started build, but old client objects must never be
            // retained by the new renderer publication table.
            if (CACHES.activeModelGeneration == generationIdentity) {
                evictEldestIfFull(CACHES.modelPublications, MAX_MODEL_QUAD_CACHE_ENTRIES);
                CACHES.modelPublications.put(selectionKey, resolved);
            }
        }
        return resolved;
    }

    private static FaceTexture[] resolvePublicationFaceTextures(
            ModelQuads modelQuads,
            FaceTexture particleTexture
    ) {
        FaceTexture[] textures = new FaceTexture[MODEL_FACE_DIRECTIONS.length];
        for (FaceDirection direction : MODEL_FACE_DIRECTIONS) {
            textures[direction.ordinal()] = generatedFaceTexture(modelQuads, particleTexture, direction);
        }
        return textures;
    }

    static FaceTexture generatedFaceTexture(
            ModelQuads modelQuads,
            FaceTexture particleTexture,
            FaceDirection direction
    ) {
        Objects.requireNonNull(modelQuads, "modelQuads");
        Objects.requireNonNull(particleTexture, "particleTexture");
        Objects.requireNonNull(direction, "direction");
        for (ModelQuad quad : modelQuads.quads()) {
            if (quad.directionalCull() && quad.direction() == direction) {
                return generatedFaceTexture(quad, direction);
            }
        }
        for (ModelQuad quad : modelQuads.quads()) {
            if (!quad.directionalCull() && quad.direction() == direction) {
                return generatedFaceTexture(quad, direction);
            }
        }
        return particleTexture;
    }

    private static FaceTexture generatedFaceTexture(ModelQuad quad, FaceDirection direction) {
        FaceTexture vertexOrder = quad.texture();
        int[] orderedUvs = reorderFaceUvsForGeneratedVertices(
                direction,
                quad.positions(),
                new int[]{vertexOrder.uv0(), vertexOrder.uv1(), vertexOrder.uv2(), vertexOrder.uv3()}
        );
        return new FaceTexture(
                vertexOrder.textureId(),
                orderedUvs[0],
                orderedUvs[1],
                orderedUvs[2],
                orderedUvs[3],
                vertexOrder.tinted(),
                vertexOrder.tintIndex(),
                vertexOrder.alphaCutout(),
                vertexOrder.shade(),
                vertexOrder.renderLayer()
        );
    }

    private static FaceTexture resolveAndCacheFaceTexture(
            ModelFaceKey key,
            int voxelTypeId,
            FaceDirection direction,
            BlockStateModel model,
            List<BlockStateModelPart> selectedParts
    ) {
        synchronized (LOCK) {
            FaceTexture existing = CACHES.faceTextures.get(key);
            if (existing != null) {
                return existing;
            }
        }
        FaceTexture resolved = resolveFaceTextureUncached(
                voxelTypeId,
                direction,
                model,
                selectedParts
        );
        int clearedEntries = 0;
        int cacheEntries;
        synchronized (LOCK) {
            FaceTexture existing = CACHES.faceTextures.get(key);
            if (existing != null) {
                return existing;
            }
            clearedEntries = evictEldestIfFull(CACHES.faceTextures, MAX_FACE_TEXTURE_CACHE_ENTRIES);
            CACHES.faceTextures.put(key, resolved);
            cacheEntries = CACHES.faceTextures.size();
        }
        if (clearedEntries > 0) {
            RtMaterialDiagnostics.textureResolutionCacheCleared(
                    "blockFace",
                    "capacityEviction",
                    clearedEntries,
                    MAX_FACE_TEXTURE_CACHE_ENTRIES
            );
        }
        RtMaterialDiagnostics.textureResolutionCacheStored(
                "blockFace",
                voxelTypeId,
                direction.ordinal(),
                cacheEntries,
                resolved.textureId()
        );
        return resolved;
    }

    private static ModelQuads resolveAndCacheModelQuads(
            ModelPrimitiveSelectionCache.SelectionKey key,
            int voxelTypeId,
            List<BlockStateModelPart> selectedParts
    ) {
        synchronized (LOCK) {
            ModelQuads existing = CACHES.modelQuads.get(key);
            if (existing != null) {
                return existing;
            }
        }
        ModelQuads resolved = resolveModelQuadsUncached(voxelTypeId, selectedParts);
        int clearedEntries = 0;
        int cacheEntries;
        synchronized (LOCK) {
            ModelQuads existing = CACHES.modelQuads.get(key);
            if (existing != null) {
                return existing;
            }
            clearedEntries = evictEldestIfFull(CACHES.modelQuads, MAX_MODEL_QUAD_CACHE_ENTRIES);
            CACHES.modelQuads.put(key, resolved);
            cacheEntries = CACHES.modelQuads.size();
        }
        if (clearedEntries > 0) {
            RtMaterialDiagnostics.textureResolutionCacheCleared(
                    "modelQuads",
                    "capacityEviction",
                    clearedEntries,
                    MAX_MODEL_QUAD_CACHE_ENTRIES
            );
        }
        RtMaterialDiagnostics.textureResolutionCacheStored(
                "modelQuads",
                voxelTypeId,
                -1,
                cacheEntries,
                resolved.quads().size()
        );
        return resolved;
    }

    public static long revision() {
        synchronized (LOCK) {
            return revision;
        }
    }

    public static AnimationUpdate advanceAnimations() {
        AnimationUpdate update;
        synchronized (LOCK) {
            animationTicks++;
            int animatedTextures = 0;
            int changedTextures = 0;
            int changedPixels = 0;
            int[] changedTextureIds = new int[CACHES.textures.size()];
            for (int textureId = 0; textureId < CACHES.textures.size(); textureId++) {
                TextureEntry texture = CACHES.textures.get(textureId);
                TextureAnimation animation = texture.animation();
                if (animation == null) {
                    continue;
                }
                animatedTextures++;
                int[][] nextMipPixels = animation.advanceFrameMipPixels();
                if (nextMipPixels == null) {
                    continue;
                }
                // The bridge retains animation source data; the material store
                // owns the GPU-visible copy and must observe the same stable id.
                CACHES.textures.set(textureId, texture.withMipPixels(nextMipPixels));
                RtTextureCatalog.replaceTexturePixelsSharedImmutable(textureId, nextMipPixels[0]);
                changedTextureIds[changedTextures] = textureId;
                changedTextures++;
                changedPixels = Math.addExact(changedPixels, nextMipPixels[0].length);
            }
            if (changedTextures > 0) {
                revision++;
            }
            update = new AnimationUpdate(
                    animationTicks,
                    revision,
                    animatedTextures,
                    changedTextures,
                    changedPixels,
                    Arrays.copyOf(changedTextureIds, changedTextures)
            );
        }
        RtMaterialDiagnostics.textureAnimationAdvanced(
                update.animationTicks(),
                update.revision(),
                update.animatedTextures(),
                update.changedTextures(),
                update.changedPixels()
        );
        return update;
    }

    private static FaceTexture resolveFaceTextureUncached(
            int voxelTypeId,
            FaceDirection direction,
            BlockStateModel model,
            List<BlockStateModelPart> selectedParts
    ) {
        try {
            BakedQuad quad = firstQuad(selectedParts, toMinecraftDirection(direction));
            if (quad == null) {
                quad = firstUnculledQuadForFace(selectedParts, toMinecraftDirection(direction));
            }
            if (quad != null) {
                return observedBlockFaceTexture(
                        voxelTypeId,
                        direction,
                        quad.direction() == toMinecraftDirection(direction)
                                ? "bakedDirectionalQuad"
                                : "bakedUnculledQuad",
                        faceTextureFromQuad(quad, direction)
                );
            }
            return observedBlockFaceTexture(
                    voxelTypeId,
                    direction,
                    "particleFallback",
                    faceTextureFromSprite(model.particleMaterial().sprite(), false)
            );
        } catch (RuntimeException | LinkageError ex) {
            MCVulkanRT.LOGGER.warn(
                    "failed to resolve vanilla texture for voxelTypeId={}, face={}",
                    voxelTypeId,
                    direction,
                    ex
            );
            return observedBlockFaceTexture(
                    voxelTypeId,
                    direction,
                    "missing:" + ex.getClass().getSimpleName(),
                    FaceTexture.missing()
            );
        }
    }

    private static ModelQuads resolveModelQuadsUncached(
            int voxelTypeId,
            List<BlockStateModelPart> selectedParts
    ) {
        try {
            List<ModelQuad> quads = new ArrayList<>();
            int[] directionalQuadCounts = new int[FaceDirection.values().length];
            int directionalQuads = 0;
            for (FaceDirection direction : FaceDirection.values()) {
                Direction minecraftDirection = toMinecraftDirection(direction);
                for (BlockStateModelPart part : selectedParts) {
                    for (BakedQuad quad : part.getQuads(minecraftDirection)) {
                        quads.add(modelQuadFromBakedQuad(quad, direction, true));
                        directionalQuadCounts[direction.ordinal()]++;
                        directionalQuads++;
                    }
                }
            }

            int unculledQuads = 0;
            for (BlockStateModelPart part : selectedParts) {
                for (BakedQuad quad : part.getQuads(null)) {
                    quads.add(modelQuadFromBakedQuad(quad, directionFromQuad(quad), false));
                    unculledQuads++;
                }
            }

            boolean simpleCube = isSimpleCubeModel(quads, directionalQuadCounts);
            ModelQuads resolved = new ModelQuads(
                    simpleCube,
                    simpleCube ? normalizeSimpleCubeQuads(quads) : quads
            );
            return observedModelQuads(
                    voxelTypeId,
                    resolved.usesBakedGeometry() ? "bakedGeometry" : "generatedCubeCompatible",
                    selectedParts.size(),
                    directionalQuads,
                    unculledQuads,
                    resolved
            );
        } catch (RuntimeException | LinkageError ex) {
            MCVulkanRT.LOGGER.warn("failed to resolve vanilla model quads for voxelTypeId={}", voxelTypeId, ex);
            return observedModelQuads(
                    voxelTypeId,
                    "generatedFallback:" + ex.getClass().getSimpleName(),
                    0,
                    0,
                    0,
                    ModelQuads.generatedFaceFallback()
            );
        }
    }

    private static FaceTexture observedBlockFaceTexture(
            int voxelTypeId,
            FaceDirection direction,
            String source,
            FaceTexture texture
    ) {
        RtMaterialDiagnostics.blockFaceTextureResolved(
                voxelTypeId,
                direction.ordinal(),
                source,
                texture.textureId(),
                texture.tinted(),
                texture.tintIndex(),
                texture.alphaCutout(),
                texture.shade()
        );
        return texture;
    }

    private static FaceTexture observedFluidTexture(
            int voxelTypeId,
            FaceDirection direction,
            int mediumAmount,
            boolean flowingSurface,
            boolean overlaySide,
            String source,
            FaceTexture texture
    ) {
        RtMaterialDiagnostics.fluidTextureResolved(
                voxelTypeId,
                direction.ordinal(),
                mediumAmount,
                flowingSurface,
                overlaySide,
                source,
                texture.textureId(),
                texture.tinted(),
                texture.alphaCutout()
        );
        return texture;
    }

    private static ModelQuads observedModelQuads(
            int voxelTypeId,
            String source,
            int partCount,
            int directionalQuads,
            int unculledQuads,
            ModelQuads modelQuads
    ) {
        RtMaterialDiagnostics.modelQuadsResolved(
                voxelTypeId,
                source,
                partCount,
                directionalQuads,
                unculledQuads,
                modelQuads.simpleCube(),
                modelQuads.usesBakedGeometry()
        );
        return modelQuads;
    }

    private static BakedQuad firstQuad(List<BlockStateModelPart> parts, Direction direction) {
        for (BlockStateModelPart part : parts) {
            List<BakedQuad> quads = part.getQuads(direction);
            if (!quads.isEmpty()) {
                return quads.get(0);
            }
        }
        return null;
    }

    private static BakedQuad firstUnculledQuadForFace(List<BlockStateModelPart> parts, Direction direction) {
        for (BlockStateModelPart part : parts) {
            for (BakedQuad quad : part.getQuads(null)) {
                if (quad.direction() == direction) {
                    return quad;
                }
            }
        }
        return null;
    }

    private static FaceTexture faceTextureFromQuad(BakedQuad quad, FaceDirection direction) {
        FaceTexture vertexOrderTexture = faceTextureFromQuadVertexOrder(quad);
        int[] orderedUvs = reorderFaceUvsForGeneratedVertices(
                direction,
                quadPositions(quad),
                new int[]{
                        vertexOrderTexture.uv0(),
                        vertexOrderTexture.uv1(),
                        vertexOrderTexture.uv2(),
                        vertexOrderTexture.uv3()
                }
        );
        return new FaceTexture(
                vertexOrderTexture.textureId(),
                orderedUvs[0],
                orderedUvs[1],
                orderedUvs[2],
                orderedUvs[3],
                vertexOrderTexture.tinted(),
                vertexOrderTexture.tintIndex(),
                vertexOrderTexture.alphaCutout(),
                vertexOrderTexture.shade(),
                vertexOrderTexture.renderLayer()
        );
    }

    private static ModelQuad modelQuadFromBakedQuad(BakedQuad quad, FaceDirection direction, boolean directionalCull) {
        return new ModelQuad(
                normalizedQuadPositions(quad),
                direction,
                faceTextureFromQuadVertexOrder(quad),
                directionalCull
        );
    }

    private static FaceTexture faceTextureFromQuadVertexOrder(BakedQuad quad) {
        TextureAtlasSprite sprite = quad.materialInfo().sprite();
        int textureId = registerSprite(sprite);
        int uv0 = packLocalUv(quad.packedUV(0), sprite);
        int uv1 = packLocalUv(quad.packedUV(1), sprite);
        int uv2 = packLocalUv(quad.packedUV(2), sprite);
        int uv3 = packLocalUv(quad.packedUV(3), sprite);
        return new FaceTexture(
                textureId,
                uv0,
                uv1,
                uv2,
                uv3,
                quad.materialInfo().isTinted(),
                quad.materialInfo().tintIndex(),
                materialAlphaCutout(quad.materialInfo(), textureId, uv0, uv1, uv2, uv3),
                quad.materialInfo().shade(),
                renderLayer(quad.materialInfo().layer())
        );
    }

    public static DynamicMeshFaceData dynamicMeshFaceData(BakedQuad quad) {
        Objects.requireNonNull(quad, "quad");
        FaceTexture texture = faceTextureFromQuadVertexOrder(quad);
        BakedQuad.MaterialInfo material = quad.materialInfo();
        return new DynamicMeshFaceData(
                directionFromQuad(quad).ordinal(),
                texture.textureId(),
                texture.uv0(),
                texture.uv1(),
                texture.uv2(),
                texture.uv3(),
                material.isTinted(),
                texture.alphaCutout(),
                material.layer().translucent(),
                texture.shade(),
                Math.max(0, Math.min(15, material.lightEmission()))
        );
    }

    public static float[] dynamicMeshQuadPositions(BakedQuad quad) {
        return normalizedQuadPositions(Objects.requireNonNull(quad, "quad"));
    }

    public record DynamicMeshFaceData(
            int directionOrdinal,
            int textureId,
            int uv0,
            int uv1,
            int uv2,
            int uv3,
            boolean tinted,
            boolean alphaCutout,
            boolean translucent,
            boolean shade,
            int lightEmission
    ) {
        public DynamicMeshFaceData {
            if (directionOrdinal < 0 || directionOrdinal >= FaceDirection.values().length) {
                throw new IllegalArgumentException("dynamic mesh face direction outside enum range");
            }
            if (textureId < 0) {
                throw new IllegalArgumentException("dynamic mesh texture id must not be negative");
            }
            if (lightEmission < 0 || lightEmission > 15) {
                throw new IllegalArgumentException("dynamic mesh light emission must be in [0, 15]");
            }
        }
    }

    public record RegisteredTexture(int textureId, boolean hasTransparentTexels) {
        public RegisteredTexture {
            if (textureId < 0) {
                throw new IllegalArgumentException("registered texture id must not be negative");
            }
        }
    }

    private static boolean isSimpleCubeModel(
            List<ModelQuad> quads,
            int[] directionalQuadCounts
    ) {
        if (quads.size() != FaceDirection.values().length) {
            return false;
        }
        int[] resolvedDirectionCounts = new int[FaceDirection.values().length];
        for (ModelQuad quad : quads) {
            resolvedDirectionCounts[quad.direction().ordinal()]++;
        }
        for (ModelQuad quad : quads) {
            if (!matchesGeneratedFaceVertices(quad.direction(), quad.positions())) {
                return false;
            }
        }
        for (FaceDirection direction : FaceDirection.values()) {
            int index = direction.ordinal();
            if (resolvedDirectionCounts[index] != 1) {
                return false;
            }
            if (directionalQuadCounts[index] > 1) {
                return false;
            }
        }
        return true;
    }

    /**
     * Publishes a simple cube in the same vertex order as the renderer-owned generated geometry.
     *
     * <p>The simple-cube classification deliberately allows a baked quad to start at any corner.
     * Once that classification selects the generated-geometry fast path, however, retaining the
     * baked vertex order would detach UVs from their positions: {@code SectionMeshBuilder} emits
     * its canonical face vertices and consumes these four UVs verbatim. Normalize both members of
     * the vertex tuple here, at the Minecraft adaptation boundary, so renderer-core never needs a
     * Minecraft-specific face rotation table.</p>
     */
    static List<ModelQuad> normalizeSimpleCubeQuads(List<ModelQuad> quads) {
        Objects.requireNonNull(quads, "quads");
        List<ModelQuad> normalized = new ArrayList<>(quads.size());
        for (ModelQuad quad : quads) {
            Objects.requireNonNull(quad, "quad");
            normalized.add(new ModelQuad(
                    GENERATED_FACE_VERTICES[quad.direction().ordinal()],
                    quad.direction(),
                    generatedFaceTexture(quad, quad.direction()),
                    quad.directionalCull()
            ));
        }
        return List.copyOf(normalized);
    }

    private static boolean matchesGeneratedFaceVertices(FaceDirection direction, float[] quadPositions) {
        float[] generatedVertices = GENERATED_FACE_VERTICES[direction.ordinal()];
        boolean[] usedQuadVertices = new boolean[QUAD_VERTEX_COUNT];
        for (int generatedVertex = 0; generatedVertex < QUAD_VERTEX_COUNT; generatedVertex++) {
            int bestQuadVertex = -1;
            float bestDistanceSquared = Float.POSITIVE_INFINITY;
            for (int quadVertex = 0; quadVertex < QUAD_VERTEX_COUNT; quadVertex++) {
                if (usedQuadVertices[quadVertex]) {
                    continue;
                }
                float distanceSquared = distanceSquared(generatedVertices, generatedVertex, quadPositions, quadVertex, 1.0F);
                if (distanceSquared < bestDistanceSquared) {
                    bestDistanceSquared = distanceSquared;
                    bestQuadVertex = quadVertex;
                }
            }
            if (bestQuadVertex < 0 || bestDistanceSquared > SIMPLE_CUBE_POSITION_EPSILON) {
                return false;
            }
            usedQuadVertices[bestQuadVertex] = true;
        }
        return true;
    }

    static int[] reorderFaceUvsForGeneratedVertices(FaceDirection direction, float[] quadPositions, int[] quadUvs) {
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(quadPositions, "quadPositions");
        Objects.requireNonNull(quadUvs, "quadUvs");
        if (quadPositions.length != QUAD_POSITION_FLOATS) {
            throw new IllegalArgumentException("quadPositions must contain four xyz vertices");
        }
        if (quadUvs.length != QUAD_VERTEX_COUNT) {
            throw new IllegalArgumentException("quadUvs must contain four UV values");
        }

        UvAssignment bestAssignment = UvAssignment.invalid(quadUvs);
        for (float scale : UNIT_SCALE_CANDIDATES) {
            UvAssignment assignment = reorderFaceUvsForGeneratedVertices(direction, quadPositions, quadUvs, scale);
            if (assignment.totalDistanceSquared() < bestAssignment.totalDistanceSquared()) {
                bestAssignment = assignment;
            }
        }
        return bestAssignment.orderedUvs();
    }

    private static UvAssignment reorderFaceUvsForGeneratedVertices(
            FaceDirection direction,
            float[] quadPositions,
            int[] quadUvs,
            float positionScale
    ) {
        float[] generatedVertices = GENERATED_FACE_VERTICES[direction.ordinal()];
        int[] orderedUvs = new int[QUAD_VERTEX_COUNT];
        boolean[] usedQuadVertices = new boolean[QUAD_VERTEX_COUNT];
        float totalDistanceSquared = 0.0F;
        for (int generatedVertex = 0; generatedVertex < QUAD_VERTEX_COUNT; generatedVertex++) {
            int bestQuadVertex = -1;
            float bestDistanceSquared = Float.POSITIVE_INFINITY;
            for (int quadVertex = 0; quadVertex < QUAD_VERTEX_COUNT; quadVertex++) {
                if (usedQuadVertices[quadVertex]) {
                    continue;
                }
                float distanceSquared = distanceSquared(generatedVertices, generatedVertex, quadPositions, quadVertex, positionScale);
                if (distanceSquared < bestDistanceSquared) {
                    bestDistanceSquared = distanceSquared;
                    bestQuadVertex = quadVertex;
                }
            }
            if (bestQuadVertex < 0 || !Float.isFinite(bestDistanceSquared)) {
                return UvAssignment.invalid(quadUvs);
            }
            usedQuadVertices[bestQuadVertex] = true;
            orderedUvs[generatedVertex] = quadUvs[bestQuadVertex];
            totalDistanceSquared += bestDistanceSquared;
        }
        return new UvAssignment(orderedUvs, totalDistanceSquared);
    }

    private static float distanceSquared(
            float[] generatedVertices,
            int generatedVertex,
            float[] quadPositions,
            int quadVertex,
            float positionScale
    ) {
        int generatedOffset = generatedVertex * POSITION_COMPONENTS;
        int quadOffset = quadVertex * POSITION_COMPONENTS;
        float dx = generatedVertices[generatedOffset] - quadPositions[quadOffset] * positionScale;
        float dy = generatedVertices[generatedOffset + 1] - quadPositions[quadOffset + 1] * positionScale;
        float dz = generatedVertices[generatedOffset + 2] - quadPositions[quadOffset + 2] * positionScale;
        return dx * dx + dy * dy + dz * dz;
    }

    private static float[] quadPositions(BakedQuad quad) {
        float[] positions = new float[QUAD_POSITION_FLOATS];
        for (int vertex = 0; vertex < QUAD_VERTEX_COUNT; vertex++) {
            Vector3fc position = quad.position(vertex);
            int offset = vertex * POSITION_COMPONENTS;
            positions[offset] = position.x();
            positions[offset + 1] = position.y();
            positions[offset + 2] = position.z();
        }
        return positions;
    }

    private static float[] normalizedQuadPositions(BakedQuad quad) {
        float[] positions = quadPositions(quad);
        float scale = modelPositionScale(positions);
        for (int index = 0; index < positions.length; index++) {
            positions[index] *= scale;
        }
        return positions;
    }

    private static float modelPositionScale(float[] positions) {
        float maxAbs = 0.0F;
        for (float position : positions) {
            if (!Float.isFinite(position)) {
                return 1.0F;
            }
            maxAbs = Math.max(maxAbs, Math.abs(position));
        }
        return maxAbs > 2.0F ? 1.0F / 16.0F : 1.0F;
    }

    private static FaceTexture faceTextureFromSprite(TextureAtlasSprite sprite, boolean tinted) {
        return faceTextureFromSprite(sprite, tinted, null);
    }

    private static FaceTexture faceTextureFromSprite(TextureAtlasSprite sprite, boolean tinted, ChunkSectionLayer layer) {
        int textureId = registerSprite(sprite);
        int uv0 = packUv16(0.0F, 0.0F);
        int uv1 = packUv16(1.0F, 0.0F);
        int uv2 = packUv16(1.0F, 1.0F);
        int uv3 = packUv16(0.0F, 1.0F);
        return new FaceTexture(
                textureId,
                uv0,
                uv1,
                uv2,
                uv3,
                tinted,
                tinted ? 0 : -1,
                materialAlphaCutout(layer, textureRegionHasAlphaCutoutTexels(textureId, uv0, uv1, uv2, uv3)),
                true,
                renderLayer(layer)
        );
    }

    /**
     * FluidRenderer samples sprite coordinates through {@code getU/getV}, not
     * the raw sprite bounds.  Those helpers include the atlas' texel-safe
     * interpolation and therefore must survive the bridge as local UVs.
     */
    private static FaceTexture fluidFaceTextureFromSprite(
            TextureAtlasSprite sprite,
            boolean tinted,
            ChunkSectionLayer layer
    ) {
        int textureId = registerSprite(sprite);
        TextureCoordinateMapping mapping = TextureCoordinateMapping.atlasRoundTrip(
                sprite.getU0(), sprite.getU1(), sprite.getV0(), sprite.getV1());
        int uv0 = mapping.packLocalUv(0.0F, 0.0F);
        int uv1 = mapping.packLocalUv(1.0F, 0.0F);
        int uv2 = mapping.packLocalUv(1.0F, 1.0F);
        int uv3 = mapping.packLocalUv(0.0F, 1.0F);
        return new FaceTexture(
                textureId,
                uv0,
                uv1,
                uv2,
                uv3,
                tinted,
                tinted ? 0 : -1,
                materialAlphaCutout(layer, textureRegionHasAlphaCutoutTexels(textureId, uv0, uv1, uv2, uv3)),
                true,
                renderLayer(layer),
                mapping
        );
    }

    static int renderLayer(ChunkSectionLayer layer) {
        if (layer == null) {
            return RtTextureCatalog.RENDER_LAYER_SOLID;
        }
        return switch (layer) {
            case SOLID -> RtTextureCatalog.RENDER_LAYER_SOLID;
            case CUTOUT -> RtTextureCatalog.RENDER_LAYER_CUTOUT;
            case TRANSLUCENT -> RtTextureCatalog.RENDER_LAYER_TRANSLUCENT;
        };
    }

    private static int registerSprite(TextureAtlasSprite sprite) {
        if (sprite == null || sprite.contents() == null || sprite.contents().name() == null) {
            return RtTextureCatalog.MISSING_TEXTURE_ID;
        }
        SpriteContents contents = sprite.contents();
        String textureName = contents.name().toString();
        TextureSourceGenerationLedger.Request request;
        synchronized (LOCK) {
            request = CACHES.textureSources.requestReference(textureName, contents);
            if (request.published()) {
                return requirePublishedTextureIdLocked(textureName);
            }
        }
        TextureLoadKey loadKey = new TextureLoadKey(textureName, request.ticket().ticketGeneration());
        return CACHES.textureLoads.run(
                loadKey,
                () -> registerSpriteSingleFlight(textureName, contents, request.ticket())
        );
    }

    private static int registerSpriteSingleFlight(
            String textureName,
            SpriteContents contents,
            TextureSourceGenerationLedger.Ticket ticket
    ) {
        synchronized (LOCK) {
            Integer resolved = resolvedTextureIdLocked(ticket);
            if (resolved != null) {
                return resolved;
            }
        }
        TextureEntry loaded = loadTextureEntry(textureName, contents);
        TexturePublication publication;
        synchronized (LOCK) {
            publication = publishTextureLoadLocked(ticket, loaded);
        }
        if (publication.changed()) {
            logTextureRegistered(
                    publication.textureId(),
                    publication.catalogRevision(),
                    publication.catalogTextureCount(),
                    publication.texture()
            );
        }
        return publication.textureId();
    }

    public static RegisteredTexture registerDynamicTexture(TextureAtlasSprite sprite) {
        int textureId = registerSprite(Objects.requireNonNull(sprite, "sprite"));
        return new RegisteredTexture(textureId, textureHasTransparentTexels(textureId));
    }

    /**
     * Freezes the current vanilla texture generation into the public renderer contract.
     * Animated textures intentionally export the currently selected frame; the animation tick
     * later republishes the same stable renderer id with replacement pixels, so texture motion
     * never forces a mesh or BLAS rebuild.
     */
    public static TextureAsset exportTextureAsset(int textureId, long rendererTextureId) {
        return exportTextureGeneration(textureId, rendererTextureId).asset();
    }

    /**
     * Atomically snapshots one source generation before performing the RGBA copy outside the
     * extractor lock. The returned generation and pixels therefore always describe one value,
     * even when an animation tick replaces the stable slot concurrently.
     */
    public static ExportedTexture exportTextureGeneration(int textureId, long rendererTextureId) {
        TextureEntry texture;
        synchronized (LOCK) {
            if (textureId < 0 || textureId >= CACHES.textures.size()) {
                throw new IllegalArgumentException("unknown vanilla texture id: " + textureId);
            }
            texture = CACHES.textures.get(textureId);
        }
        int[][] mipPixels = texture.mipPixels();
        int byteCount = 0;
        for (int[] level : mipPixels) byteCount = Math.addExact(byteCount, Math.multiplyExact(level.length, 4));
        byte[] rgba8 = new byte[byteCount];
        int byteOffset = 0;
        for (int[] level : mipPixels) {
            for (int packed : level) {
                rgba8[byteOffset++] = (byte) packed;
                rgba8[byteOffset++] = (byte) (packed >>> 8);
                rgba8[byteOffset++] = (byte) (packed >>> 16);
                rgba8[byteOffset++] = (byte) (packed >>> 24);
            }
        }
        TextureAsset asset = new TextureAsset(
                rendererTextureId,
                texture.width(),
                texture.height(),
                TextureAsset.ColorSpace.SRGB,
                texture.addressU(),
                texture.addressV(),
                texture.filter(),
                mipPixels.length,
                rgba8
        );
        return new ExportedTexture(texture.generation(), asset);
    }

    /** Returns the immutable pixel generation currently owned by one stable texture slot. */
    public static long textureGeneration(int textureId) {
        synchronized (LOCK) {
            if (textureId < 0 || textureId >= CACHES.textures.size()) {
                throw new IllegalArgumentException("unknown vanilla texture id: " + textureId);
            }
            return CACHES.textures.get(textureId).generation();
        }
    }

    public record ExportedTexture(long sourceGeneration, TextureAsset asset) {
        public ExportedTexture {
            if (sourceGeneration <= 0L) {
                throw new IllegalArgumentException("sourceGeneration must be positive");
            }
            asset = Objects.requireNonNull(asset, "asset");
        }
    }

    public static RegisteredTexture registerDynamicTexture(Identifier textureResource) {
        Objects.requireNonNull(textureResource, "textureResource");
        String textureName = textureResource.toString();
        TextureSourceGenerationLedger.Request request;
        synchronized (LOCK) {
            request = CACHES.textureSources.requestValue(textureName, textureResource);
            if (request.published()) {
                int textureId = requirePublishedTextureIdLocked(textureName);
                return registeredTextureLocked(textureId);
            }
        }
        TextureLoadKey loadKey = new TextureLoadKey(textureName, request.ticket().ticketGeneration());
        return CACHES.textureLoads.run(
                loadKey,
                () -> registerDynamicTextureSingleFlight(textureName, textureResource, request.ticket())
        );
    }

    private static RegisteredTexture registerDynamicTextureSingleFlight(
            String textureName,
            Identifier textureResource,
            TextureSourceGenerationLedger.Ticket ticket
    ) {
        synchronized (LOCK) {
            Integer resolved = resolvedTextureIdLocked(ticket);
            if (resolved != null) {
                return registeredTextureLocked(resolved);
            }
        }
        TextureEntry loaded = loadTextureEntry(textureName, textureResource);
        TexturePublication publication;
        synchronized (LOCK) {
            publication = publishTextureLoadLocked(ticket, loaded);
        }
        if (publication.changed()) {
            logTextureRegistered(
                    publication.textureId(),
                    publication.catalogRevision(),
                    publication.catalogTextureCount(),
                    publication.texture()
            );
        }
        return new RegisteredTexture(
                publication.textureId(),
                publication.texture().hasTransparentTexels()
        );
    }

    private static Integer resolvedTextureIdLocked(TextureSourceGenerationLedger.Ticket ticket) {
        if (!CACHES.textureSources.isCurrent(ticket)) {
            return CACHES.textureIds.getOrDefault(ticket.name(), RtTextureCatalog.MISSING_TEXTURE_ID);
        }
        return CACHES.textureSources.isPublished(ticket)
                ? requirePublishedTextureIdLocked(ticket.name())
                : null;
    }

    private static TexturePublication publishTextureLoadLocked(
            TextureSourceGenerationLedger.Ticket ticket,
            TextureEntry loaded
    ) {
        Integer resolved = resolvedTextureIdLocked(ticket);
        if (resolved != null) {
            return new TexturePublication(
                    resolved,
                    CACHES.textures.get(resolved),
                    false,
                    revision,
                    CACHES.textures.size()
            );
        }
        Integer existing = CACHES.textureIds.get(ticket.name());
        int textureId;
        TextureEntry published;
        if (existing == null) {
            textureId = addTextureEntryLocked(loaded);
            published = CACHES.textures.get(textureId);
        } else {
            textureId = existing;
            published = replaceTextureEntryLocked(textureId, loaded);
        }
        if (!CACHES.textureSources.publish(ticket)) {
            throw new IllegalStateException("texture source changed during locked publication: " + ticket.name());
        }
        return new TexturePublication(
                textureId,
                published,
                true,
                revision,
                CACHES.textures.size()
        );
    }

    private static TextureEntry replaceTextureEntryLocked(int textureId, TextureEntry loaded) {
        TextureEntry current = CACHES.textures.get(textureId);
        if (!current.name().equals(loaded.name())) {
            throw new IllegalArgumentException(
                    "texture replacement changed stable slot name: current=" + current.name()
                            + ", replacement=" + loaded.name()
            );
        }
        TextureEntry replacement = loaded.nextGeneration(current.generation());
        RtTextureCatalog.replaceTexture(
                textureId,
                replacement.width(),
                replacement.height(),
                replacement.pixels()
        );
        CACHES.textures.set(textureId, replacement);
        revision++;
        return replacement;
    }

    private static int requirePublishedTextureIdLocked(String textureName) {
        Integer textureId = CACHES.textureIds.get(textureName);
        if (textureId == null) {
            throw new IllegalStateException("published texture source has no stable slot: " + textureName);
        }
        return textureId;
    }

    private static RegisteredTexture registeredTextureLocked(int textureId) {
        return new RegisteredTexture(textureId, CACHES.textures.get(textureId).hasTransparentTexels());
    }

    private static TextureEntry loadTextureEntry(String textureName, SpriteContents contents) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getResourceManager() == null) {
            RtMaterialDiagnostics.textureFallback(
                    "sprite",
                    textureName,
                    "unresolved",
                    "minecraftResourceManagerUnavailable"
            );
            return missingTextureEntry(textureName);
        }

        Identifier spriteId = contents.name();
        Identifier textureResource = Identifier.fromNamespaceAndPath(
                spriteId.getNamespace(),
                "textures/" + spriteId.getPath() + ".png"
        );
        RtMaterialDiagnostics.textureLoadRequested("sprite", textureName, textureResource.toString());
        Optional<Resource> resource = minecraft.getResourceManager().getResource(textureResource);
        if (resource.isEmpty()) {
            MCVulkanRT.LOGGER.warn("vanilla sprite resource is not available for RT material: {}", textureResource);
            RtMaterialDiagnostics.textureFallback(
                    "sprite",
                    textureName,
                    textureResource.toString(),
                    "resourceMissing"
            );
            return missingTextureEntry(textureName);
        }

        try (InputStream stream = resource.get().open(); NativeImage image = NativeImage.read(stream)) {
            int frameWidth = contents.width();
            int frameHeight = contents.height();
            if (frameWidth <= 0 || frameHeight <= 0
                    || frameWidth > image.getWidth()
                    || frameHeight > image.getHeight()) {
                throw new IllegalStateException("sprite frame exceeds PNG bounds: frame="
                        + frameWidth + "x" + frameHeight
                        + ", image=" + image.getWidth() + "x" + image.getHeight());
            }

            Optional<AnimationMetadataSection> animationMetadata = animationMetadata(resource.get(), textureResource);
            NativeImage[] sourceMipImages = ((SpriteContentsAccessor) (Object) contents).mcvulkanrt$byMipLevel();
            int[][] sourceMipArgb = copyMipImagePixels(sourceMipImages);
            TextureAnimation animation = createTextureAnimation(
                    textureName,
                    contents,
                    sourceMipImages,
                    sourceMipArgb,
                    animationMetadata
            );
            int frameRowSize = Math.max(1, image.getWidth() / frameWidth);
            int[][] mipPixels = animation == null
                    ? copyFrameMipPixels(sourceMipImages, sourceMipArgb, frameWidth, frameHeight, 0, frameRowSize)
                    : animation.currentFrameMipPixels();
            int[] pixels = mipPixels[0];
            boolean hasTransparentTexels = animation == null
                    ? hasTransparentTexels(pixels)
                    : animation.hasTransparentTexels();
            TextureEntry texture = new TextureEntry(
                    textureName,
                    frameWidth,
                    frameHeight,
                    mipPixels,
                    hasTransparentTexels,
                    animation,
                    TextureAsset.AddressMode.CLAMP_TO_EDGE,
                    TextureAsset.AddressMode.CLAMP_TO_EDGE,
                    TextureAsset.Filter.LINEAR
            );
            RtMaterialDiagnostics.textureDecoded(
                    "sprite",
                    textureName,
                    textureResource.toString(),
                    image.getWidth(),
                    image.getHeight(),
                    frameWidth,
                    frameHeight,
                    pixels.length,
                    hasTransparentTexels,
                    animationFrameCount(animation)
            );
            return texture;
        } catch (IOException | RuntimeException | LinkageError ex) {
            MCVulkanRT.LOGGER.warn("failed to load vanilla sprite pixels for RT material: {}", textureResource, ex);
            RtMaterialDiagnostics.textureFallback(
                    "sprite",
                    textureName,
                    textureResource.toString(),
                    ex.getClass().getSimpleName()
            );
            return missingTextureEntry(textureName);
        }
    }

    private static TextureEntry loadTextureEntry(String textureName, Identifier textureResource) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getResourceManager() == null) {
            RtMaterialDiagnostics.textureFallback(
                    "resource",
                    textureName,
                    textureResource.toString(),
                    "minecraftResourceManagerUnavailable"
            );
            return missingTextureEntry(textureName);
        }
        RtMaterialDiagnostics.textureLoadRequested("resource", textureName, textureResource.toString());
        Optional<Resource> resource = minecraft.getResourceManager().getResource(textureResource);
        if (resource.isEmpty()) {
            MCVulkanRT.LOGGER.warn("vanilla texture resource is not available for RT material: {}", textureResource);
            RtMaterialDiagnostics.textureFallback(
                    "resource",
                    textureName,
                    textureResource.toString(),
                    "resourceMissing"
            );
            return missingTextureEntry(textureName);
        }

        try (InputStream stream = resource.get().open(); NativeImage image = NativeImage.read(stream)) {
            Optional<AnimationMetadataSection> metadata = animationMetadata(resource.get(), textureResource);
            Optional<TextureMetadataSection> textureMetadata = textureMetadata(resource.get(), textureResource);
            TextureSampling sampling = textureSampling(
                    textureMetadata.map(TextureMetadataSection::clamp).orElse(false),
                    textureMetadata.map(TextureMetadataSection::blur).orElse(false)
            );
            FrameSize frameSize = metadata
                    .map(value -> value.calculateFrameSize(image.getWidth(), image.getHeight()))
                    .orElseGet(() -> new FrameSize(image.getWidth(), image.getHeight()));
            int frameWidth = frameSize.width();
            int frameHeight = frameSize.height();
            if (frameWidth <= 0 || frameHeight <= 0
                    || image.getWidth() % frameWidth != 0
                    || image.getHeight() % frameHeight != 0) {
                throw new IllegalStateException("texture animation frame does not divide PNG bounds: frame="
                        + frameWidth + "x" + frameHeight
                        + ", image=" + image.getWidth() + "x" + image.getHeight());
            }
            int[] sourceArgb = image.getPixels();
            TextureAnimation animation = createTextureAnimation(
                    textureName,
                    frameWidth,
                    frameHeight,
                    image.getWidth(),
                    image.getHeight(),
                    sourceArgb,
                    metadata,
                    metadata.isPresent()
            );
            int frameRowSize = image.getWidth() / frameWidth;
            int[] pixels = animation == null
                    ? copyFramePixels(
                    sourceArgb,
                    image.getWidth(),
                    image.getHeight(),
                    frameWidth,
                    frameHeight,
                    0,
                    frameRowSize
            )
                    : animation.currentFramePixels();
            boolean hasTransparentTexels = animation == null
                    ? hasTransparentTexels(pixels)
                    : animation.hasTransparentTexels();
            TextureEntry texture = new TextureEntry(
                    textureName,
                    frameWidth,
                    frameHeight,
                    new int[][]{pixels},
                    hasTransparentTexels,
                    animation,
                    sampling.addressU(),
                    sampling.addressV(),
                    sampling.filter()
            );
            RtMaterialDiagnostics.textureDecoded(
                    "resource",
                    textureName,
                    textureResource.toString(),
                    image.getWidth(),
                    image.getHeight(),
                    frameWidth,
                    frameHeight,
                    pixels.length,
                    hasTransparentTexels,
                    animationFrameCount(animation)
            );
            return texture;
        } catch (IOException | RuntimeException | LinkageError ex) {
            MCVulkanRT.LOGGER.warn("failed to load vanilla texture pixels for RT material: {}", textureResource, ex);
            RtMaterialDiagnostics.textureFallback(
                    "resource",
                    textureName,
                    textureResource.toString(),
                    ex.getClass().getSimpleName()
            );
            return missingTextureEntry(textureName);
        }
    }

    private static int addTextureLocked(String name, int width, int height, int[] pixels) {
        return addTextureLocked(name, width, height, pixels, null);
    }

    private static int addTextureLocked(String name, int width, int height, int[] pixels, TextureAnimation animation) {
        return addTextureEntryLocked(new TextureEntry(name, width, height, pixels, animation));
    }

    private static int addTextureEntryLocked(TextureEntry texture) {
        texture = Objects.requireNonNull(texture, "texture");
        if (CACHES.textureIds.containsKey(texture.name())) {
            throw new IllegalArgumentException("texture name already exists: " + texture.name());
        }
        int textureId = CACHES.textures.size();
        CACHES.textures.add(texture);
        CACHES.textureIds.put(texture.name(), textureId);
        RtTextureCatalog.RegisteredTexture materialTexture = RtTextureCatalog.registerTexture(
                texture.name(),
                texture.width(),
                texture.height(),
                texture.pixels()
        );
        if (materialTexture.textureId() != textureId) {
            throw new IllegalStateException(
                    "bridge and material texture ids diverged for " + texture.name()
                            + ": bridge=" + textureId + ", material=" + materialTexture.textureId()
            );
        }
        revision++;
        return textureId;
    }

    private static TextureEntry missingTextureEntry(String requestedName) {
        TextureEntry missing = CACHES.textures.get(RtTextureCatalog.MISSING_TEXTURE_ID);
        return new TextureEntry(
                requestedName,
                missing.width(),
                missing.height(),
                missing.pixels(),
                missing.hasTransparentTexels(),
                null,
                missing.addressU(),
                missing.addressV(),
                missing.filter()
        );
    }

    private static void logTextureRegistered(
            int textureId,
            long catalogRevision,
            int catalogTextureCount,
            TextureEntry texture
    ) {
        RtMaterialDiagnostics.textureRegistered(
                textureId,
                catalogRevision,
                catalogTextureCount,
                texture.name(),
                texture.width(),
                texture.height(),
                texture.pixelCount(),
                texture.hasTransparentTexels(),
                animationFrameCount(texture.animation())
        );
    }

    private static int animationFrameCount(TextureAnimation animation) {
        return animation == null ? 0 : animation.frameCount();
    }

    private static boolean textureHasTransparentTexels(int textureId) {
        synchronized (LOCK) {
            return textureId >= 0
                    && textureId < CACHES.textures.size()
                    && CACHES.textures.get(textureId).hasTransparentTexels();
        }
    }

    private static boolean materialAlphaCutout(
            BakedQuad.MaterialInfo materialInfo,
            int textureId,
            int uv0,
            int uv1,
            int uv2,
            int uv3
    ) {
        return materialInfo != null
                && materialAlphaCutout(
                materialInfo.layer(),
                textureRegionHasAlphaCutoutTexels(textureId, uv0, uv1, uv2, uv3)
        );
    }

    static boolean materialAlphaCutout(ChunkSectionLayer layer, boolean hasTransparentTexels) {
        if (!hasTransparentTexels || layer == null) {
            return false;
        }
        String layerName = layer.name();
        return "CUTOUT".equals(layerName) || "CUTOUT_MIPPED".equals(layerName);
    }

    static boolean textureRegionHasAlphaCutoutTexels(int textureId, int uv0, int uv1, int uv2, int uv3) {
        synchronized (LOCK) {
            return textureId >= 0
                    && textureId < CACHES.textures.size()
                    && CACHES.textures.get(textureId).regionHasAlphaCutoutTexels(uv0, uv1, uv2, uv3);
        }
    }

    private static boolean hasTransparentTexels(int[] pixels) {
        for (int pixel : pixels) {
            if (((pixel >>> 24) & 0xFF) < 255) {
                return true;
            }
        }
        return false;
    }

    private static Optional<AnimationMetadataSection> animationMetadata(Resource resource, Identifier textureResource) {
        try {
            return resource.metadata().getSection(AnimationMetadataSection.TYPE);
        } catch (IOException | RuntimeException | LinkageError ex) {
            MCVulkanRT.LOGGER.warn("failed to read vanilla animation metadata for RT material: {}", textureResource, ex);
            return Optional.empty();
        }
    }

    private static Optional<TextureMetadataSection> textureMetadata(Resource resource, Identifier textureResource) {
        try {
            return resource.metadata().getSection(TextureMetadataSection.TYPE);
        } catch (IOException | RuntimeException | LinkageError ex) {
            MCVulkanRT.LOGGER.warn("failed to read vanilla texture sampler metadata for RT material: {}",
                    textureResource, ex);
            return Optional.empty();
        }
    }

    /**
     * Converts Minecraft's two texture metadata facts into the renderer-owned sampler contract.
     * ReloadableTexture applies one address mode and one min/mag filter to both axes; keeping the
     * conversion here prevents resource decoding and GPU publication from inventing independent
     * defaults that only happen to agree for the missing texture.
     */
    static TextureSampling textureSampling(boolean clamp, boolean blur) {
        TextureAsset.AddressMode addressMode = clamp
                ? TextureAsset.AddressMode.CLAMP_TO_EDGE
                : TextureAsset.AddressMode.REPEAT;
        TextureAsset.Filter filter = blur ? TextureAsset.Filter.LINEAR : TextureAsset.Filter.NEAREST;
        return new TextureSampling(addressMode, addressMode, filter);
    }

    private static TextureAnimation createTextureAnimation(
            String textureName,
            SpriteContents contents,
            NativeImage[] sourceMipImages,
            int[][] sourceMipArgb,
            Optional<AnimationMetadataSection> metadata
    ) {
        if (sourceMipImages.length == 0 || sourceMipArgb.length != sourceMipImages.length) return null;
        return createTextureAnimation(
                textureName,
                contents.width(),
                contents.height(),
                sourceMipImages[0].getWidth(),
                sourceMipImages[0].getHeight(),
                sourceMipImages,
                sourceMipArgb,
                metadata,
                contents.isAnimated() || metadata.isPresent()
        );
    }

    private static TextureAnimation createTextureAnimation(
            String textureName,
            int frameWidth,
            int frameHeight,
            int imageWidth,
            int imageHeight,
            int[] sourceArgb,
            Optional<AnimationMetadataSection> metadata,
            boolean animationDeclared
    ) {
        NativeImage[] noMipImages = new NativeImage[0];
        return createTextureAnimation(
                textureName, frameWidth, frameHeight, imageWidth, imageHeight,
                noMipImages, new int[][]{sourceArgb}, metadata, animationDeclared
        );
    }

    private static TextureAnimation createTextureAnimation(
            String textureName,
            int frameWidth,
            int frameHeight,
            int imageWidth,
            int imageHeight,
            NativeImage[] sourceMipImages,
            int[][] sourceMipArgb,
            Optional<AnimationMetadataSection> metadata,
            boolean animationDeclared
    ) {
        if (frameWidth <= 0 || frameHeight <= 0
                || imageWidth < frameWidth
                || imageHeight < frameHeight
                || imageWidth % frameWidth != 0
                || imageHeight % frameHeight != 0) {
            return null;
        }
        int frameRowSize = imageWidth / frameWidth;
        int frameCapacity = Math.multiplyExact(frameRowSize, imageHeight / frameHeight);
        if (frameCapacity <= 1 || !animationDeclared) {
            return null;
        }

        List<TextureAnimation.FrameTiming> frames = animationFrames(metadata, frameCapacity);
        if (frames.size() <= 1) {
            return null;
        }

        int[][][] frameMipPixels = new int[frameCapacity][][];
        boolean hasTransparentTexels = false;
        for (TextureAnimation.FrameTiming frame : frames) {
            if (frameMipPixels[frame.index()] == null) {
                int[][] mipPixels = sourceMipImages.length == 0
                        ? new int[][]{copyFramePixels(
                                sourceMipArgb[0], imageWidth, imageHeight,
                                frameWidth, frameHeight, frame.index(), frameRowSize)}
                        : copyFrameMipPixels(
                                sourceMipImages, sourceMipArgb,
                                frameWidth, frameHeight, frame.index(), frameRowSize);
                hasTransparentTexels |= hasTransparentTexels(mipPixels[0]);
                frameMipPixels[frame.index()] = mipPixels;
            }
        }
        return new TextureAnimation(
                textureName, frameWidth, frameHeight, frameMipPixels, frames, hasTransparentTexels);
    }

    private static List<TextureAnimation.FrameTiming> animationFrames(
            Optional<AnimationMetadataSection> metadata,
            int frameCapacity
    ) {
        int defaultFrameTime = metadata.map(AnimationMetadataSection::defaultFrameTime).orElse(1);
        defaultFrameTime = Math.max(1, defaultFrameTime);
        Optional<List<AnimationFrame>> explicitFrames = metadata.flatMap(AnimationMetadataSection::frames);
        if (explicitFrames.isPresent() && !explicitFrames.get().isEmpty()) {
            List<TextureAnimation.FrameTiming> frames = new ArrayList<>(explicitFrames.get().size());
            for (AnimationFrame frame : explicitFrames.get()) {
                int index = frame.index();
                if (index < 0 || index >= frameCapacity) {
                    return List.of();
                }
                frames.add(new TextureAnimation.FrameTiming(index, Math.max(1, frame.timeOr(defaultFrameTime))));
            }
            return List.copyOf(frames);
        }

        List<TextureAnimation.FrameTiming> frames = new ArrayList<>(frameCapacity);
        for (int index = 0; index < frameCapacity; index++) {
            frames.add(new TextureAnimation.FrameTiming(index, defaultFrameTime));
        }
        return List.copyOf(frames);
    }

    private static int[] copyFramePixels(
            int[] sourceArgb,
            int imageWidth,
            int imageHeight,
            int frameWidth,
            int frameHeight,
            int frameIndex,
            int frameRowSize
    ) {
        Objects.requireNonNull(sourceArgb, "sourceArgb");
        if (imageWidth <= 0 || imageHeight <= 0 || frameWidth <= 0 || frameHeight <= 0 || frameRowSize <= 0) {
            throw new IllegalArgumentException("texture frame dimensions must be positive");
        }
        if (sourceArgb.length != Math.multiplyExact(imageWidth, imageHeight)) {
            throw new IllegalArgumentException("source image pixel count does not match dimensions");
        }
        int frameX = Math.multiplyExact(frameIndex % frameRowSize, frameWidth);
        int frameY = Math.multiplyExact(frameIndex / frameRowSize, frameHeight);
        if (frameIndex < 0 || frameX + frameWidth > imageWidth || frameY + frameHeight > imageHeight) {
            throw new IllegalArgumentException("animation frame index exceeds source image bounds: " + frameIndex);
        }

        int[] pixels = new int[Math.multiplyExact(frameWidth, frameHeight)];
        for (int y = 0; y < frameHeight; y++) {
            int sourceRow = (frameY + y) * imageWidth + frameX;
            int targetRow = y * frameWidth;
            for (int x = 0; x < frameWidth; x++) {
                pixels[targetRow + x] = argbToRgba8(sourceArgb[sourceRow + x]);
            }
        }
        return pixels;
    }

    private static int[][] copyMipImagePixels(NativeImage[] sourceMipImages) {
        Objects.requireNonNull(sourceMipImages, "sourceMipImages");
        if (sourceMipImages.length == 0) throw new IllegalArgumentException("sprite mip chain must not be empty");
        int[][] sourceMipArgb = new int[sourceMipImages.length][];
        for (int level = 0; level < sourceMipImages.length; level++) {
            NativeImage image = Objects.requireNonNull(sourceMipImages[level], "source mip image");
            sourceMipArgb[level] = image.getPixels();
        }
        return sourceMipArgb;
    }

    private static int[][] copyFrameMipPixels(
            NativeImage[] sourceMipImages,
            int[][] sourceMipArgb,
            int frameWidth,
            int frameHeight,
            int frameIndex,
            int frameRowSize
    ) {
        if (sourceMipImages.length == 0 || sourceMipArgb.length != sourceMipImages.length) {
            throw new IllegalArgumentException("sprite mip images and pixels must describe one chain");
        }
        int[] imageWidths = new int[sourceMipImages.length];
        int[] imageHeights = new int[sourceMipImages.length];
        for (int level = 0; level < sourceMipImages.length; level++) {
            imageWidths[level] = sourceMipImages[level].getWidth();
            imageHeights[level] = sourceMipImages[level].getHeight();
        }
        return copyFrameMipPixels(
                imageWidths, imageHeights, sourceMipArgb,
                frameWidth, frameHeight, frameIndex, frameRowSize
        );
    }

    static int[][] copyFrameMipPixels(
            int[] imageWidths,
            int[] imageHeights,
            int[][] sourceMipArgb,
            int frameWidth,
            int frameHeight,
            int frameIndex,
            int frameRowSize
    ) {
        if (imageWidths.length == 0 || imageHeights.length != imageWidths.length
                || sourceMipArgb.length != imageWidths.length) {
            throw new IllegalArgumentException("sprite mip dimensions and pixels must describe one chain");
        }
        int[][] frameMipPixels = new int[imageWidths.length][];
        for (int level = 0; level < imageWidths.length; level++) {
            int levelWidth = Math.max(1, frameWidth >> level);
            int levelHeight = Math.max(1, frameHeight >> level);
            int frameX = Math.multiplyExact(frameIndex % frameRowSize, frameWidth) >> level;
            int frameY = Math.multiplyExact(frameIndex / frameRowSize, frameHeight) >> level;
            frameMipPixels[level] = copyPixelRegion(
                    sourceMipArgb[level], imageWidths[level], imageHeights[level],
                    frameX, frameY, levelWidth, levelHeight
            );
        }
        return frameMipPixels;
    }

    private static int[] copyPixelRegion(
            int[] sourceArgb,
            int imageWidth,
            int imageHeight,
            int x0,
            int y0,
            int width,
            int height
    ) {
        if (sourceArgb.length != Math.multiplyExact(imageWidth, imageHeight)
                || x0 < 0 || y0 < 0 || width <= 0 || height <= 0
                || x0 + width > imageWidth || y0 + height > imageHeight) {
            throw new IllegalArgumentException("sprite mip frame exceeds source image bounds");
        }
        int[] pixels = new int[Math.multiplyExact(width, height)];
        for (int y = 0; y < height; y++) {
            int sourceRow = (y0 + y) * imageWidth + x0;
            int targetRow = y * width;
            for (int x = 0; x < width; x++) {
                pixels[targetRow + x] = argbToRgba8(sourceArgb[sourceRow + x]);
            }
        }
        return pixels;
    }

    private static int packLocalUv(long packedAtlasUv, TextureAtlasSprite sprite) {
        float atlasU = Float.intBitsToFloat((int) (packedAtlasUv >>> 32));
        float atlasV = Float.intBitsToFloat((int) packedAtlasUv);
        float localU = normalizeSpriteCoordinate(atlasU, sprite.getU0(), sprite.getU1());
        float localV = normalizeSpriteCoordinate(atlasV, sprite.getV0(), sprite.getV1());
        return packUv16(localU, localV);
    }

    private static float normalizeSpriteCoordinate(float value, float min, float max) {
        float extent = max - min;
        if (!Float.isFinite(value) || !Float.isFinite(min) || !Float.isFinite(max) || Math.abs(extent) < 1.0e-12F) {
            return 0.0F;
        }
        return (value - min) / extent;
    }

    public static int packUv16(float u, float v) {
        int packedU = Math.round(clamp01(u) * 65535.0F) & 0xFFFF;
        int packedV = Math.round(clamp01(v) * 65535.0F) & 0xFFFF;
        return packedU | (packedV << 16);
    }

    private static float unpackUv16U(int packedUv) {
        return (packedUv & 0xFFFF) / 65535.0F;
    }

    private static float unpackUv16V(int packedUv) {
        return ((packedUv >>> 16) & 0xFFFF) / 65535.0F;
    }

    private static float clamp01(float value) {
        if (!Float.isFinite(value)) {
            return 0.0F;
        }
        return Math.max(0.0F, Math.min(1.0F, value));
    }

    private static Direction toMinecraftDirection(FaceDirection direction) {
        return switch (direction) {
            case NEGATIVE_X -> Direction.WEST;
            case POSITIVE_X -> Direction.EAST;
            case NEGATIVE_Y -> Direction.DOWN;
            case POSITIVE_Y -> Direction.UP;
            case NEGATIVE_Z -> Direction.NORTH;
            case POSITIVE_Z -> Direction.SOUTH;
        };
    }

    private static FaceDirection fromMinecraftDirection(Direction direction) {
        return switch (direction) {
            case WEST -> FaceDirection.NEGATIVE_X;
            case EAST -> FaceDirection.POSITIVE_X;
            case DOWN -> FaceDirection.NEGATIVE_Y;
            case UP -> FaceDirection.POSITIVE_Y;
            case NORTH -> FaceDirection.NEGATIVE_Z;
            case SOUTH -> FaceDirection.POSITIVE_Z;
        };
    }

    private static FaceDirection directionFromQuad(BakedQuad quad) {
        Direction direction = quad.direction();
        if (direction != null) {
            return fromMinecraftDirection(direction);
        }
        return directionFromPositions(normalizedQuadPositions(quad));
    }

    private static FaceDirection directionFromPositions(float[] positions) {
        float ax = positions[3] - positions[0];
        float ay = positions[4] - positions[1];
        float az = positions[5] - positions[2];
        float bx = positions[6] - positions[0];
        float by = positions[7] - positions[1];
        float bz = positions[8] - positions[2];
        float nx = ay * bz - az * by;
        float ny = az * bx - ax * bz;
        float nz = ax * by - ay * bx;
        float absX = Math.abs(nx);
        float absY = Math.abs(ny);
        float absZ = Math.abs(nz);
        if (absX >= absY && absX >= absZ) {
            return nx < 0.0F ? FaceDirection.NEGATIVE_X : FaceDirection.POSITIVE_X;
        }
        if (absY >= absZ) {
            return ny < 0.0F ? FaceDirection.NEGATIVE_Y : FaceDirection.POSITIVE_Y;
        }
        return nz < 0.0F ? FaceDirection.NEGATIVE_Z : FaceDirection.POSITIVE_Z;
    }

    private static int argbToRgba8(int argb) {
        int alpha = (argb >>> 24) & 0xFF;
        int red = (argb >>> 16) & 0xFF;
        int green = (argb >>> 8) & 0xFF;
        int blue = argb & 0xFF;
        return rgba8(red, green, blue, alpha);
    }

    private static int rgba8(int red, int green, int blue, int alpha) {
        return (red & 0xFF)
                | ((green & 0xFF) << 8)
                | ((blue & 0xFF) << 16)
                | ((alpha & 0xFF) << 24);
    }

    private record ModelFaceKey(
            ModelPrimitiveSelectionCache.SelectionKey selectionKey,
            FaceDirection direction
    ) {
        private ModelFaceKey {
            selectionKey = Objects.requireNonNull(selectionKey, "selectionKey");
            direction = Objects.requireNonNull(direction, "direction");
        }
    }

    private record SelectedModelPublication(
            ModelPrimitiveSelectionCache.SelectionKey selectionKey,
            ModelQuads modelQuads,
            FaceTexture[] generatedFaceTextures
    ) {
        private SelectedModelPublication {
            Objects.requireNonNull(selectionKey, "selectionKey");
            Objects.requireNonNull(modelQuads, "modelQuads");
            generatedFaceTextures = Arrays.copyOf(
                    Objects.requireNonNull(generatedFaceTextures, "generatedFaceTextures"),
                    generatedFaceTextures.length
            );
            if (generatedFaceTextures.length != MODEL_FACE_DIRECTIONS.length) {
                throw new IllegalArgumentException("generated face texture count must match face directions");
            }
            for (FaceTexture texture : generatedFaceTextures) {
                Objects.requireNonNull(texture, "generatedFaceTexture");
            }
        }

        private FaceTexture faceTexture(FaceDirection direction) {
            return generatedFaceTextures[Objects.requireNonNull(direction, "direction").ordinal()];
        }
    }

    private static int evictEldestIfFull(Map<?, ?> cache, int capacity) {
        if (cache.size() < capacity) {
            return 0;
        }
        Iterator<?> entries = cache.entrySet().iterator();
        if (!entries.hasNext()) {
            throw new IllegalStateException("full material cache has no eldest entry");
        }
        entries.next();
        entries.remove();
        return 1;
    }

    private static final class ModelSelectionScratch {
        private final RandomSource random = RandomSource.create(0L);
        private final ArrayList<BlockStateModelPart> parts = new ArrayList<>(4);
    }

    private record UvAssignment(int[] orderedUvs, float totalDistanceSquared) {
        private UvAssignment {
            orderedUvs = Arrays.copyOf(Objects.requireNonNull(orderedUvs, "orderedUvs"), orderedUvs.length);
            if (orderedUvs.length != QUAD_VERTEX_COUNT) {
                throw new IllegalArgumentException("orderedUvs must contain four UV values");
            }
            if (Float.isNaN(totalDistanceSquared) || totalDistanceSquared < 0.0F) {
                throw new IllegalArgumentException("totalDistanceSquared must be non-negative");
            }
        }

        private static UvAssignment invalid(int[] fallbackUvs) {
            return new UvAssignment(fallbackUvs, Float.POSITIVE_INFINITY);
        }

        @Override
        public int[] orderedUvs() {
            return Arrays.copyOf(orderedUvs, orderedUvs.length);
        }
    }

    record TextureSampling(
            TextureAsset.AddressMode addressU,
            TextureAsset.AddressMode addressV,
            TextureAsset.Filter filter
    ) {
        TextureSampling {
            addressU = Objects.requireNonNull(addressU, "addressU");
            addressV = Objects.requireNonNull(addressV, "addressV");
            filter = Objects.requireNonNull(filter, "filter");
        }
    }

    private record TextureEntry(
            String name,
            int width,
            int height,
            int[][] mipPixels,
            boolean hasTransparentTexels,
            TextureAnimation animation,
            TextureAsset.AddressMode addressU,
            TextureAsset.AddressMode addressV,
            TextureAsset.Filter filter,
            long generation
    ) {
        private TextureEntry {
            name = Objects.requireNonNull(name, "name");
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("texture dimensions must be positive");
            }
            mipPixels = deepCopyMipPixels(mipPixels, width, height);
            addressU = Objects.requireNonNull(addressU, "addressU");
            addressV = Objects.requireNonNull(addressV, "addressV");
            filter = Objects.requireNonNull(filter, "filter");
            if (generation <= 0L) {
                throw new IllegalArgumentException("texture generation must be positive");
            }
        }

        private TextureEntry(
                String name,
                int width,
                int height,
                int[] pixels,
                boolean hasTransparentTexels,
                TextureAnimation animation,
                TextureAsset.AddressMode addressU,
                TextureAsset.AddressMode addressV,
                TextureAsset.Filter filter
        ) {
            this(name, width, height, new int[][]{pixels}, hasTransparentTexels, animation,
                    addressU, addressV, filter, 1L);
        }

        private TextureEntry(
                String name,
                int width,
                int height,
                int[][] mipPixels,
                boolean hasTransparentTexels,
                TextureAnimation animation,
                TextureAsset.AddressMode addressU,
                TextureAsset.AddressMode addressV,
                TextureAsset.Filter filter
        ) {
            this(name, width, height, mipPixels, hasTransparentTexels, animation,
                    addressU, addressV, filter, 1L);
        }

        private TextureEntry(String name, int width, int height, int[] pixels, TextureAnimation animation) {
            this(
                    name,
                    width,
                    height,
                    new int[][]{pixels},
                    animation == null ? VanillaMaterialExtractor.hasTransparentTexels(pixels) : animation.hasTransparentTexels(),
                    animation,
                    TextureAsset.AddressMode.CLAMP_TO_EDGE,
                    TextureAsset.AddressMode.CLAMP_TO_EDGE,
                    TextureAsset.Filter.NEAREST,
                    1L
            );
        }

        public int[] pixels() {
            return Arrays.copyOf(mipPixels[0], mipPixels[0].length);
        }

        @Override
        public int[][] mipPixels() {
            return deepCopyMipPixels(mipPixels, width, height);
        }

        private TextureEntry withMipPixels(int[][] replacementMipPixels) {
            boolean replacementHasTransparentTexels =
                    animation == null
                            ? VanillaMaterialExtractor.hasTransparentTexels(replacementMipPixels[0])
                            : hasTransparentTexels;
            if (generation == Long.MAX_VALUE) {
                throw new IllegalStateException("texture generation exhausted: " + name);
            }
            return new TextureEntry(
                    name, width, height, replacementMipPixels,
                    replacementHasTransparentTexels, animation, addressU, addressV, filter,
                    generation + 1L
            );
        }

        private TextureEntry nextGeneration(long previousGeneration) {
            if (previousGeneration == Long.MAX_VALUE) {
                throw new IllegalStateException("texture generation exhausted: " + name);
            }
            return new TextureEntry(
                    name,
                    width,
                    height,
                    mipPixels,
                    hasTransparentTexels,
                    animation,
                    addressU,
                    addressV,
                    filter,
                    previousGeneration + 1L
            );
        }

        private int pixelCount() {
            return mipPixels[0].length;
        }

        private boolean regionHasAlphaCutoutTexels(int uv0, int uv1, int uv2, int uv3) {
            if (!hasTransparentTexels) {
                return false;
            }
            TextureRegion region = TextureRegion.fromPackedUvs(width, height, uv0, uv1, uv2, uv3);
            if (animation != null) {
                return animation.regionHasAlphaCutoutTexels(region);
            }
            return VanillaMaterialExtractor.regionHasAlphaCutoutTexels(mipPixels[0], width, region);
        }

        private static int[][] deepCopyMipPixels(int[][] levels, int width, int height) {
            Objects.requireNonNull(levels, "mipPixels");
            if (levels.length == 0 || levels.length > TextureAsset.maximumMipLevelCount(width, height)) {
                throw new IllegalArgumentException("texture mip count does not match dimensions");
            }
            int[][] copy = new int[levels.length][];
            for (int level = 0; level < levels.length; level++) {
                int expected = Math.multiplyExact(Math.max(1, width >> level), Math.max(1, height >> level));
                copy[level] = Arrays.copyOf(Objects.requireNonNull(levels[level], "mip level"), levels[level].length);
                if (copy[level].length != expected) {
                    throw new IllegalArgumentException("texture mip pixel count does not match level extent");
                }
            }
            return copy;
        }
    }

    private record TextureRegion(int x0, int y0, int x1, int y1) {
        private TextureRegion {
            if (x0 < 0 || y0 < 0 || x1 <= x0 || y1 <= y0) {
                throw new IllegalArgumentException("texture region must be non-empty and positive");
            }
        }

        private static TextureRegion fromPackedUvs(int width, int height, int uv0, int uv1, int uv2, int uv3) {
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("texture dimensions must be positive");
            }
            float minU = Math.min(Math.min(unpackUv16U(uv0), unpackUv16U(uv1)), Math.min(unpackUv16U(uv2), unpackUv16U(uv3)));
            float minV = Math.min(Math.min(unpackUv16V(uv0), unpackUv16V(uv1)), Math.min(unpackUv16V(uv2), unpackUv16V(uv3)));
            float maxU = Math.max(Math.max(unpackUv16U(uv0), unpackUv16U(uv1)), Math.max(unpackUv16U(uv2), unpackUv16U(uv3)));
            float maxV = Math.max(Math.max(unpackUv16V(uv0), unpackUv16V(uv1)), Math.max(unpackUv16V(uv2), unpackUv16V(uv3)));
            int x0 = Math.max(0, Math.min(width - 1, (int) Math.floor(minU * width)));
            int y0 = Math.max(0, Math.min(height - 1, (int) Math.floor(minV * height)));
            int x1 = Math.max(x0 + 1, Math.min(width, (int) Math.ceil(maxU * width)));
            int y1 = Math.max(y0 + 1, Math.min(height, (int) Math.ceil(maxV * height)));
            return new TextureRegion(x0, y0, x1, y1);
        }
    }

    private static boolean regionHasAlphaCutoutTexels(int[] pixels, int width, TextureRegion region) {
        for (int y = region.y0(); y < region.y1(); y++) {
            int row = y * width;
            for (int x = region.x0(); x < region.x1(); x++) {
                if (((pixels[row + x] >>> 24) & 0xFF) == 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private static final class TextureAnimation {
        private final String textureName;
        private final int frameWidth;
        private final int frameHeight;
        private final int[][][] frameMipPixels;
        private final List<FrameTiming> frames;
        private final boolean hasTransparentTexels;
        private int frameCursor;
        private int subFrameTicks;

        private TextureAnimation(
                String textureName,
                int frameWidth,
                int frameHeight,
                int[][][] frameMipPixels,
                List<FrameTiming> frames,
                boolean hasTransparentTexels
        ) {
            this.textureName = Objects.requireNonNull(textureName, "textureName");
            if (frameWidth <= 0 || frameHeight <= 0) {
                throw new IllegalArgumentException("animation frame dimensions must be positive");
            }
            this.frameWidth = frameWidth;
            this.frameHeight = frameHeight;
            this.frameMipPixels = Arrays.copyOf(
                    Objects.requireNonNull(frameMipPixels, "frameMipPixels"), frameMipPixels.length);
            this.frames = List.copyOf(Objects.requireNonNull(frames, "frames"));
            if (this.frames.size() <= 1) {
                throw new IllegalArgumentException("animated texture requires at least two frames");
            }
            for (FrameTiming frame : this.frames) {
                if (frame.index() >= this.frameMipPixels.length || this.frameMipPixels[frame.index()] == null) {
                    throw new IllegalArgumentException("animated texture frame is missing pixels: " + textureName);
                }
            }
            this.hasTransparentTexels = hasTransparentTexels;
        }

        private boolean hasTransparentTexels() {
            return hasTransparentTexels;
        }

        private int frameCount() {
            return frames.size();
        }

        private int[] currentFramePixels() {
            return currentFrameMipPixels()[0];
        }

        private int[][] currentFrameMipPixels() {
            return frameMipPixels[frames.get(frameCursor).index()];
        }

        private int[][] advanceFrameMipPixels() {
            FrameTiming current = frames.get(frameCursor);
            subFrameTicks++;
            if (subFrameTicks < current.durationTicks()) {
                return null;
            }
            subFrameTicks = 0;
            frameCursor = (frameCursor + 1) % frames.size();
            return currentFrameMipPixels();
        }

        private boolean regionHasAlphaCutoutTexels(TextureRegion region) {
            if (!hasTransparentTexels) {
                return false;
            }
            for (FrameTiming frame : frames) {
                if (VanillaMaterialExtractor.regionHasAlphaCutoutTexels(
                        frameMipPixels[frame.index()][0], frameWidth, region)) {
                    return true;
                }
            }
            return false;
        }

        private record FrameTiming(int index, int durationTicks) {
            private FrameTiming {
                if (index < 0) {
                    throw new IllegalArgumentException("animation frame index must not be negative");
                }
                if (durationTicks <= 0) {
                    throw new IllegalArgumentException("animation frame duration must be positive");
                }
            }
        }
    }

    public record AnimationUpdate(
            long animationTicks,
            long revision,
            int animatedTextures,
            int changedTextures,
            int changedPixels,
            int[] changedTextureIds
    ) {
        public AnimationUpdate {
            if (animationTicks < 0L || revision < 0L
                    || animatedTextures < 0
                    || changedTextures < 0
                    || changedPixels < 0) {
                throw new IllegalArgumentException("animation update counters must not be negative");
            }
            if (changedTextures > animatedTextures) {
                throw new IllegalArgumentException("changed texture count cannot exceed animated texture count");
            }
            changedTextureIds = Arrays.copyOf(
                    Objects.requireNonNull(changedTextureIds, "changedTextureIds"),
                    changedTextureIds.length
            );
            if (changedTextureIds.length != changedTextures) {
                throw new IllegalArgumentException("changed texture ids must match changed texture count");
            }
            for (int textureId : changedTextureIds) {
                if (textureId < 0) {
                    throw new IllegalArgumentException("changed texture ids must not be negative");
                }
            }
        }

        @Override
        public int[] changedTextureIds() {
            return changedTextureIds.clone();
        }
    }

    /**
     * Owns every mutable extractor cache as one client-lifetime aggregate.
     * World changes invalidate only model-derived members. Resource reloads also retire source
     * tickets, while copied texture slots remain stable because their integer identities are
     * already published to the renderer-owned texture catalog.
     */
    private static final class MaterialCacheOwner {
        private final Map<String, Integer> textureIds = new HashMap<>();
        private final List<TextureEntry> textures = new ArrayList<>();
        /*
         * These are generation-owned immutable asset caches, not recency signals. Access-order
         * maps turned every hit into a linked-list write while all workers held LOCK. Preserve
         * deterministic oldest-insertion eviction without mutating cache topology on reads.
         */
        private final Map<ModelFaceKey, FaceTexture> faceTextures =
                new LinkedHashMap<>(256);
        private final Map<ModelPrimitiveSelectionCache.SelectionKey, ModelQuads> modelQuads =
                new LinkedHashMap<>(256);
        private final Map<ModelPrimitiveSelectionCache.SelectionKey, SelectedModelPublication> modelPublications =
                new LinkedHashMap<>(256);
        private final ModelPrimitiveSelectionCache<BlockStateModelPart> modelSelections =
                new ModelPrimitiveSelectionCache<>(65_536);
        private final PositionedModelSelectionCache<SelectedModelPublication> positionedModelSelections =
                new PositionedModelSelectionCache<>(65_536);
        private final TextureSourceGenerationLedger textureSources = new TextureSourceGenerationLedger();
        private final KeyedSingleFlight<TextureLoadKey> textureLoads = new KeyedSingleFlight<>();
        private final KeyedSingleFlight<ModelFaceKey> faceTextureResolutions = new KeyedSingleFlight<>();
        private final KeyedSingleFlight<ModelPrimitiveSelectionCache.SelectionKey> modelQuadResolutions =
                new KeyedSingleFlight<>();
        private final KeyedSingleFlight<ModelPrimitiveSelectionCache.SelectionKey> modelPublicationResolutions =
                new KeyedSingleFlight<>();
        private volatile MaterialModelSource materialModelSource = MaterialModelSource.client();
        private volatile Object activeModelGeneration;
    }

    private record TextureLoadKey(String textureName, long ticketGeneration) {
        private TextureLoadKey {
            textureName = Objects.requireNonNull(textureName, "textureName");
            if (ticketGeneration <= 0L) {
                throw new IllegalArgumentException("ticketGeneration must be positive");
            }
        }
    }

    private record TexturePublication(
            int textureId,
            TextureEntry texture,
            boolean changed,
            long catalogRevision,
            int catalogTextureCount
    ) {
        private TexturePublication {
            if (textureId < 0 || catalogRevision < 0L || catalogTextureCount <= 0) {
                throw new IllegalArgumentException("invalid texture publication metadata");
            }
            texture = Objects.requireNonNull(texture, "texture");
        }
    }

    static final class KeyedSingleFlight<K> {
        private final ConcurrentHashMap<K, Flight> flights = new ConcurrentHashMap<>();

        <T> T run(K key, Supplier<T> action) {
            K checkedKey = Objects.requireNonNull(key, "single-flight key");
            Objects.requireNonNull(action, "single-flight action");
            Flight flight = flights.compute(checkedKey, (ignored, current) -> {
                Flight acquired = current == null ? new Flight() : current;
                acquired.users++;
                return acquired;
            });
            try {
                synchronized (flight.monitor) {
                    return action.get();
                }
            } finally {
                flights.computeIfPresent(checkedKey, (ignored, current) -> {
                    if (current != flight) {
                        return current;
                    }
                    flight.users--;
                    return flight.users == 0 ? null : flight;
                });
            }
        }

        int inFlightKeys() {
            return flights.size();
        }

        private static final class Flight {
            private final Object monitor = new Object();
            private int users;
        }
    }
}

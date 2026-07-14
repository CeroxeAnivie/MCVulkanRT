package top.ceroxe.mcvulkanrt.renderer.scene;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.metadata.animation.AnimationFrame;
import net.minecraft.client.resources.metadata.animation.AnimationMetadataSection;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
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

import java.io.IOException;
import java.io.InputStream;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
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
public final class RtTextureCatalog {
    static final int MISSING_TEXTURE_ID = 0;
    public static final int INTS_PER_TEXTURE_RECORD = 4;
    static final int TEXTURE_FLAG_HAS_TRANSPARENT_TEXELS = 1;

    private static final Object LOCK = new Object();
    private static final Map<String, Integer> TEXTURE_IDS = new HashMap<>();
    private static final List<TextureEntry> TEXTURES = new ArrayList<>();
    private static final Map<ModelFaceKey, FaceTexture> FACE_TEXTURE_CACHE = new LinkedHashMap<>();
    private static final Map<Integer, ModelQuads> MODEL_QUAD_CACHE = new LinkedHashMap<>();
    private static final KeyedSingleFlight<String> TEXTURE_LOADS = new KeyedSingleFlight<>();
    private static final KeyedSingleFlight<ModelFaceKey> FACE_TEXTURE_RESOLUTIONS = new KeyedSingleFlight<>();
    private static final KeyedSingleFlight<Integer> MODEL_QUAD_RESOLUTIONS = new KeyedSingleFlight<>();
    private static final int MAX_FACE_TEXTURE_CACHE_ENTRIES = 65_536;
    private static final int MAX_MODEL_QUAD_CACHE_ENTRIES = 65_536;
    private static final int QUAD_VERTEX_COUNT = 4;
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
    private static Snapshot cachedSnapshot;
    private static long snapshotGeneration;
    private static long cachedSnapshotGeneration = -1L;
    /* Texture ids changed since the last published immutable generation. */
    private static final Set<Integer> dirtyTextureIds = new LinkedHashSet<>();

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

    private RtTextureCatalog() {
    }

    static FaceTexture resolveFaceTexture(int blockStateId, FaceDirection direction) {
        Objects.requireNonNull(direction, "direction");
        if (blockStateId < 0) {
            return observedBlockFaceTexture(
                    blockStateId,
                    direction,
                    "invalidBlockStateId",
                    FaceTexture.missing()
            );
        }
        ModelFaceKey key = new ModelFaceKey(blockStateId, direction);
        FaceTexture cached;
        int cacheEntries;
        synchronized (LOCK) {
            cached = FACE_TEXTURE_CACHE.get(key);
            cacheEntries = FACE_TEXTURE_CACHE.size();
        }
        RtMaterialDiagnostics.textureResolutionCacheAccess(
                "blockFace",
                cached != null,
                blockStateId,
                direction.ordinal(),
                cacheEntries,
                cached == null ? -1 : cached.textureId()
        );
        if (cached != null) {
            return cached;
        }

        return FACE_TEXTURE_RESOLUTIONS.run(key, () -> resolveAndCacheFaceTexture(key, blockStateId, direction));
    }

    static FaceTexture resolveFluidTexture(
            int blockStateId,
            FaceDirection direction,
            int fluidAmount,
            boolean flowingSurface,
            boolean overlaySide
    ) {
        Objects.requireNonNull(direction, "direction");
        if (blockStateId < 0 || fluidAmount <= 0) {
            return observedFluidTexture(
                    blockStateId,
                    direction,
                    fluidAmount,
                    flowingSurface,
                    overlaySide,
                    "invalidFluidInput",
                    FaceTexture.missing()
            );
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getModelManager() == null
                || minecraft.getModelManager().getFluidStateModelSet() == null) {
            return observedFluidTexture(
                    blockStateId,
                    direction,
                    fluidAmount,
                    flowingSurface,
                    overlaySide,
                    "blockFaceFallback:modelManagerUnavailable",
                    resolveFaceTexture(blockStateId, direction)
            );
        }
        BlockState state = Block.stateById(blockStateId);
        if (state == null) {
            return observedFluidTexture(
                    blockStateId,
                    direction,
                    fluidAmount,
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
                        blockStateId,
                        direction,
                        fluidAmount,
                        flowingSurface,
                        overlaySide,
                        "blockFaceFallback:fluidStateEmpty",
                        resolveFaceTexture(blockStateId, direction)
                );
            }
            FluidModel model = minecraft.getModelManager().getFluidStateModelSet().get(fluidState);
            if (model == null) {
                return observedFluidTexture(
                        blockStateId,
                        direction,
                        fluidAmount,
                        flowingSurface,
                        overlaySide,
                        "blockFaceFallback:fluidModelUnavailable",
                        resolveFaceTexture(blockStateId, direction)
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
                    blockStateId,
                    direction,
                    fluidAmount,
                    flowingSurface,
                    overlaySide,
                    materialSource,
                    faceTextureFromSprite(sprite, model.tintSource() != null, model.layer())
            );
        } catch (RuntimeException | LinkageError ex) {
            MCVulkanRT.LOGGER.warn(
                    "failed to resolve vanilla fluid texture for blockStateId={}, face={}",
                    blockStateId,
                    direction,
                    ex
            );
            return observedFluidTexture(
                    blockStateId,
                    direction,
                    fluidAmount,
                    flowingSurface,
                    overlaySide,
                    "blockFaceFallback:" + ex.getClass().getSimpleName(),
                    resolveFaceTexture(blockStateId, direction)
            );
        }
    }

    static ModelQuads resolveModelQuads(int blockStateId) {
        if (blockStateId < 0) {
            return observedModelQuads(
                    blockStateId,
                    "invalidBlockStateId",
                    0,
                    0,
                    0,
                    ModelQuads.generatedFaceFallback()
            );
        }
        ModelQuads cached;
        int cacheEntries;
        synchronized (LOCK) {
            cached = MODEL_QUAD_CACHE.get(blockStateId);
            cacheEntries = MODEL_QUAD_CACHE.size();
        }
        RtMaterialDiagnostics.textureResolutionCacheAccess(
                "modelQuads",
                cached != null,
                blockStateId,
                -1,
                cacheEntries,
                cached == null ? -1 : cached.quads().size()
        );
        if (cached != null) {
            return cached;
        }

        return MODEL_QUAD_RESOLUTIONS.run(blockStateId, () -> resolveAndCacheModelQuads(blockStateId));
    }

    private static FaceTexture resolveAndCacheFaceTexture(
            ModelFaceKey key,
            int blockStateId,
            FaceDirection direction
    ) {
        synchronized (LOCK) {
            FaceTexture existing = FACE_TEXTURE_CACHE.get(key);
            if (existing != null) {
                return existing;
            }
        }
        FaceTexture resolved = resolveFaceTextureUncached(blockStateId, direction);
        int clearedEntries = 0;
        int cacheEntries;
        synchronized (LOCK) {
            FaceTexture existing = FACE_TEXTURE_CACHE.get(key);
            if (existing != null) {
                return existing;
            }
            if (FACE_TEXTURE_CACHE.size() >= MAX_FACE_TEXTURE_CACHE_ENTRIES) {
                clearedEntries = FACE_TEXTURE_CACHE.size();
                FACE_TEXTURE_CACHE.clear();
            }
            FACE_TEXTURE_CACHE.put(key, resolved);
            cacheEntries = FACE_TEXTURE_CACHE.size();
        }
        if (clearedEntries > 0) {
            RtMaterialDiagnostics.textureResolutionCacheCleared(
                    "blockFace",
                    "capacityLimit",
                    clearedEntries,
                    MAX_FACE_TEXTURE_CACHE_ENTRIES
            );
        }
        RtMaterialDiagnostics.textureResolutionCacheStored(
                "blockFace",
                blockStateId,
                direction.ordinal(),
                cacheEntries,
                resolved.textureId()
        );
        return resolved;
    }

    private static ModelQuads resolveAndCacheModelQuads(int blockStateId) {
        synchronized (LOCK) {
            ModelQuads existing = MODEL_QUAD_CACHE.get(blockStateId);
            if (existing != null) {
                return existing;
            }
        }
        ModelQuads resolved = resolveModelQuadsUncached(blockStateId);
        int clearedEntries = 0;
        int cacheEntries;
        synchronized (LOCK) {
            ModelQuads existing = MODEL_QUAD_CACHE.get(blockStateId);
            if (existing != null) {
                return existing;
            }
            if (MODEL_QUAD_CACHE.size() >= MAX_MODEL_QUAD_CACHE_ENTRIES) {
                clearedEntries = MODEL_QUAD_CACHE.size();
                MODEL_QUAD_CACHE.clear();
            }
            MODEL_QUAD_CACHE.put(blockStateId, resolved);
            cacheEntries = MODEL_QUAD_CACHE.size();
        }
        if (clearedEntries > 0) {
            RtMaterialDiagnostics.textureResolutionCacheCleared(
                    "modelQuads",
                    "capacityLimit",
                    clearedEntries,
                    MAX_MODEL_QUAD_CACHE_ENTRIES
            );
        }
        RtMaterialDiagnostics.textureResolutionCacheStored(
                "modelQuads",
                blockStateId,
                -1,
                cacheEntries,
                resolved.quads().size()
        );
        return resolved;
    }

    public static Snapshot snapshot() {
        Snapshot snapshot;
        synchronized (LOCK) {
            if (cachedSnapshot != null && cachedSnapshotGeneration == snapshotGeneration) {
                return cachedSnapshot;
            }
            int[] textureRecords = new int[Math.multiplyExact(TEXTURES.size(), INTS_PER_TEXTURE_RECORD)];
            int[][] pixelSegments = new int[TEXTURES.size()][];
            int totalPixels = 0;
            for (TextureEntry texture : TEXTURES) {
                totalPixels = Math.addExact(totalPixels, texture.pixels.length);
            }
            int pixelCursor = 0;
            for (int index = 0; index < TEXTURES.size(); index++) {
                TextureEntry texture = TEXTURES.get(index);
                int recordOffset = index * INTS_PER_TEXTURE_RECORD;
                textureRecords[recordOffset] = pixelCursor;
                textureRecords[recordOffset + 1] = texture.width();
                textureRecords[recordOffset + 2] = texture.height();
                textureRecords[recordOffset + 3] = texture.hasTransparentTexels() ? TEXTURE_FLAG_HAS_TRANSPARENT_TEXELS : 0;
                int[] texturePixels = texture.pixels;
                pixelSegments[index] = texturePixels;
                pixelCursor = Math.addExact(pixelCursor, texturePixels.length);
            }
            snapshot = Snapshot.fromOwnedSegments(
                    textureRecords,
                    pixelSegments,
                    totalPixels,
                    revision,
                    cachedSnapshot,
                    Set.copyOf(dirtyTextureIds)
            );
            cachedSnapshot = snapshot;
            cachedSnapshotGeneration = snapshotGeneration;
            dirtyTextureIds.clear();
        }
        RtMaterialDiagnostics.textureCatalogSnapshot(
                snapshot.revision(),
                snapshot.textureCount(),
                snapshot.texturePixelCount(),
                snapshot.estimatedBytes()
        );
        return snapshot;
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
            for (int textureId = 0; textureId < TEXTURES.size(); textureId++) {
                TextureEntry texture = TEXTURES.get(textureId);
                TextureAnimation animation = texture.animation();
                if (animation == null) {
                    continue;
                }
                animatedTextures++;
                int[] nextPixels = animation.advanceFramePixels();
                if (nextPixels == null || Arrays.equals(nextPixels, texture.pixels)) {
                    continue;
                }
                TEXTURES.set(textureId, texture.withPixels(nextPixels));
                dirtyTextureIds.add(textureId);
                changedTextures++;
                changedPixels = Math.addExact(changedPixels, nextPixels.length);
            }
            if (changedTextures > 0) {
                revision++;
                snapshotGeneration++;
            }
            update = new AnimationUpdate(animationTicks, revision, animatedTextures, changedTextures, changedPixels);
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

    public static TestTextureScope installTestTexturesForSelfTest(List<TestTexture> testTextures) {
        Objects.requireNonNull(testTextures, "testTextures");
        synchronized (LOCK) {
            Map<String, Integer> previousTextureIds = new HashMap<>(TEXTURE_IDS);
            List<TextureEntry> previousTextures = new ArrayList<>(TEXTURES);
            Map<ModelFaceKey, FaceTexture> previousFaceTextureCache = new LinkedHashMap<>(FACE_TEXTURE_CACHE);
            Map<Integer, ModelQuads> previousModelQuadCache = new LinkedHashMap<>(MODEL_QUAD_CACHE);
            long previousRevision = revision;
            long previousAnimationTicks = animationTicks;
            for (TestTexture texture : testTextures) {
                TestTexture checked = Objects.requireNonNull(texture, "test texture");
                if (TEXTURE_IDS.containsKey(checked.name())) {
                    throw new IllegalArgumentException("test texture name already exists: " + checked.name());
                }
                addTextureLocked(checked.name(), checked.width(), checked.height(), checked.rgba8Pixels());
            }
            FACE_TEXTURE_CACHE.clear();
            MODEL_QUAD_CACHE.clear();
            return new TestTextureScope(
                    previousTextureIds,
                    previousTextures,
                    previousFaceTextureCache,
                    previousModelQuadCache,
                    previousRevision,
                    previousAnimationTicks
            );
        }
    }

    public static TestTextureScope installAnimatedTestTexturesForSelfTest(List<TestAnimatedTexture> testTextures) {
        Objects.requireNonNull(testTextures, "testTextures");
        synchronized (LOCK) {
            Map<String, Integer> previousTextureIds = new HashMap<>(TEXTURE_IDS);
            List<TextureEntry> previousTextures = new ArrayList<>(TEXTURES);
            Map<ModelFaceKey, FaceTexture> previousFaceTextureCache = new LinkedHashMap<>(FACE_TEXTURE_CACHE);
            Map<Integer, ModelQuads> previousModelQuadCache = new LinkedHashMap<>(MODEL_QUAD_CACHE);
            long previousRevision = revision;
            long previousAnimationTicks = animationTicks;
            for (TestAnimatedTexture texture : testTextures) {
                TestAnimatedTexture checked = Objects.requireNonNull(texture, "test animated texture");
                if (TEXTURE_IDS.containsKey(checked.name())) {
                    throw new IllegalArgumentException("test texture name already exists: " + checked.name());
                }
                TextureAnimation animation = testAnimation(checked);
                addTextureLocked(
                        checked.name(),
                        checked.width(),
                        checked.height(),
                        animation.currentFramePixels(),
                        animation
                );
            }
            FACE_TEXTURE_CACHE.clear();
            MODEL_QUAD_CACHE.clear();
            return new TestTextureScope(
                    previousTextureIds,
                    previousTextures,
                    previousFaceTextureCache,
                    previousModelQuadCache,
                    previousRevision,
                    previousAnimationTicks
            );
        }
    }

    static TestTextureScope installLoadedAnimatedTestTexturesForSelfTest(List<TestAnimatedTexture> testTextures) {
        Objects.requireNonNull(testTextures, "testTextures");
        synchronized (LOCK) {
            Map<String, Integer> previousTextureIds = new HashMap<>(TEXTURE_IDS);
            List<TextureEntry> previousTextures = new ArrayList<>(TEXTURES);
            Map<ModelFaceKey, FaceTexture> previousFaceTextureCache = new LinkedHashMap<>(FACE_TEXTURE_CACHE);
            Map<Integer, ModelQuads> previousModelQuadCache = new LinkedHashMap<>(MODEL_QUAD_CACHE);
            long previousRevision = revision;
            long previousAnimationTicks = animationTicks;
            for (TestAnimatedTexture texture : testTextures) {
                TestAnimatedTexture checked = Objects.requireNonNull(texture, "test loaded animated texture");
                if (TEXTURE_IDS.containsKey(checked.name())) {
                    throw new IllegalArgumentException("test texture name already exists: " + checked.name());
                }
                TextureAnimation animation = testAnimation(checked);
                addTextureEntryLocked(new TextureEntry(
                        checked.name(),
                        checked.width(),
                        checked.height(),
                        animation.currentFramePixels(),
                        animation.hasTransparentTexels(),
                        animation
                ));
            }
            FACE_TEXTURE_CACHE.clear();
            MODEL_QUAD_CACHE.clear();
            return new TestTextureScope(
                    previousTextureIds,
                    previousTextures,
                    previousFaceTextureCache,
                    previousModelQuadCache,
                    previousRevision,
                    previousAnimationTicks
            );
        }
    }

    private static FaceTexture resolveFaceTextureUncached(int blockStateId, FaceDirection direction) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getModelManager() == null) {
            return observedBlockFaceTexture(
                    blockStateId,
                    direction,
                    "missing:modelManagerUnavailable",
                    FaceTexture.missing()
            );
        }

        BlockState state = Block.stateById(blockStateId);
        if (state == null) {
            return observedBlockFaceTexture(
                    blockStateId,
                    direction,
                    "missing:blockStateUnavailable",
                    FaceTexture.missing()
            );
        }

        try {
            BlockStateModel model = minecraft.getModelManager().getBlockStateModelSet().get(state);
            List<BlockStateModelPart> parts = new ArrayList<>(4);
            model.collectParts(RandomSource.create(blockStateId), parts);
            BakedQuad quad = firstQuad(parts, toMinecraftDirection(direction));
            if (quad == null) {
                quad = firstUnculledQuadForFace(parts, toMinecraftDirection(direction));
            }
            if (quad != null) {
                return observedBlockFaceTexture(
                        blockStateId,
                        direction,
                        quad.direction() == toMinecraftDirection(direction)
                                ? "bakedDirectionalQuad"
                                : "bakedUnculledQuad",
                        faceTextureFromQuad(quad, direction)
                );
            }
            return observedBlockFaceTexture(
                    blockStateId,
                    direction,
                    "particleFallback",
                    faceTextureFromSprite(model.particleMaterial().sprite(), false)
            );
        } catch (RuntimeException | LinkageError ex) {
            MCVulkanRT.LOGGER.warn(
                    "failed to resolve vanilla texture for blockStateId={}, face={}",
                    blockStateId,
                    direction,
                    ex
            );
            return observedBlockFaceTexture(
                    blockStateId,
                    direction,
                    "missing:" + ex.getClass().getSimpleName(),
                    FaceTexture.missing()
            );
        }
    }

    private static ModelQuads resolveModelQuadsUncached(int blockStateId) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getModelManager() == null) {
            return observedModelQuads(
                    blockStateId,
                    "generatedFallback:modelManagerUnavailable",
                    0,
                    0,
                    0,
                    ModelQuads.generatedFaceFallback()
            );
        }

        BlockState state = Block.stateById(blockStateId);
        if (state == null) {
            return observedModelQuads(
                    blockStateId,
                    "generatedFallback:blockStateUnavailable",
                    0,
                    0,
                    0,
                    ModelQuads.generatedFaceFallback()
            );
        }

        try {
            BlockStateModel model = minecraft.getModelManager().getBlockStateModelSet().get(state);
            List<BlockStateModelPart> parts = new ArrayList<>(4);
            model.collectParts(RandomSource.create(blockStateId), parts);

            List<ModelQuad> quads = new ArrayList<>();
            int[] directionalQuadCounts = new int[FaceDirection.values().length];
            int directionalQuads = 0;
            for (FaceDirection direction : FaceDirection.values()) {
                Direction minecraftDirection = toMinecraftDirection(direction);
                for (BlockStateModelPart part : parts) {
                    for (BakedQuad quad : part.getQuads(minecraftDirection)) {
                        quads.add(modelQuadFromBakedQuad(quad, direction, true));
                        directionalQuadCounts[direction.ordinal()]++;
                        directionalQuads++;
                    }
                }
            }

            int unculledQuads = 0;
            for (BlockStateModelPart part : parts) {
                for (BakedQuad quad : part.getQuads(null)) {
                    quads.add(modelQuadFromBakedQuad(quad, directionFromQuad(quad), false));
                    unculledQuads++;
                }
            }

            ModelQuads resolved = new ModelQuads(
                    isSimpleCubeModel(quads, directionalQuadCounts),
                    quads
            );
            return observedModelQuads(
                    blockStateId,
                    resolved.usesBakedGeometry() ? "bakedGeometry" : "generatedCubeCompatible",
                    parts.size(),
                    directionalQuads,
                    unculledQuads,
                    resolved
            );
        } catch (RuntimeException | LinkageError ex) {
            MCVulkanRT.LOGGER.warn("failed to resolve vanilla model quads for blockStateId={}", blockStateId, ex);
            return observedModelQuads(
                    blockStateId,
                    "generatedFallback:" + ex.getClass().getSimpleName(),
                    0,
                    0,
                    0,
                    ModelQuads.generatedFaceFallback()
            );
        }
    }

    private static FaceTexture observedBlockFaceTexture(
            int blockStateId,
            FaceDirection direction,
            String source,
            FaceTexture texture
    ) {
        RtMaterialDiagnostics.blockFaceTextureResolved(
                blockStateId,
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
            int blockStateId,
            FaceDirection direction,
            int fluidAmount,
            boolean flowingSurface,
            boolean overlaySide,
            String source,
            FaceTexture texture
    ) {
        RtMaterialDiagnostics.fluidTextureResolved(
                blockStateId,
                direction.ordinal(),
                fluidAmount,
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
            int blockStateId,
            String source,
            int partCount,
            int directionalQuads,
            int unculledQuads,
            ModelQuads modelQuads
    ) {
        RtMaterialDiagnostics.modelQuadsResolved(
                blockStateId,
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
                vertexOrderTexture.shade()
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
                quad.materialInfo().shade()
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
                true
        );
    }

    private static int registerSprite(TextureAtlasSprite sprite) {
        if (sprite == null || sprite.contents() == null || sprite.contents().name() == null) {
            return MISSING_TEXTURE_ID;
        }
        SpriteContents contents = sprite.contents();
        String textureName = contents.name().toString();
        synchronized (LOCK) {
            Integer existing = TEXTURE_IDS.get(textureName);
            if (existing != null) {
                return existing;
            }
        }
        return TEXTURE_LOADS.run(textureName, () -> registerSpriteSingleFlight(textureName, contents));
    }

    private static int registerSpriteSingleFlight(String textureName, SpriteContents contents) {
        synchronized (LOCK) {
            Integer existing = TEXTURE_IDS.get(textureName);
            if (existing != null) {
                return existing;
            }
        }
        TextureEntry loaded = loadTextureEntry(textureName, contents);
        int textureId;
        long catalogRevision;
        int catalogTextureCount;
        synchronized (LOCK) {
            Integer existing = TEXTURE_IDS.get(textureName);
            if (existing != null) {
                return existing;
            }
            textureId = addTextureEntryLocked(loaded);
            catalogRevision = revision;
            catalogTextureCount = TEXTURES.size();
        }
        logTextureRegistered(textureId, catalogRevision, catalogTextureCount, loaded);
        return textureId;
    }

    public static RegisteredTexture registerDynamicTexture(TextureAtlasSprite sprite) {
        int textureId = registerSprite(Objects.requireNonNull(sprite, "sprite"));
        return new RegisteredTexture(textureId, textureHasTransparentTexels(textureId));
    }

    public static RegisteredTexture registerDynamicTexture(Identifier textureResource) {
        Objects.requireNonNull(textureResource, "textureResource");
        String textureName = textureResource.toString();
        synchronized (LOCK) {
            Integer existing = TEXTURE_IDS.get(textureName);
            if (existing != null) {
                return new RegisteredTexture(existing, TEXTURES.get(existing).hasTransparentTexels());
            }
        }
        return TEXTURE_LOADS.run(
                textureName,
                () -> registerDynamicTextureSingleFlight(textureName, textureResource)
        );
    }

    private static RegisteredTexture registerDynamicTextureSingleFlight(
            String textureName,
            Identifier textureResource
    ) {
        synchronized (LOCK) {
            Integer existing = TEXTURE_IDS.get(textureName);
            if (existing != null) {
                return new RegisteredTexture(existing, TEXTURES.get(existing).hasTransparentTexels());
            }
        }
        TextureEntry loaded = loadTextureEntry(textureName, textureResource);
        int textureId;
        long catalogRevision = -1L;
        int catalogTextureCount = -1;
        boolean registered = false;
        synchronized (LOCK) {
            Integer existing = TEXTURE_IDS.get(textureName);
            if (existing == null) {
                textureId = addTextureEntryLocked(loaded);
                catalogRevision = revision;
                catalogTextureCount = TEXTURES.size();
                registered = true;
            } else {
                textureId = existing;
            }
        }
        if (registered) {
            logTextureRegistered(textureId, catalogRevision, catalogTextureCount, loaded);
        }
        return new RegisteredTexture(textureId, textureHasTransparentTexels(textureId));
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

            int[] sourceArgb = image.getPixels();
            Optional<AnimationMetadataSection> animationMetadata = animationMetadata(resource.get(), textureResource);
            TextureAnimation animation = createTextureAnimation(
                    textureName,
                    contents,
                    image.getWidth(),
                    image.getHeight(),
                    sourceArgb,
                    animationMetadata
            );
            int frameRowSize = Math.max(1, image.getWidth() / frameWidth);
            int[] pixels = animation == null
                    ? copyFramePixels(sourceArgb, image.getWidth(), image.getHeight(), frameWidth, frameHeight, 0, frameRowSize)
                    : animation.currentFramePixels();
            boolean hasTransparentTexels = animation == null
                    ? hasTransparentTexels(pixels)
                    : animation.hasTransparentTexels();
            TextureEntry texture = new TextureEntry(
                    textureName,
                    frameWidth,
                    frameHeight,
                    pixels,
                    hasTransparentTexels,
                    animation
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
                    pixels,
                    hasTransparentTexels,
                    animation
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
        if (TEXTURE_IDS.containsKey(texture.name())) {
            throw new IllegalArgumentException("texture name already exists: " + texture.name());
        }
        int textureId = TEXTURES.size();
        TEXTURES.add(texture);
        TEXTURE_IDS.put(texture.name(), textureId);
        revision++;
        snapshotGeneration++;
        dirtyTextureIds.add(textureId);
        return textureId;
    }

    private static TextureEntry missingTextureEntry(String requestedName) {
        TextureEntry missing = TEXTURES.get(MISSING_TEXTURE_ID);
        return new TextureEntry(
                requestedName,
                missing.width(),
                missing.height(),
                missing.pixels(),
                missing.hasTransparentTexels(),
                null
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
            return textureId >= 0 && textureId < TEXTURES.size() && TEXTURES.get(textureId).hasTransparentTexels();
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
                    && textureId < TEXTURES.size()
                    && TEXTURES.get(textureId).regionHasAlphaCutoutTexels(uv0, uv1, uv2, uv3);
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

    private static TextureAnimation createTextureAnimation(
            String textureName,
            SpriteContents contents,
            int imageWidth,
            int imageHeight,
            int[] sourceArgb,
            Optional<AnimationMetadataSection> metadata
    ) {
        return createTextureAnimation(
                textureName,
                contents.width(),
                contents.height(),
                imageWidth,
                imageHeight,
                sourceArgb,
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

        int[][] framePixels = new int[frameCapacity][];
        boolean hasTransparentTexels = false;
        for (TextureAnimation.FrameTiming frame : frames) {
            if (framePixels[frame.index()] == null) {
                int[] pixels = copyFramePixels(
                        sourceArgb,
                        imageWidth,
                        imageHeight,
                        frameWidth,
                        frameHeight,
                        frame.index(),
                        frameRowSize
                );
                hasTransparentTexels |= hasTransparentTexels(pixels);
                framePixels[frame.index()] = pixels;
            }
        }
        return new TextureAnimation(textureName, frameWidth, frameHeight, framePixels, frames, hasTransparentTexels);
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

    private static TextureAnimation testAnimation(TestAnimatedTexture texture) {
        List<int[]> frames = texture.rgba8Frames();
        int[][] framePixels = new int[frames.size()][];
        List<TextureAnimation.FrameTiming> timings = new ArrayList<>(frames.size());
        boolean hasTransparentTexels = false;
        for (int index = 0; index < frames.size(); index++) {
            int[] pixels = frames.get(index);
            framePixels[index] = pixels;
            hasTransparentTexels |= hasTransparentTexels(pixels);
            timings.add(new TextureAnimation.FrameTiming(index, texture.frameDurationTicks()));
        }
        return new TextureAnimation(
                texture.name(),
                texture.width(),
                texture.height(),
                framePixels,
                timings,
                hasTransparentTexels
        );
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

    private record ModelFaceKey(int blockStateId, FaceDirection direction) {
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

    private record TextureEntry(
            String name,
            int width,
            int height,
            int[] pixels,
            boolean hasTransparentTexels,
            TextureAnimation animation
    ) {
        private TextureEntry {
            name = Objects.requireNonNull(name, "name");
            pixels = Arrays.copyOf(Objects.requireNonNull(pixels, "pixels"), pixels.length);
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("texture dimensions must be positive");
            }
            if (pixels.length != Math.multiplyExact(width, height)) {
                throw new IllegalArgumentException("texture pixel count does not match dimensions");
            }
        }

        private TextureEntry(String name, int width, int height, int[] pixels, TextureAnimation animation) {
            this(
                    name,
                    width,
                    height,
                    pixels,
                    animation == null ? RtTextureCatalog.hasTransparentTexels(pixels) : animation.hasTransparentTexels(),
                    animation
            );
        }

        @Override
        public int[] pixels() {
            return Arrays.copyOf(pixels, pixels.length);
        }

        private TextureEntry withPixels(int[] replacementPixels) {
            boolean replacementHasTransparentTexels =
                    animation == null ? RtTextureCatalog.hasTransparentTexels(replacementPixels) : hasTransparentTexels;
            return new TextureEntry(name, width, height, replacementPixels, replacementHasTransparentTexels, animation);
        }

        private int pixelCount() {
            return pixels.length;
        }

        private boolean regionHasAlphaCutoutTexels(int uv0, int uv1, int uv2, int uv3) {
            if (!hasTransparentTexels) {
                return false;
            }
            TextureRegion region = TextureRegion.fromPackedUvs(width, height, uv0, uv1, uv2, uv3);
            if (animation != null) {
                return animation.regionHasAlphaCutoutTexels(region);
            }
            return RtTextureCatalog.regionHasAlphaCutoutTexels(pixels, width, region);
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
        private final int[][] framePixels;
        private final List<FrameTiming> frames;
        private final boolean hasTransparentTexels;
        private int frameCursor;
        private int subFrameTicks;

        private TextureAnimation(
                String textureName,
                int frameWidth,
                int frameHeight,
                int[][] framePixels,
                List<FrameTiming> frames,
                boolean hasTransparentTexels
        ) {
            this.textureName = Objects.requireNonNull(textureName, "textureName");
            if (frameWidth <= 0 || frameHeight <= 0) {
                throw new IllegalArgumentException("animation frame dimensions must be positive");
            }
            this.frameWidth = frameWidth;
            this.frameHeight = frameHeight;
            this.framePixels = Arrays.copyOf(Objects.requireNonNull(framePixels, "framePixels"), framePixels.length);
            this.frames = List.copyOf(Objects.requireNonNull(frames, "frames"));
            if (this.frames.size() <= 1) {
                throw new IllegalArgumentException("animated texture requires at least two frames");
            }
            for (FrameTiming frame : this.frames) {
                if (frame.index() >= this.framePixels.length || this.framePixels[frame.index()] == null) {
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
            return framePixels[frames.get(frameCursor).index()];
        }

        private int[] advanceFramePixels() {
            FrameTiming current = frames.get(frameCursor);
            subFrameTicks++;
            if (subFrameTicks < current.durationTicks()) {
                return null;
            }
            subFrameTicks = 0;
            frameCursor = (frameCursor + 1) % frames.size();
            return currentFramePixels();
        }

        private boolean regionHasAlphaCutoutTexels(TextureRegion region) {
            if (!hasTransparentTexels) {
                return false;
            }
            for (FrameTiming frame : frames) {
                if (RtTextureCatalog.regionHasAlphaCutoutTexels(framePixels[frame.index()], frameWidth, region)) {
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

    record FaceTexture(int textureId, int uv0, int uv1, int uv2, int uv3, boolean tinted, int tintIndex, boolean alphaCutout, boolean shade) {
        FaceTexture(int textureId, int uv0, int uv1, int uv2, int uv3, boolean tinted, boolean alphaCutout, boolean shade) {
            this(textureId, uv0, uv1, uv2, uv3, tinted, tinted ? 0 : -1, alphaCutout, shade);
        }

        FaceTexture {
            if (!tinted) {
                tintIndex = -1;
            } else if (tintIndex < 0) {
                tintIndex = 0;
            }
        }

        static FaceTexture missing() {
            return new FaceTexture(
                    MISSING_TEXTURE_ID,
                    packUv16(0.0F, 0.0F),
                    packUv16(1.0F, 0.0F),
                    packUv16(1.0F, 1.0F),
                    packUv16(0.0F, 1.0F),
                    false,
                    -1,
                    false,
                    true
            );
        }
    }

    record ModelQuads(boolean simpleCube, List<ModelQuad> quads) {
        ModelQuads {
            quads = List.copyOf(Objects.requireNonNull(quads, "quads"));
        }

        static ModelQuads generatedFaceFallback() {
            return new ModelQuads(true, List.of());
        }

        boolean usesBakedGeometry() {
            return !simpleCube && !quads.isEmpty();
        }
    }

    record ModelQuad(float[] positions, FaceDirection direction, FaceTexture texture, boolean directionalCull) {
        ModelQuad {
            positions = Arrays.copyOf(Objects.requireNonNull(positions, "positions"), positions.length);
            if (positions.length != QUAD_POSITION_FLOATS) {
                throw new IllegalArgumentException("model quad positions must contain four xyz vertices");
            }
            direction = Objects.requireNonNull(direction, "direction");
            texture = Objects.requireNonNull(texture, "texture");
        }

        @Override
        public float[] positions() {
            return Arrays.copyOf(positions, positions.length);
        }
    }

    public static final class Snapshot {
        private final int[] textureRecords;
        private final int[][] texturePixelSegments;
        private final int texturePixelCount;
        private final long revision;
        private final int hashCode;
        private final Snapshot incrementalBase;
        private final int[] dirtyTextureIds;
        private volatile int[] flattenedTexturePixels;

        public Snapshot(int[] textureRecords, int[] texturePixels, long revision) {
            this(textureRecords, new int[][]{texturePixels}, texturePixels.length, revision, null, new int[]{0}, false);
        }

        private Snapshot(
                int[] textureRecords,
                int[][] texturePixelSegments,
                int texturePixelCount,
                long revision,
                Snapshot incrementalBase,
                int[] dirtyTextureIds,
                boolean ownsArrays
        ) {
            Objects.requireNonNull(textureRecords, "textureRecords");
            Objects.requireNonNull(texturePixelSegments, "texturePixelSegments");
            int[] checkedRecords = ownsArrays ? textureRecords : Arrays.copyOf(textureRecords, textureRecords.length);
            if (checkedRecords.length == 0 || checkedRecords.length % INTS_PER_TEXTURE_RECORD != 0) {
                throw new IllegalArgumentException("textureRecords must contain std430 uvec4 records");
            }
            if (texturePixelSegments.length != checkedRecords.length / INTS_PER_TEXTURE_RECORD || texturePixelCount <= 0) {
                throw new IllegalArgumentException("texturePixels must not be empty");
            }
            if (revision < 0L) {
                throw new IllegalArgumentException("texture revision must not be negative");
            }
            this.textureRecords = checkedRecords;
            this.texturePixelSegments = ownsArrays ? texturePixelSegments : copyPixelSegments(texturePixelSegments);
            this.texturePixelCount = texturePixelCount;
            this.revision = revision;
            this.incrementalBase = incrementalBase;
            this.dirtyTextureIds = Arrays.copyOf(Objects.requireNonNull(dirtyTextureIds, "dirtyTextureIds"), dirtyTextureIds.length);
            this.hashCode = 31 * Arrays.hashCode(checkedRecords) + Long.hashCode(revision);
        }

        private static Snapshot fromOwnedSegments(
                int[] textureRecords,
                int[][] texturePixelSegments,
                int texturePixelCount,
                long revision,
                Snapshot previousSnapshot,
                Set<Integer> dirtyTextureIds
        ) {
            int[] dirtyIds = dirtyTextureIds.stream().mapToInt(Integer::intValue).toArray();
            boolean sameLayout = previousSnapshot != null
                    && previousSnapshot.texturePixelSegments.length == texturePixelSegments.length
                    && previousSnapshot.texturePixelCount == texturePixelCount;
            return new Snapshot(
                    textureRecords,
                    texturePixelSegments,
                    texturePixelCount,
                    revision,
                    sameLayout ? previousSnapshot : null,
                    dirtyIds,
                    true
            );
        }

        public long revision() {
            return revision;
        }

        public int textureCount() {
            return textureRecords.length / INTS_PER_TEXTURE_RECORD;
        }

        public int texturePixelCount() {
            return texturePixelCount;
        }

        public int estimatedBytes() {
            return Math.multiplyExact(textureRecords.length + texturePixelCount, Integer.BYTES);
        }

        public int[] textureRecords() {
            return Arrays.copyOf(textureRecords, textureRecords.length);
        }

        public int[] texturePixels() {
            return Arrays.copyOf(flattenedTexturePixels(), texturePixelCount);
        }

        /**
         * Returns a read-only zero-copy view of this immutable generation.
         * Position and limit belong to the returned view, so consumers may
         * slice it without mutating either the catalog or another consumer.
         */
        public IntBuffer textureRecordBuffer() {
            return IntBuffer.wrap(textureRecords).asReadOnlyBuffer();
        }

        /** See {@link #textureRecordBuffer()} for the ownership contract. */
        public IntBuffer texturePixelBuffer() {
            return IntBuffer.wrap(flattenedTexturePixels()).asReadOnlyBuffer();
        }

        /**
         * Returns immutable texture segments for a GPU upload.  Incremental
         * successors expose only replacement texture arrays; a non-adjacent
         * consumer must request a full generation to preserve correctness.
         */
        public List<PixelSegment> pixelSegmentsForUpload(Snapshot previousSnapshot, boolean forceFullUpload) {
            boolean incremental = !forceFullUpload && incrementalBase == previousSnapshot;
            int[] ids = incremental ? dirtyTextureIds : allTextureIds();
            List<PixelSegment> segments = new ArrayList<>(ids.length);
            for (int textureId : ids) {
                if (textureId < 0 || textureId >= texturePixelSegments.length) {
                    throw new IllegalStateException("dirty texture id is outside this snapshot: " + textureId);
                }
                segments.add(new PixelSegment(
                        IntBuffer.wrap(texturePixelSegments[textureId]).asReadOnlyBuffer(),
                        textureRecords[textureId * INTS_PER_TEXTURE_RECORD]
                ));
            }
            return List.copyOf(segments);
        }

        private int[] flattenedTexturePixels() {
            int[] flattened = flattenedTexturePixels;
            if (flattened != null) {
                return flattened;
            }
            int[] built = new int[texturePixelCount];
            for (int textureId = 0; textureId < texturePixelSegments.length; textureId++) {
                System.arraycopy(texturePixelSegments[textureId], 0, built,
                        textureRecords[textureId * INTS_PER_TEXTURE_RECORD], texturePixelSegments[textureId].length);
            }
            flattenedTexturePixels = built;
            return built;
        }

        private int[] allTextureIds() {
            int[] ids = new int[texturePixelSegments.length];
            for (int index = 0; index < ids.length; index++) {
                ids[index] = index;
            }
            return ids;
        }

        private static int[][] copyPixelSegments(int[][] segments) {
            int[][] copy = new int[segments.length][];
            int pixelCount = 0;
            for (int index = 0; index < segments.length; index++) {
                copy[index] = Arrays.copyOf(Objects.requireNonNull(segments[index], "texture pixel segment"), segments[index].length);
                pixelCount = Math.addExact(pixelCount, copy[index].length);
            }
            return copy;
        }

        public record PixelSegment(IntBuffer pixels, int targetOffsetInts) {
            public PixelSegment {
                pixels = Objects.requireNonNull(pixels, "pixels").asReadOnlyBuffer();
                if (targetOffsetInts < 0) {
                    throw new IllegalArgumentException("targetOffsetInts must not be negative");
                }
            }
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Snapshot that
                    && revision == that.revision
                    && Arrays.equals(textureRecords, that.textureRecords)
                    && texturePixelCount == that.texturePixelCount;
        }

        @Override
        public int hashCode() {
            return hashCode;
        }
    }

    public record AnimationUpdate(
            long animationTicks,
            long revision,
            int animatedTextures,
            int changedTextures,
            int changedPixels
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
        }
    }

    public record TestTexture(String name, int width, int height, int[] rgba8Pixels) {
        public TestTexture {
            name = Objects.requireNonNull(name, "name");
            if (name.isBlank()) {
                throw new IllegalArgumentException("test texture name must not be blank");
            }
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("test texture dimensions must be positive");
            }
            rgba8Pixels = Arrays.copyOf(Objects.requireNonNull(rgba8Pixels, "rgba8Pixels"), rgba8Pixels.length);
            if (rgba8Pixels.length != Math.multiplyExact(width, height)) {
                throw new IllegalArgumentException("test texture pixel count does not match dimensions");
            }
        }

        @Override
        public int[] rgba8Pixels() {
            return Arrays.copyOf(rgba8Pixels, rgba8Pixels.length);
        }
    }

    public record TestAnimatedTexture(
            String name,
            int width,
            int height,
            List<int[]> rgba8Frames,
            int frameDurationTicks
    ) {
        public TestAnimatedTexture {
            name = Objects.requireNonNull(name, "name");
            if (name.isBlank()) {
                throw new IllegalArgumentException("test texture name must not be blank");
            }
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("test texture dimensions must be positive");
            }
            if (frameDurationTicks <= 0) {
                throw new IllegalArgumentException("test animation frame duration must be positive");
            }
            List<int[]> copiedFrames = new ArrayList<>(Objects.requireNonNull(rgba8Frames, "rgba8Frames").size());
            int expectedPixels = Math.multiplyExact(width, height);
            for (int[] frame : rgba8Frames) {
                int[] copied = Arrays.copyOf(Objects.requireNonNull(frame, "animation frame"), frame.length);
                if (copied.length != expectedPixels) {
                    throw new IllegalArgumentException("test animation frame pixel count does not match dimensions");
                }
                copiedFrames.add(copied);
            }
            if (copiedFrames.size() <= 1) {
                throw new IllegalArgumentException("test animated texture requires at least two frames");
            }
            rgba8Frames = List.copyOf(copiedFrames);
        }

        @Override
        public List<int[]> rgba8Frames() {
            List<int[]> copy = new ArrayList<>(rgba8Frames.size());
            for (int[] frame : rgba8Frames) {
                copy.add(Arrays.copyOf(frame, frame.length));
            }
            return List.copyOf(copy);
        }
    }

    static final class KeyedSingleFlight<K> {
        private final ConcurrentHashMap<K, Object> keyLocks = new ConcurrentHashMap<>();

        <T> T run(K key, Supplier<T> action) {
            K checkedKey = Objects.requireNonNull(key, "single-flight key");
            Objects.requireNonNull(action, "single-flight action");
            Object keyLock = keyLocks.computeIfAbsent(checkedKey, ignored -> new Object());
            try {
                synchronized (keyLock) {
                    return action.get();
                }
            } finally {
                keyLocks.remove(checkedKey, keyLock);
            }
        }

        int inFlightKeys() {
            return keyLocks.size();
        }
    }

    public static final class TestTextureScope implements AutoCloseable {
        private final Map<String, Integer> previousTextureIds;
        private final List<TextureEntry> previousTextures;
        private final Map<ModelFaceKey, FaceTexture> previousFaceTextureCache;
        private final Map<Integer, ModelQuads> previousModelQuadCache;
        private final long previousRevision;
        private final long previousAnimationTicks;
        private boolean closed;

        private TestTextureScope(
                Map<String, Integer> previousTextureIds,
                List<TextureEntry> previousTextures,
                Map<ModelFaceKey, FaceTexture> previousFaceTextureCache,
                Map<Integer, ModelQuads> previousModelQuadCache,
                long previousRevision,
                long previousAnimationTicks
        ) {
            this.previousTextureIds = Map.copyOf(previousTextureIds);
            this.previousTextures = List.copyOf(previousTextures);
            this.previousFaceTextureCache = Map.copyOf(previousFaceTextureCache);
            this.previousModelQuadCache = Map.copyOf(previousModelQuadCache);
            this.previousRevision = previousRevision;
            this.previousAnimationTicks = previousAnimationTicks;
        }

        public int textureId(String name) {
            Objects.requireNonNull(name, "name");
            synchronized (LOCK) {
                Integer textureId = TEXTURE_IDS.get(name);
                if (textureId == null) {
                    throw new IllegalArgumentException("unknown scoped test texture: " + name);
                }
                return textureId;
            }
        }

        public void replaceTexturePixels(int textureId, int[] rgba8Pixels) {
            Objects.requireNonNull(rgba8Pixels, "rgba8Pixels");
            synchronized (LOCK) {
                if (closed) {
                    throw new IllegalStateException("test texture scope is already closed");
                }
                if (textureId <= MISSING_TEXTURE_ID || textureId >= TEXTURES.size()) {
                    throw new IllegalArgumentException("unknown scoped test texture id: " + textureId);
                }
                TextureEntry current = TEXTURES.get(textureId);
                TEXTURES.set(textureId, current.withPixels(rgba8Pixels));
                revision++;
                snapshotGeneration++;
                dirtyTextureIds.add(textureId);
            }
        }

        @Override
        public void close() {
            synchronized (LOCK) {
                if (closed) {
                    return;
                }
                closed = true;
                TEXTURE_IDS.clear();
                TEXTURE_IDS.putAll(previousTextureIds);
                TEXTURES.clear();
                TEXTURES.addAll(previousTextures);
                FACE_TEXTURE_CACHE.clear();
                FACE_TEXTURE_CACHE.putAll(previousFaceTextureCache);
                MODEL_QUAD_CACHE.clear();
                MODEL_QUAD_CACHE.putAll(previousModelQuadCache);
                revision = previousRevision;
                animationTicks = previousAnimationTicks;
                snapshotGeneration++;
                dirtyTextureIds.clear();
                for (int textureId = 0; textureId < TEXTURES.size(); textureId++) {
                    dirtyTextureIds.add(textureId);
                }
            }
        }
    }
}

package top.ceroxe.mcvulkanrt.renderer.scene;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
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
import org.joml.Vector3fc;
import top.ceroxe.mcvulkanrt.MCVulkanRT;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Renderer-owned copy of Minecraft terrain sprite data used by the RT closest-hit shader.
 *
 * <p>The important boundary here is ownership: Minecraft objects are inspected only while resolving
 * a face, then discarded. The Vulkan backend receives stable integer records and texels, so resource
 * reload or chunk lifetime bugs cannot leave native code pointing at client objects.</p>
 */
public final class RtTextureCatalog {
    static final int MISSING_TEXTURE_ID = 0;
    static final int INTS_PER_TEXTURE_RECORD = 4;
    static final int TEXTURE_FLAG_HAS_TRANSPARENT_TEXELS = 1;

    private static final Object LOCK = new Object();
    private static final Map<String, Integer> TEXTURE_IDS = new HashMap<>();
    private static final List<TextureEntry> TEXTURES = new ArrayList<>();
    private static final Map<ModelFaceKey, FaceTexture> FACE_TEXTURE_CACHE = new LinkedHashMap<>();
    private static final Map<Integer, ModelQuads> MODEL_QUAD_CACHE = new LinkedHashMap<>();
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

    static {
        synchronized (LOCK) {
            addTextureLocked(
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
        }
    }

    private RtTextureCatalog() {
    }

    static FaceTexture resolveFaceTexture(int blockStateId, FaceDirection direction) {
        Objects.requireNonNull(direction, "direction");
        if (blockStateId < 0) {
            return FaceTexture.missing();
        }
        ModelFaceKey key = new ModelFaceKey(blockStateId, direction);
        synchronized (LOCK) {
            FaceTexture cached = FACE_TEXTURE_CACHE.get(key);
            if (cached != null) {
                return cached;
            }
        }

        FaceTexture resolved = resolveFaceTextureUncached(blockStateId, direction);
        synchronized (LOCK) {
            if (FACE_TEXTURE_CACHE.size() >= MAX_FACE_TEXTURE_CACHE_ENTRIES) {
                FACE_TEXTURE_CACHE.clear();
            }
            FACE_TEXTURE_CACHE.put(key, resolved);
        }
        return resolved;
    }

    static ModelQuads resolveModelQuads(int blockStateId) {
        if (blockStateId < 0) {
            return ModelQuads.generatedFaceFallback();
        }
        synchronized (LOCK) {
            ModelQuads cached = MODEL_QUAD_CACHE.get(blockStateId);
            if (cached != null) {
                return cached;
            }
        }

        ModelQuads resolved = resolveModelQuadsUncached(blockStateId);
        synchronized (LOCK) {
            if (MODEL_QUAD_CACHE.size() >= MAX_MODEL_QUAD_CACHE_ENTRIES) {
                MODEL_QUAD_CACHE.clear();
            }
            MODEL_QUAD_CACHE.put(blockStateId, resolved);
        }
        return resolved;
    }

    public static Snapshot snapshot() {
        synchronized (LOCK) {
            int[] textureRecords = new int[Math.multiplyExact(TEXTURES.size(), INTS_PER_TEXTURE_RECORD)];
            int totalPixels = 0;
            for (TextureEntry texture : TEXTURES) {
                totalPixels = Math.addExact(totalPixels, texture.pixels.length);
            }
            int[] pixels = new int[totalPixels];
            int pixelCursor = 0;
            for (int index = 0; index < TEXTURES.size(); index++) {
                TextureEntry texture = TEXTURES.get(index);
                int recordOffset = index * INTS_PER_TEXTURE_RECORD;
                textureRecords[recordOffset] = pixelCursor;
                textureRecords[recordOffset + 1] = texture.width();
                textureRecords[recordOffset + 2] = texture.height();
                textureRecords[recordOffset + 3] = texture.hasTransparentTexels() ? TEXTURE_FLAG_HAS_TRANSPARENT_TEXELS : 0;
                System.arraycopy(texture.pixels, 0, pixels, pixelCursor, texture.pixels.length);
                pixelCursor = Math.addExact(pixelCursor, texture.pixels.length);
            }
            return new Snapshot(textureRecords, pixels, revision);
        }
    }

    public static TestTextureScope installTestTexturesForSelfTest(List<TestTexture> testTextures) {
        Objects.requireNonNull(testTextures, "testTextures");
        synchronized (LOCK) {
            Map<String, Integer> previousTextureIds = new HashMap<>(TEXTURE_IDS);
            List<TextureEntry> previousTextures = new ArrayList<>(TEXTURES);
            Map<ModelFaceKey, FaceTexture> previousFaceTextureCache = new LinkedHashMap<>(FACE_TEXTURE_CACHE);
            Map<Integer, ModelQuads> previousModelQuadCache = new LinkedHashMap<>(MODEL_QUAD_CACHE);
            long previousRevision = revision;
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
                    previousRevision
            );
        }
    }

    private static FaceTexture resolveFaceTextureUncached(int blockStateId, FaceDirection direction) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getModelManager() == null) {
            return FaceTexture.missing();
        }

        BlockState state = Block.stateById(blockStateId);
        if (state == null) {
            return FaceTexture.missing();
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
                return faceTextureFromQuad(quad, direction);
            }
            return faceTextureFromSprite(model.particleMaterial().sprite(), false);
        } catch (RuntimeException | LinkageError ex) {
            MCVulkanRT.LOGGER.warn(
                    "failed to resolve vanilla texture for blockStateId={}, face={}",
                    blockStateId,
                    direction,
                    ex
            );
            return FaceTexture.missing();
        }
    }

    private static ModelQuads resolveModelQuadsUncached(int blockStateId) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getModelManager() == null) {
            return ModelQuads.generatedFaceFallback();
        }

        BlockState state = Block.stateById(blockStateId);
        if (state == null) {
            return ModelQuads.generatedFaceFallback();
        }

        try {
            BlockStateModel model = minecraft.getModelManager().getBlockStateModelSet().get(state);
            List<BlockStateModelPart> parts = new ArrayList<>(4);
            model.collectParts(RandomSource.create(blockStateId), parts);

            List<ModelQuad> quads = new ArrayList<>();
            int[] directionalQuadCounts = new int[FaceDirection.values().length];
            for (FaceDirection direction : FaceDirection.values()) {
                Direction minecraftDirection = toMinecraftDirection(direction);
                for (BlockStateModelPart part : parts) {
                    for (BakedQuad quad : part.getQuads(minecraftDirection)) {
                        quads.add(modelQuadFromBakedQuad(quad, direction));
                        directionalQuadCounts[direction.ordinal()]++;
                    }
                }
            }

            for (BlockStateModelPart part : parts) {
                for (BakedQuad quad : part.getQuads(null)) {
                    quads.add(modelQuadFromBakedQuad(quad, directionFromQuad(quad)));
                }
            }

            return new ModelQuads(
                    isSimpleCubeModel(quads, directionalQuadCounts),
                    quads
            );
        } catch (RuntimeException | LinkageError ex) {
            MCVulkanRT.LOGGER.warn("failed to resolve vanilla model quads for blockStateId={}", blockStateId, ex);
            return ModelQuads.generatedFaceFallback();
        }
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
                vertexOrderTexture.alphaCutout()
        );
    }

    private static ModelQuad modelQuadFromBakedQuad(BakedQuad quad, FaceDirection direction) {
        return new ModelQuad(
                normalizedQuadPositions(quad),
                direction,
                faceTextureFromQuadVertexOrder(quad)
        );
    }

    private static FaceTexture faceTextureFromQuadVertexOrder(BakedQuad quad) {
        TextureAtlasSprite sprite = quad.materialInfo().sprite();
        int textureId = registerSprite(sprite);
        boolean hasTransparentTexels = textureHasTransparentTexels(textureId);
        return new FaceTexture(
                textureId,
                packLocalUv(quad.packedUV(0), sprite),
                packLocalUv(quad.packedUV(1), sprite),
                packLocalUv(quad.packedUV(2), sprite),
                packLocalUv(quad.packedUV(3), sprite),
                quad.materialInfo().isTinted(),
                materialAlphaCutout(quad.materialInfo(), hasTransparentTexels)
        );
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
        int textureId = registerSprite(sprite);
        return new FaceTexture(
                textureId,
                packUv16(0.0F, 0.0F),
                packUv16(1.0F, 0.0F),
                packUv16(1.0F, 1.0F),
                packUv16(0.0F, 1.0F),
                tinted,
                false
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

        TextureEntry loaded = loadTextureEntry(textureName, contents);
        synchronized (LOCK) {
            Integer existing = TEXTURE_IDS.get(textureName);
            if (existing != null) {
                return existing;
            }
            return addTextureLocked(loaded.name(), loaded.width(), loaded.height(), loaded.pixels());
        }
    }

    private static TextureEntry loadTextureEntry(String textureName, SpriteContents contents) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getResourceManager() == null) {
            return missingTextureEntry(textureName);
        }

        Identifier spriteId = contents.name();
        Identifier textureResource = Identifier.fromNamespaceAndPath(
                spriteId.getNamespace(),
                "textures/" + spriteId.getPath() + ".png"
        );
        Optional<Resource> resource = minecraft.getResourceManager().getResource(textureResource);
        if (resource.isEmpty()) {
            MCVulkanRT.LOGGER.warn("vanilla sprite resource is not available for RT material: {}", textureResource);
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
            int[] pixels = new int[Math.multiplyExact(frameWidth, frameHeight)];
            for (int y = 0; y < frameHeight; y++) {
                int sourceRow = y * image.getWidth();
                int targetRow = y * frameWidth;
                for (int x = 0; x < frameWidth; x++) {
                    pixels[targetRow + x] = argbToRgba8(sourceArgb[sourceRow + x]);
                }
            }
            return new TextureEntry(textureName, frameWidth, frameHeight, pixels, hasTransparentTexels(pixels));
        } catch (IOException | RuntimeException | LinkageError ex) {
            MCVulkanRT.LOGGER.warn("failed to load vanilla sprite pixels for RT material: {}", textureResource, ex);
            return missingTextureEntry(textureName);
        }
    }

    private static int addTextureLocked(String name, int width, int height, int[] pixels) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("texture dimensions must be positive");
        }
        if (pixels.length != Math.multiplyExact(width, height)) {
            throw new IllegalArgumentException("texture pixel count does not match dimensions");
        }
        int textureId = TEXTURES.size();
        TEXTURES.add(new TextureEntry(name, width, height, pixels, hasTransparentTexels(pixels)));
        TEXTURE_IDS.put(name, textureId);
        revision++;
        return textureId;
    }

    private static TextureEntry missingTextureEntry(String requestedName) {
        TextureEntry missing = TEXTURES.get(MISSING_TEXTURE_ID);
        return new TextureEntry(requestedName, missing.width(), missing.height(), missing.pixels, missing.hasTransparentTexels());
    }

    private static boolean textureHasTransparentTexels(int textureId) {
        synchronized (LOCK) {
            return textureId >= 0 && textureId < TEXTURES.size() && TEXTURES.get(textureId).hasTransparentTexels();
        }
    }

    private static boolean materialAlphaCutout(BakedQuad.MaterialInfo materialInfo, boolean hasTransparentTexels) {
        return materialInfo != null && materialAlphaCutout(materialInfo.layer(), hasTransparentTexels);
    }

    static boolean materialAlphaCutout(ChunkSectionLayer layer, boolean hasTransparentTexels) {
        return layer == ChunkSectionLayer.CUTOUT && hasTransparentTexels;
    }

    private static boolean hasTransparentTexels(int[] pixels) {
        for (int pixel : pixels) {
            if (((pixel >>> 24) & 0xFF) < 255) {
                return true;
            }
        }
        return false;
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

    private record TextureEntry(String name, int width, int height, int[] pixels, boolean hasTransparentTexels) {
        private TextureEntry {
            name = Objects.requireNonNull(name, "name");
            pixels = Arrays.copyOf(Objects.requireNonNull(pixels, "pixels"), pixels.length);
        }

        @Override
        public int[] pixels() {
            return Arrays.copyOf(pixels, pixels.length);
        }
    }

    record FaceTexture(int textureId, int uv0, int uv1, int uv2, int uv3, boolean tinted, boolean alphaCutout) {
        static FaceTexture missing() {
            return new FaceTexture(
                    MISSING_TEXTURE_ID,
                    packUv16(0.0F, 0.0F),
                    packUv16(1.0F, 0.0F),
                    packUv16(1.0F, 1.0F),
                    packUv16(0.0F, 1.0F),
                    false,
                    false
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

    record ModelQuad(float[] positions, FaceDirection direction, FaceTexture texture) {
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

    public record Snapshot(int[] textureRecords, int[] texturePixels, long revision) {
        public Snapshot {
            textureRecords = Arrays.copyOf(Objects.requireNonNull(textureRecords, "textureRecords"), textureRecords.length);
            texturePixels = Arrays.copyOf(Objects.requireNonNull(texturePixels, "texturePixels"), texturePixels.length);
            if (textureRecords.length == 0 || textureRecords.length % INTS_PER_TEXTURE_RECORD != 0) {
                throw new IllegalArgumentException("textureRecords must contain std430 uvec4 records");
            }
            if (texturePixels.length == 0) {
                throw new IllegalArgumentException("texturePixels must not be empty");
            }
        }

        public int textureCount() {
            return textureRecords.length / INTS_PER_TEXTURE_RECORD;
        }

        public int texturePixelCount() {
            return texturePixels.length;
        }

        public int estimatedBytes() {
            return Math.multiplyExact(textureRecords.length + texturePixels.length, Integer.BYTES);
        }

        @Override
        public int[] textureRecords() {
            return Arrays.copyOf(textureRecords, textureRecords.length);
        }

        @Override
        public int[] texturePixels() {
            return Arrays.copyOf(texturePixels, texturePixels.length);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Snapshot that
                    && revision == that.revision
                    && Arrays.equals(textureRecords, that.textureRecords)
                    && Arrays.equals(texturePixels, that.texturePixels);
        }

        @Override
        public int hashCode() {
            int result = Arrays.hashCode(textureRecords);
            result = 31 * result + Arrays.hashCode(texturePixels);
            result = 31 * result + Long.hashCode(revision);
            return result;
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

    public static final class TestTextureScope implements AutoCloseable {
        private final Map<String, Integer> previousTextureIds;
        private final List<TextureEntry> previousTextures;
        private final Map<ModelFaceKey, FaceTexture> previousFaceTextureCache;
        private final Map<Integer, ModelQuads> previousModelQuadCache;
        private final long previousRevision;
        private boolean closed;

        private TestTextureScope(
                Map<String, Integer> previousTextureIds,
                List<TextureEntry> previousTextures,
                Map<ModelFaceKey, FaceTexture> previousFaceTextureCache,
                Map<Integer, ModelQuads> previousModelQuadCache,
                long previousRevision
        ) {
            this.previousTextureIds = Map.copyOf(previousTextureIds);
            this.previousTextures = List.copyOf(previousTextures);
            this.previousFaceTextureCache = Map.copyOf(previousFaceTextureCache);
            this.previousModelQuadCache = Map.copyOf(previousModelQuadCache);
            this.previousRevision = previousRevision;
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
            }
        }
    }
}

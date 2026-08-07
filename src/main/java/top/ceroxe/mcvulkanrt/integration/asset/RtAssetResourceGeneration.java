package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.client.resources.model.ModelBakery;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.TextureAsset;

import java.util.Objects;
import java.util.HashMap;
import java.util.Set;
import java.util.Map;

/** One fully detached, immutable model/texture generation published atomically after reload. */
public final class RtAssetResourceGeneration {
    public static final int MAX_TINTS_PER_BLOCK = 4;
    private static final String ENTITY_SHADOW_TEXTURE_KEY =
            "minecraft:textures/misc/shadow.png";
    private static final String[] BREAKING_TEXTURE_KEYS = createBreakingTextureKeys();
    private static final RtAssetResourceGeneration UNAVAILABLE = new RtAssetResourceGeneration(
            0L, new RtResolvedModel[0], new BlockState[0], new RtResolvedPart[0],
            new int[0][], new RtResolvedFluidModel[0],
            new TextureAsset[0], new MaterialAsset[0], 0L, 0L
    );

    private final long generation;
    private final RtResolvedModel[] modelsByBlockStateId;
    private final BlockState[] blockStatesById;
    private final RtResolvedPart[] parts;
    private final int[][] tintIndicesByBlockStateId;
    private final int[] requirementMasksByBlockStateId;
    private final int[] requiredRequirementMasksByBlockStateId;
    private final RtResolvedFluidModel[] fluidModelsByStateId;
    private final TextureAsset[] textures;
    private final MaterialAsset[] materials;
    private final Map<String, TextureAsset> texturesByLogicalKey;
    private final RtAnimatedTextureTimeline[] animatedTextures;
    private final long retainedPixelBytes;
    private final long buildNanos;
    private final long referenceClosureFingerprint;

    RtAssetResourceGeneration(
            long generation,
            RtResolvedModel[] modelsByBlockStateId,
            BlockState[] blockStatesById,
            RtResolvedPart[] parts,
            int[][] tintIndicesByBlockStateId,
            RtResolvedFluidModel[] fluidModelsByStateId,
            TextureAsset[] textures,
            MaterialAsset[] materials,
            long retainedPixelBytes,
            long buildNanos
    ) {
        this(generation, modelsByBlockStateId, blockStatesById, parts,
                tintIndicesByBlockStateId, fluidModelsByStateId, textures, materials,
                new RtAnimatedTextureTimeline[0], new String[0], Set.of(), retainedPixelBytes, buildNanos);
    }

    RtAssetResourceGeneration(
            long generation,
            RtResolvedModel[] modelsByBlockStateId,
            BlockState[] blockStatesById,
            RtResolvedPart[] parts,
            int[][] tintIndicesByBlockStateId,
            RtResolvedFluidModel[] fluidModelsByStateId,
            TextureAsset[] textures,
            MaterialAsset[] materials,
            RtAnimatedTextureTimeline[] animatedTextures,
            long retainedPixelBytes,
            long buildNanos
    ) {
        this(generation, modelsByBlockStateId, blockStatesById, parts,
                tintIndicesByBlockStateId, fluidModelsByStateId, textures, materials,
                animatedTextures, new String[0], Set.of(), retainedPixelBytes, buildNanos);
    }

    RtAssetResourceGeneration(
            long generation,
            RtResolvedModel[] modelsByBlockStateId,
            BlockState[] blockStatesById,
            RtResolvedPart[] parts,
            int[][] tintIndicesByBlockStateId,
            RtResolvedFluidModel[] fluidModelsByStateId,
            TextureAsset[] textures,
            MaterialAsset[] materials,
            RtAnimatedTextureTimeline[] animatedTextures,
            String[] textureLogicalKeys,
            long retainedPixelBytes,
            long buildNanos
    ) {
        this(generation, modelsByBlockStateId, blockStatesById, parts,
                tintIndicesByBlockStateId, fluidModelsByStateId, textures, materials,
                animatedTextures, textureLogicalKeys, Set.of(), retainedPixelBytes, buildNanos);
    }

    RtAssetResourceGeneration(
            long generation,
            RtResolvedModel[] modelsByBlockStateId,
            BlockState[] blockStatesById,
            RtResolvedPart[] parts,
            int[][] tintIndicesByBlockStateId,
            RtResolvedFluidModel[] fluidModelsByStateId,
            TextureAsset[] textures,
            MaterialAsset[] materials,
            RtAnimatedTextureTimeline[] animatedTextures,
            String[] textureLogicalKeys,
            Set<Long> runtimeTextureOwners,
            long retainedPixelBytes,
            long buildNanos
    ) {
        if (generation < 0L || retainedPixelBytes < 0L || buildNanos < 0L) {
            throw new IllegalArgumentException("resource generation metrics must be non-negative");
        }
        this.generation = generation;
        this.modelsByBlockStateId = checkedCopy(modelsByBlockStateId, "modelsByBlockStateId");
        this.blockStatesById = checkedCopy(blockStatesById, "blockStatesById");
        if (this.modelsByBlockStateId.length != this.blockStatesById.length) {
            throw new IllegalArgumentException("block state and resolved model tables must align");
        }
        this.parts = checkedCopy(parts, "parts");
        Objects.requireNonNull(tintIndicesByBlockStateId, "tintIndicesByBlockStateId");
        if (tintIndicesByBlockStateId.length != this.modelsByBlockStateId.length) {
            throw new IllegalArgumentException("block state and tint index tables must align");
        }
        this.tintIndicesByBlockStateId = new int[tintIndicesByBlockStateId.length][];
        requirementMasksByBlockStateId = new int[tintIndicesByBlockStateId.length];
        requiredRequirementMasksByBlockStateId = new int[tintIndicesByBlockStateId.length];
        for (int index = 0; index < tintIndicesByBlockStateId.length; index++) {
            int[] source = Objects.requireNonNull(tintIndicesByBlockStateId[index], "tint indices");
            if (source.length > MAX_TINTS_PER_BLOCK) {
                throw new IllegalArgumentException("a block state exceeds the fixed tint-slot bound");
            }
            requirementMasksByBlockStateId[index] =
                    this.modelsByBlockStateId[index].possibleRequirements(this);
            requiredRequirementMasksByBlockStateId[index] =
                    this.modelsByBlockStateId[index].requiredRequirements(this);
            RtSectionAssetRequirements.requireKnown(requirementMasksByBlockStateId[index]);
            RtSectionAssetRequirements.requireKnown(requiredRequirementMasksByBlockStateId[index]);
            if ((requiredRequirementMasksByBlockStateId[index]
                    & ~requirementMasksByBlockStateId[index]) != 0) {
                throw new IllegalStateException("required model features exceed possible features");
            }
            this.tintIndicesByBlockStateId[index] = source.clone();
            int previous = -1;
            for (int tintIndex : source) {
                if (tintIndex < 0 || tintIndex <= previous) {
                    throw new IllegalArgumentException("tint indices must be sorted, unique and non-negative");
                }
                previous = tintIndex;
            }
        }
        this.fluidModelsByStateId = checkedCopy(fluidModelsByStateId, "fluidModelsByStateId");
        this.textures = checkedCopy(textures, "textures");
        this.materials = checkedCopy(materials, "materials");
        this.animatedTextures = checkedCopy(animatedTextures, "animatedTextures");
        Objects.requireNonNull(runtimeTextureOwners, "runtimeTextureOwners");
        for (Long textureId : runtimeTextureOwners) {
            if (textureId == null || textureId < 0L) {
                throw new IllegalArgumentException("runtime texture owner IDs must be non-negative");
            }
        }
        Objects.requireNonNull(textureLogicalKeys, "textureLogicalKeys");
        if (textureLogicalKeys.length != 0
                && textureLogicalKeys.length != this.textures.length) {
            throw new IllegalArgumentException("texture logical keys must align with textures");
        }
        HashMap<String, TextureAsset> logicalTextures = new HashMap<>();
        for (int index = 0; index < textureLogicalKeys.length; index++) {
            String key = Objects.requireNonNull(textureLogicalKeys[index],
                    "textureLogicalKeys element");
            if (logicalTextures.put(key, this.textures[index]) != null) {
                throw new IllegalArgumentException("duplicate texture logical key");
            }
        }
        texturesByLogicalKey = Map.copyOf(logicalTextures);
        referenceClosureFingerprint = RtAssetReferenceClosure.validate(
                this.parts, this.fluidModelsByStateId, this.textures, this.materials,
                runtimeTextureOwners
        );
        this.retainedPixelBytes = retainedPixelBytes;
        this.buildNanos = buildNanos;
    }

    public static RtAssetResourceGeneration unavailable() {
        return UNAVAILABLE;
    }

    public long generation() {
        return generation;
    }

    public boolean available() {
        return generation > 0L;
    }

    public int blockStateCount() {
        return modelsByBlockStateId.length;
    }

    public int partCount() {
        return parts.length;
    }

    public int textureCount() {
        return textures.length;
    }

    public int materialCount() {
        return materials.length;
    }

    int animatedTextureCount() {
        return animatedTextures.length;
    }

    RtAnimatedTextureTimeline animatedTexture(int index) {
        return animatedTextures[index];
    }

    public int fluidStateCount() {
        return fluidModelsByStateId.length;
    }

    public RtResolvedFluidModel fluidModel(int fluidStateId) {
        if (fluidStateId < 0 || fluidStateId >= fluidModelsByStateId.length) return null;
        return fluidModelsByStateId[fluidStateId];
    }

    public long retainedPixelBytes() {
        return retainedPixelBytes;
    }

    public long buildNanos() {
        return buildNanos;
    }

    public long referenceClosureFingerprint() {
        return referenceClosureFingerprint;
    }

    public TextureAsset texture(int index) {
        return textures[index];
    }

    /** Exact generation-local lookup shared by Section, actor and transient material compilers. */
    public TextureAsset textureByLogicalKey(String logicalKey) {
        return logicalKey == null ? null : texturesByLogicalKey.get(logicalKey);
    }

    /** Exact generation-local standalone texture used by vanilla's entity shadow pass. */
    public TextureAsset entityShadowTexture() {
        return texturesByLogicalKey.get(ENTITY_SHADOW_TEXTURE_KEY);
    }

    /** Exact generation-local standalone destroy-stage texture; never performs resource I/O. */
    public TextureAsset breakingTexture(int progress) {
        return progress < 0 || progress >= BREAKING_TEXTURE_KEYS.length
                ? null : texturesByLogicalKey.get(BREAKING_TEXTURE_KEYS[progress]);
    }

    public MaterialAsset material(int index) {
        return materials[index];
    }

    public RtResolvedModel model(int blockStateId) {
        if (blockStateId < 0 || blockStateId >= modelsByBlockStateId.length) return null;
        return modelsByBlockStateId[blockStateId];
    }

    /** True only when the generation contains the exact registry state at this numeric ID. */
    public boolean containsBlockState(int blockStateId) {
        if (blockStateId < 0 || blockStateId >= blockStatesById.length
                || modelsByBlockStateId[blockStateId] == null) return false;
        BlockState state = blockStatesById[blockStateId];
        return state != null && Block.getId(state) == blockStateId;
    }

    /** Mirrors vanilla's block-breaking visibility gate without consulting live world state. */
    public boolean isModelBlockState(int blockStateId) {
        return containsBlockState(blockStateId)
                && blockStatesById[blockStateId].getRenderShape() == RenderShape.MODEL;
    }

    public RtResolvedPart part(int partId) {
        if (partId < 0 || partId >= parts.length) throw new IndexOutOfBoundsException(partId);
        return parts[partId];
    }

    public int tintIndexCount(int blockStateId) {
        if (blockStateId < 0 || blockStateId >= tintIndicesByBlockStateId.length) return 0;
        return tintIndicesByBlockStateId[blockStateId].length;
    }

    public int tintIndex(int blockStateId, int offset) {
        if (blockStateId < 0 || blockStateId >= tintIndicesByBlockStateId.length) {
            throw new IndexOutOfBoundsException("blockStateId");
        }
        return tintIndicesByBlockStateId[blockStateId][offset];
    }

    public int possibleRequirements(int blockStateId) {
        if (blockStateId < 0 || blockStateId >= requirementMasksByBlockStateId.length) {
            throw new IndexOutOfBoundsException("blockStateId");
        }
        return requirementMasksByBlockStateId[blockStateId];
    }

    public int requiredRequirements(int blockStateId) {
        if (blockStateId < 0 || blockStateId >= requiredRequirementMasksByBlockStateId.length) {
            throw new IndexOutOfBoundsException("blockStateId");
        }
        return requiredRequirementMasksByBlockStateId[blockStateId];
    }

    BlockState rawBlockState(int blockStateId) {
        if (blockStateId < 0 || blockStateId >= blockStatesById.length) return null;
        return blockStatesById[blockStateId];
    }

    TextureAsset[] rawTextures() {
        return textures;
    }

    MaterialAsset[] rawMaterials() {
        return materials;
    }

    private static String[] createBreakingTextureKeys() {
        String[] keys = new String[ModelBakery.DESTROY_STAGE_COUNT];
        for (int progress = 0; progress < keys.length; progress++) {
            keys[progress] = "minecraft:textures/block/destroy_stage_" + progress + ".png";
        }
        return keys;
    }

    private static <T> T[] checkedCopy(T[] values, String name) {
        T[] copy = Objects.requireNonNull(values, name).clone();
        for (T value : copy) Objects.requireNonNull(value, name + " element");
        return copy;
    }
}

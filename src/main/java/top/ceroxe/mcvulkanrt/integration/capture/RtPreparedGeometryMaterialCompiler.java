package top.ceroxe.mcvulkanrt.integration.capture;

import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import java.util.Arrays;
import net.minecraft.client.renderer.texture.TextureAtlas;
import top.ceroxe.mcvulkanrt.integration.asset.RtStableAssetIdLedger;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.TextureAsset;

/** Worker-owned material compiler for final vanilla-prepared triangle batches. */
final class RtPreparedGeometryMaterialCompiler implements AutoCloseable {
    private static final int CAPACITY = 1 << 16;
    private static final Object NO_TEXTURE_SOURCE = new Object();

    private final RtPreparedTextureCompiler standaloneTextures =
            new RtPreparedTextureCompiler();
    private final MaterialAsset[] materials = new MaterialAsset[CAPACITY];
    private final TextureAsset[] textures = new TextureAsset[CAPACITY];
    private final Object[] textureSources = new Object[CAPACITY];
    private final boolean[] emitTextures = new boolean[CAPACITY];
    private long generation;
    private boolean closed;

    Result resolve(RtPreparedMaterialDefinition definition) {
        if (closed) return Result.blocked("prepared material compiler is closed");
        if (definition == null || definition.materialOrdinal() < 0
                || definition.materialOrdinal() >= CAPACITY) {
            return Result.blocked("prepared material identity is outside the bounded catalog");
        }
        activate(definition.resourceGeneration());
        if (definition.dissolve()) {
            return Result.skipped("dissolve requires vanilla post-world replay");
        }
        if (definition.blendMode() == RtPreparedBlendMode.OUTLINE_BLIT
                || definition.blendMode() == RtPreparedBlendMode.INVERT) {
            return Result.skipped("display-space blend requires vanilla post-world replay");
        }
        if (definition.blendMode() == RtPreparedBlendMode.UNSUPPORTED) {
            return Result.blocked("unclassified vanilla blend function");
        }

        TextureResult resolvedTexture = resolveTexture(definition);
        if (resolvedTexture.status == TextureStatus.PENDING) {
            return Result.pending(resolvedTexture.detail);
        }
        if (resolvedTexture.status == TextureStatus.BLOCKED) {
            return Result.blocked(resolvedTexture.detail);
        }
        int slot = definition.materialOrdinal();
        if (materials[slot] != null && textureSources[slot] == resolvedTexture.source) {
            return Result.ready(materials[slot], textures[slot], emitTextures[slot], false);
        }

        TextureAsset texture = resolvedTexture.texture;
        long materialId = RtStableAssetIdLedger.preparedMaterial(slot + 1);
        MaterialAsset.Builder builder = MaterialAsset.builder(materialId)
                .baseColorRgba8(0xffff_ffff)
                .doubleSided(!definition.cull())
                .shadingModel(definition.useLightmap()
                        ? MaterialAsset.ShadingModel.LIGHTMAP_MODULATED
                        : MaterialAsset.ShadingModel.PHYSICALLY_BASED);
        if (texture != null) builder.baseColorTexture(texture);
        if (definition.alphaCutoutThreshold() >= 0.0F) {
            builder.blendMode(MaterialAsset.BlendMode.MASKED)
                    .alphaCutoff(definition.alphaCutoutThreshold());
        } else if (definition.blendMode() != RtPreparedBlendMode.OPAQUE) {
            builder.blendMode(MaterialAsset.BlendMode.TRANSLUCENT);
        } else {
            builder.blendMode(MaterialAsset.BlendMode.OPAQUE);
        }
        if (definition.emissive() || isAdditive(definition.blendMode())) {
            if (texture == null) builder.emissive(0xffff_ffff, 1.0F);
            else builder.emissive(texture, 0xffff_ffff, 1.0F);
        }
        MaterialAsset material = builder.build();
        materials[slot] = material;
        textures[slot] = texture;
        textureSources[slot] = resolvedTexture.source;
        emitTextures[slot] = resolvedTexture.emit;
        return Result.ready(material, texture, resolvedTexture.emit, true);
    }

    long generation() {
        return generation;
    }

    void reset() {
        generation = 0L;
        Arrays.fill(materials, null);
        Arrays.fill(textures, null);
        Arrays.fill(textureSources, null);
        Arrays.fill(emitTextures, false);
        standaloneTextures.reset();
    }

    private TextureResult resolveTexture(RtPreparedMaterialDefinition definition) {
        String location = definition.primaryTextureLocation();
        if (location == null) return TextureResult.noTexture();
        RtResolvedTexture atlas = RtVanillaAtlasPayloadCapture.latest(location);
        if (atlas != null) {
            Sampler sampler = sampler(definition.sampler());
            if (sampler == null) {
                return TextureResult.blocked("prepared atlas sampler is outside the API contract");
            }
            TextureAsset texture = TextureAsset.wrapImmutableDirect(
                    atlas.textureId(), atlas.width(), atlas.height(), TextureAsset.ColorSpace.SRGB,
                    sampler.addressU, sampler.addressV, sampler.filter,
                    atlas.mipLevelCount(), atlas.rgba8());
            boolean sharedTerrain = TextureAtlas.LOCATION_BLOCKS.toString().equals(location);
            return TextureResult.ready(texture, atlas, !sharedTerrain);
        }
        // Generated atlas identifiers cannot be decoded from the resource manager. Waiting keeps
        // startup ordering explicit and prevents a deterministic fake texture from escaping.
        if (location.contains("textures/atlas/")) {
            return TextureResult.pending(
                    "prepared atlas publication is not ready location=" + location
                            + " published=" + RtVanillaAtlasPayloadCapture.availableLocations()
            );
        }
        RtPreparedTextureCompiler.Result standalone = standaloneTextures.resolve(definition);
        return switch (standalone.status()) {
            case NO_TEXTURE -> TextureResult.noTexture();
            case READY -> TextureResult.ready(
                    standalone.texture(), standalone.texture(), true
            );
            case PENDING -> TextureResult.pending(standalone.detail());
            case BLOCKED -> TextureResult.blocked(standalone.detail());
        };
    }

    private void activate(long candidateGeneration) {
        if (candidateGeneration == generation) return;
        if (candidateGeneration <= 0L || (generation != 0L && candidateGeneration < generation)) {
            throw new IllegalArgumentException("prepared material generation regressed");
        }
        generation = candidateGeneration;
        Arrays.fill(materials, null);
        Arrays.fill(textures, null);
        Arrays.fill(textureSources, null);
        Arrays.fill(emitTextures, false);
    }

    private static Sampler sampler(RtPreparedSampler definition) {
        if (!definition.override()) {
            return new Sampler(
                    TextureAsset.AddressMode.CLAMP_TO_EDGE,
                    TextureAsset.AddressMode.CLAMP_TO_EDGE,
                    TextureAsset.Filter.NEAREST
            );
        }
        AddressMode[] addresses = AddressMode.values();
        FilterMode[] filters = FilterMode.values();
        if (definition.addressUOrdinal() >= addresses.length
                || definition.addressVOrdinal() >= addresses.length
                || definition.minFilterOrdinal() >= filters.length
                || definition.magFilterOrdinal() >= filters.length
                || definition.minFilterOrdinal() != definition.magFilterOrdinal()
                || definition.maximumAnisotropy() != 1) {
            return null;
        }
        return new Sampler(
                switch (addresses[definition.addressUOrdinal()]) {
                    case REPEAT -> TextureAsset.AddressMode.REPEAT;
                    case CLAMP_TO_EDGE -> TextureAsset.AddressMode.CLAMP_TO_EDGE;
                },
                switch (addresses[definition.addressVOrdinal()]) {
                    case REPEAT -> TextureAsset.AddressMode.REPEAT;
                    case CLAMP_TO_EDGE -> TextureAsset.AddressMode.CLAMP_TO_EDGE;
                },
                switch (filters[definition.minFilterOrdinal()]) {
                    case NEAREST -> TextureAsset.Filter.NEAREST;
                    case LINEAR -> TextureAsset.Filter.LINEAR;
                }
        );
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        standaloneTextures.close();
        Arrays.fill(materials, null);
        Arrays.fill(textures, null);
        Arrays.fill(textureSources, null);
        Arrays.fill(emitTextures, false);
    }

    private static boolean isAdditive(RtPreparedBlendMode mode) {
        return mode == RtPreparedBlendMode.ADDITIVE || mode == RtPreparedBlendMode.LIGHTNING
                || mode == RtPreparedBlendMode.GLINT;
    }

    record Result(
            Status status,
            MaterialAsset material,
            TextureAsset texture,
            boolean emitTexture,
            boolean changed,
            String detail
    ) {
        static Result ready(
                MaterialAsset material,
                TextureAsset texture,
                boolean emitTexture,
                boolean changed
        ) {
            return new Result(Status.READY, material, texture, emitTexture, changed, "ready");
        }

        static Result pending(String detail) {
            return new Result(Status.PENDING, null, null, false, false, detail);
        }

        static Result skipped(String detail) {
            return new Result(Status.SKIPPED, null, null, false, false, detail);
        }

        static Result blocked(String detail) {
            return new Result(Status.BLOCKED, null, null, false, false, detail);
        }
    }

    enum Status { READY, PENDING, SKIPPED, BLOCKED }
    private enum TextureStatus { READY, PENDING, BLOCKED }

    private record TextureResult(
            TextureStatus status,
            TextureAsset texture,
            Object source,
            boolean emit,
            String detail
    ) {
        static TextureResult noTexture() {
            return new TextureResult(
                    TextureStatus.READY, null, NO_TEXTURE_SOURCE, false, "no texture"
            );
        }

        static TextureResult ready(TextureAsset texture, Object source, boolean emit) {
            return new TextureResult(TextureStatus.READY, texture, source, emit, "ready");
        }

        static TextureResult pending(String detail) {
            return new TextureResult(TextureStatus.PENDING, null, null, false, detail);
        }

        static TextureResult blocked(String detail) {
            return new TextureResult(TextureStatus.BLOCKED, null, null, false, detail);
        }
    }

    private record Sampler(
            TextureAsset.AddressMode addressU,
            TextureAsset.AddressMode addressV,
            TextureAsset.Filter filter
    ) { }
}

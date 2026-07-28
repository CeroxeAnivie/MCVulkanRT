package top.ceroxe.mcvulkanrt.integration.actor;

import net.minecraft.client.renderer.texture.OverlayTexture;
import top.ceroxe.mcvulkanrt.integration.asset.RtStableAssetIdLedger;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.TextureAsset;

import java.util.Arrays;
import java.util.Objects;

/** Generation-scoped material variants; the steady lookup path is primitive and allocation-free. */
public final class RtActorMaterialCompiler implements AutoCloseable {
    private static final int TABLE_CAPACITY = 1 << 17;
    private static final int TABLE_MASK = TABLE_CAPACITY - 1;
    private static final int MAX_MATERIALS = 1 << 16;
    private static final Status[] STATUS_VALUES = Status.values();

    private final long[] generations = new long[TABLE_CAPACITY];
    private final int[] renderTypeIds = new int[TABLE_CAPACITY];
    private final int[] spriteIds = new int[TABLE_CAPACITY];
    private final int[] tints = new int[TABLE_CAPACITY];
    private final int[] overlays = new int[TABLE_CAPACITY];
    private final int[] materialOrdinals = new int[TABLE_CAPACITY];
    private final byte[] states = new byte[TABLE_CAPACITY];
    private final MaterialAsset[] materials = new MaterialAsset[TABLE_CAPACITY];
    private final RtActorTextureCompiler textures;

    private long activeGeneration;
    private int size;
    private long requests;
    private int ready;
    private long pendingTextures;
    private long unsupported;
    private boolean closed;

    public RtActorMaterialCompiler() {
        this(new RtActorTextureCompiler());
    }

    RtActorMaterialCompiler(RtActorTextureCompiler textures) {
        this.textures = Objects.requireNonNull(textures, "textures");
    }

    public Status request(
            RtActorRenderTypeDefinition renderType,
            RtActorSpriteDefinition sprite,
            int tint,
            int overlay
    ) {
        Objects.requireNonNull(renderType, "renderType");
        if (closed) return Status.CLOSED;
        if (!activate(renderType.resourceGeneration())) return Status.STALE_GENERATION;
        if (sprite != null && sprite.resourceGeneration() != activeGeneration) {
            return Status.STALE_GENERATION;
        }
        int effectiveOverlay = effectiveOverlay(renderType, overlay);
        int spriteId = sprite == null ? -1 : sprite.spriteId();
        int slot = find(activeGeneration, renderType.renderTypeId(), spriteId, tint, effectiveOverlay);
        Status existing = state(slot);
        if (existing != null) {
            if (existing == Status.PENDING_TEXTURE) {
                return finishPending(slot, renderType, sprite, tint);
            }
            return existing;
        }
        if (size == MAX_MATERIALS) return Status.CAPACITY_EXHAUSTED;
        generations[slot] = activeGeneration;
        renderTypeIds[slot] = renderType.renderTypeId();
        spriteIds[slot] = spriteId;
        tints[slot] = tint;
        overlays[slot] = effectiveOverlay;
        size++;
        materialOrdinals[slot] = size;
        requests++;

        Status semantic = semanticStatus(renderType, effectiveOverlay);
        if (semantic != null) {
            setState(slot, semantic);
            unsupported++;
            return semantic;
        }
        RtActorTextureCompiler.Status textureStatus = textures.request(renderType, sprite);
        if (textureStatus == RtActorTextureCompiler.Status.PENDING
                || textureStatus == RtActorTextureCompiler.Status.BACKPRESSURE) {
            setState(slot, Status.PENDING_TEXTURE);
            pendingTextures++;
            return Status.PENDING_TEXTURE;
        }
        if (textureStatus != RtActorTextureCompiler.Status.READY
                && textureStatus != RtActorTextureCompiler.Status.NO_TEXTURE) {
            Status mapped = textureFailure(textureStatus);
            setState(slot, mapped);
            unsupported++;
            return mapped;
        }
        TextureAsset texture = textureStatus == RtActorTextureCompiler.Status.READY
                ? textures.texture(renderType, sprite) : null;
        if (textureStatus == RtActorTextureCompiler.Status.READY && texture == null) {
            setState(slot, Status.TEXTURE_FAILURE);
            unsupported++;
            return Status.TEXTURE_FAILURE;
        }
        return build(slot, renderType, tint, texture);
    }

    public MaterialAsset material(
            RtActorRenderTypeDefinition renderType,
            RtActorSpriteDefinition sprite,
            int tint,
            int overlay
    ) {
        if (renderType == null || renderType.resourceGeneration() != activeGeneration) return null;
        int spriteId = sprite == null ? -1 : sprite.spriteId();
        int slot = find(
                activeGeneration, renderType.renderTypeId(), spriteId, tint,
                effectiveOverlay(renderType, overlay)
        );
        return state(slot) == Status.READY ? materials[slot] : null;
    }

    public TextureAsset textureById(long textureId) {
        return textures.textureById(textureId);
    }

    public Snapshot snapshot() {
        RtActorTextureCompiler.Snapshot textureSnapshot = textures.snapshot();
        int pending = 0;
        int failures = 0;
        for (byte state : states) {
            if (state == encode(Status.PENDING_TEXTURE)) pending++;
            else if (state != 0 && state != encode(Status.READY)) failures++;
        }
        return new Snapshot(
                activeGeneration, size, pending, ready, failures,
                requests, pendingTextures, unsupported, closed, textureSnapshot
        );
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        textures.close();
        clearTable();
    }

    private Status finishPending(
            int slot,
            RtActorRenderTypeDefinition renderType,
            RtActorSpriteDefinition sprite,
            int tint
    ) {
        RtActorTextureCompiler.Status textureStatus = textures.request(renderType, sprite);
        if (textureStatus == RtActorTextureCompiler.Status.PENDING
                || textureStatus == RtActorTextureCompiler.Status.BACKPRESSURE) {
            return Status.PENDING_TEXTURE;
        }
        if (textureStatus != RtActorTextureCompiler.Status.READY) {
            resolvePendingTexture();
            Status mapped = textureFailure(textureStatus);
            setState(slot, mapped);
            unsupported++;
            return mapped;
        }
        TextureAsset texture = textures.texture(renderType, sprite);
        if (texture == null) {
            resolvePendingTexture();
            setState(slot, Status.TEXTURE_FAILURE);
            unsupported++;
            return Status.TEXTURE_FAILURE;
        }
        resolvePendingTexture();
        return build(slot, renderType, tint, texture);
    }

    private Status build(
            int slot,
            RtActorRenderTypeDefinition renderType,
            int tint,
            TextureAsset texture
    ) {
        long materialId = RtStableAssetIdLedger.actorMaterial(materialOrdinals[slot]);
        int rgba8 = tint == -1 ? 0xffff_ffff : argbToRgba8(tint);
        MaterialAsset.Builder builder = MaterialAsset.builder(materialId)
                .baseColorRgba8(renderType.emissive() ? rgba8 & 0xff00_0000 : rgba8)
                .doubleSided(!renderType.cull())
                .shadingModel(renderType.emissive()
                        ? MaterialAsset.ShadingModel.PHYSICALLY_BASED
                        : MaterialAsset.ShadingModel.LIGHTMAP_MODULATED);
        if (texture != null) builder.baseColorTexture(texture);
        if (renderType.alphaCutoutThreshold() >= 0.0F) {
            builder.blendMode(MaterialAsset.BlendMode.MASKED)
                    .alphaCutoff(renderType.alphaCutoutThreshold());
        } else if (renderType.blendMode() == RtActorBlendMode.TRANSLUCENT) {
            builder.blendMode(MaterialAsset.BlendMode.TRANSLUCENT);
        } else {
            builder.blendMode(MaterialAsset.BlendMode.OPAQUE);
        }
        if (renderType.emissive()) {
            if (texture == null) builder.emissive(rgba8, 1.0F);
            else builder.emissive(texture, rgba8, 1.0F);
        }
        materials[slot] = builder.build();
        setState(slot, Status.READY);
        ready++;
        return Status.READY;
    }

    private static Status semanticStatus(
            RtActorRenderTypeDefinition renderType,
            int overlay
    ) {
        if (renderType.dissolve() || renderType.textureBindingCount()
                > (renderType.primaryTextureLocation() == null ? 0 : 1)) {
            return Status.UNSUPPORTED_ADDITIONAL_TEXTURES;
        }
        if (renderType.useOverlay() && !renderType.overlayDisabledByShader()
                && overlay != OverlayTexture.NO_OVERLAY) {
            return Status.UNSUPPORTED_OVERLAY;
        }
        if (!renderType.useLightmap() && !renderType.emissive()) {
            return Status.UNSUPPORTED_LIGHTING;
        }
        if (renderType.alphaCutoutThreshold() >= 0.0F
                && renderType.blendMode() != RtActorBlendMode.OPAQUE) {
            return Status.UNSUPPORTED_BLEND;
        }
        return switch (renderType.blendMode()) {
            case OPAQUE, TRANSLUCENT -> null;
            default -> Status.UNSUPPORTED_BLEND;
        };
    }

    private static Status textureFailure(RtActorTextureCompiler.Status status) {
        return switch (status) {
            case UNSUPPORTED_ANIMATION -> Status.UNSUPPORTED_ANIMATION;
            case UNSUPPORTED_MIP_CHAIN -> Status.UNSUPPORTED_MIP_CHAIN;
            case UNSUPPORTED_SAMPLER -> Status.UNSUPPORTED_SAMPLER;
            case BACKPRESSURE, PENDING -> Status.PENDING_TEXTURE;
            case STALE_GENERATION -> Status.STALE_GENERATION;
            case CLOSED -> Status.CLOSED;
            default -> Status.TEXTURE_FAILURE;
        };
    }

    private boolean activate(long generation) {
        if (generation == activeGeneration) return true;
        if (generation <= 0L || generation < activeGeneration) return false;
        if (!textures.activateGeneration(generation)) return false;
        activeGeneration = generation;
        clearTable();
        return true;
    }

    private void clearTable() {
        Arrays.fill(states, (byte) 0);
        Arrays.fill(materials, null);
        size = 0;
        ready = 0;
        pendingTextures = 0L;
    }

    private void resolvePendingTexture() {
        if (pendingTextures <= 0L) {
            throw new IllegalStateException("actor material pending-texture debt underflow");
        }
        pendingTextures--;
    }

    private static int effectiveOverlay(RtActorRenderTypeDefinition renderType, int overlay) {
        return renderType.useOverlay() && !renderType.overlayDisabledByShader()
                ? overlay : OverlayTexture.NO_OVERLAY;
    }

    private int find(long generation, int renderType, int sprite, int tint, int overlay) {
        long mixed = mix(generation ^ ((long) renderType << 32)
                ^ Integer.toUnsignedLong(sprite) * 0x9e3779b97f4a7c15L
                ^ Integer.toUnsignedLong(tint) * 0xc2b2ae3d27d4eb4fL
                ^ Integer.toUnsignedLong(overlay));
        int slot = (int) mixed & TABLE_MASK;
        while (states[slot] != 0 && (generations[slot] != generation
                || renderTypeIds[slot] != renderType || spriteIds[slot] != sprite
                || tints[slot] != tint || overlays[slot] != overlay)) {
            slot = slot + 1 & TABLE_MASK;
        }
        return slot;
    }

    private Status state(int slot) {
        int encoded = Byte.toUnsignedInt(states[slot]);
        return encoded == 0 ? null : STATUS_VALUES[encoded - 1];
    }

    private void setState(int slot, Status status) { states[slot] = encode(status); }
    private static byte encode(Status status) { return (byte) (status.ordinal() + 1); }

    private static int argbToRgba8(int argb) {
        return (argb >>> 16 & 0xff) | (argb >>> 8 & 0xff) << 8
                | (argb & 0xff) << 16 | (argb >>> 24 & 0xff) << 24;
    }

    private static long mix(long value) {
        value ^= value >>> 33;
        value *= 0xff51afd7ed558ccdL;
        value ^= value >>> 33;
        value *= 0xc4ceb9fe1a85ec53L;
        return value ^ value >>> 33;
    }

    public enum Status {
        PENDING_TEXTURE,
        READY,
        UNSUPPORTED_ANIMATION,
        UNSUPPORTED_MIP_CHAIN,
        UNSUPPORTED_SAMPLER,
        UNSUPPORTED_BLEND,
        UNSUPPORTED_ADDITIONAL_TEXTURES,
        UNSUPPORTED_OVERLAY,
        UNSUPPORTED_LIGHTING,
        TEXTURE_FAILURE,
        CAPACITY_EXHAUSTED,
        STALE_GENERATION,
        CLOSED
    }

    public record Snapshot(
            long resourceGeneration,
            int entries,
            int pending,
            int ready,
            int failed,
            long requests,
            long pendingTextureTransitions,
            long unsupported,
            boolean closed,
            RtActorTextureCompiler.Snapshot textures
    ) {
    }
}

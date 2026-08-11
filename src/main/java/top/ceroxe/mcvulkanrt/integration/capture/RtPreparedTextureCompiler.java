package top.ceroxe.mcvulkanrt.integration.capture;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.renderer.texture.TextureContents;
import net.minecraft.resources.Identifier;
import top.ceroxe.mcvulkanrt.integration.asset.RtExternalTextureResourceGeneration;
import top.ceroxe.mcvulkanrt.integration.asset.RtStableAssetIdLedger;
import top.ceroxe.rt.renderer.api.TextureAsset;

/** Worker-confined, generation-bounded decoder for non-atlas prepared textures. */
final class RtPreparedTextureCompiler implements AutoCloseable {
    private static final int MAX_TEXTURES = 1 << 12;
    private static final long MAX_RETAINED_PIXEL_BYTES = 256L << 20;
    private static final long MAX_SINGLE_TEXTURE_BYTES = 64L << 20;

    private final Map<Key, Result> entries = new HashMap<>();
    private long generation;
    private long retainedPixelBytes;
    private boolean closed;

    Result resolve(RtPreparedMaterialDefinition definition) {
        if (closed) return Result.blocked("prepared texture compiler is closed");
        activate(definition.resourceGeneration());
        String location = definition.primaryTextureLocation();
        if (location == null) return Result.noTexture();
        Key key = new Key(location, definition.sampler());
        Result known = entries.get(key);
        if (known != null) return known;
        if (entries.size() == MAX_TEXTURES) {
            return Result.blocked("prepared texture catalog capacity exhausted");
        }
        RtExternalTextureResourceGeneration source =
                RtCaptureFirstExternalTextureResources.current(generation);
        if (source == null || !source.available()) {
            return Result.pending("external texture generation is not ready");
        }
        Result compiled = compile(source, key, entries.size() + 1);
        if (compiled.status == Status.READY) {
            if (compiled.pixelBytes > MAX_RETAINED_PIXEL_BYTES - retainedPixelBytes) {
                compiled = Result.blocked("prepared texture retained-byte bound exceeded");
            } else {
                retainedPixelBytes += compiled.pixelBytes;
            }
        }
        entries.put(key, compiled);
        return compiled;
    }

    void reset() {
        generation = 0L;
        retainedPixelBytes = 0L;
        entries.clear();
    }

    private void activate(long candidate) {
        if (candidate == generation) return;
        if (candidate <= 0L || (generation != 0L && candidate < generation)) {
            throw new IllegalArgumentException("prepared texture generation regressed");
        }
        generation = candidate;
        retainedPixelBytes = 0L;
        entries.clear();
    }

    private static Result compile(
            RtExternalTextureResourceGeneration source,
            Key key,
            int ordinal
    ) {
        try (TextureContents contents = source.loadTexture(Identifier.parse(key.location))) {
            NativeImage image = contents.image();
            int width = image.getWidth();
            int height = image.getHeight();
            long pixelBytes = Math.multiplyExact(Math.multiplyExact((long) width, height), 4L);
            if (pixelBytes > MAX_SINGLE_TEXTURE_BYTES || pixelBytes > Integer.MAX_VALUE) {
                return Result.blocked("prepared texture exceeds the single-texture byte bound");
            }
            byte[] rgba8 = new byte[(int) pixelBytes];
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
            Sampler sampler = sampler(key.sampler, contents);
            if (sampler == null) {
                return Result.blocked("prepared texture sampler is outside the API contract");
            }
            TextureAsset texture = TextureAsset.builder(
                            RtStableAssetIdLedger.preparedTexture(ordinal), width, height)
                    .addressModes(sampler.addressU, sampler.addressV)
                    .filter(sampler.filter)
                    .pixelsRgba8(rgba8)
                    .build();
            return Result.ready(texture, pixelBytes);
        } catch (Exception failure) {
            String detail = failure.getMessage() == null
                    ? failure.getClass().getSimpleName() : failure.getMessage();
            return Result.blocked("prepared texture decode failed: " + detail);
        }
    }

    private static Sampler sampler(RtPreparedSampler definition, TextureContents contents) {
        if (!definition.override()) {
            TextureAsset.AddressMode address = contents.clamp()
                    ? TextureAsset.AddressMode.CLAMP_TO_EDGE : TextureAsset.AddressMode.REPEAT;
            TextureAsset.Filter filter = contents.blur()
                    ? TextureAsset.Filter.LINEAR : TextureAsset.Filter.NEAREST;
            return new Sampler(address, address, filter);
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
        reset();
    }

    enum Status { NO_TEXTURE, READY, PENDING, BLOCKED }

    record Result(Status status, TextureAsset texture, long pixelBytes, String detail) {
        static Result noTexture() {
            return new Result(Status.NO_TEXTURE, null, 0L, "no texture");
        }

        static Result ready(TextureAsset texture, long bytes) {
            return new Result(Status.READY, texture, bytes, "ready");
        }

        static Result pending(String detail) {
            return new Result(Status.PENDING, null, 0L, detail);
        }

        static Result blocked(String detail) {
            return new Result(Status.BLOCKED, null, 0L, detail);
        }
    }

    private record Key(String location, RtPreparedSampler sampler) { }
    private record Sampler(
            TextureAsset.AddressMode addressU,
            TextureAsset.AddressMode addressV,
            TextureAsset.Filter filter
    ) { }
}

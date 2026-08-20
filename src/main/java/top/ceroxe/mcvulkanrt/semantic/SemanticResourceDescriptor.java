package top.ceroxe.mcvulkanrt.semantic;

import java.util.Objects;
import java.util.OptionalDouble;

/** Immutable, platform-independent descriptions for all persistent resources. */
public sealed interface SemanticResourceDescriptor permits SemanticResourceDescriptor.Buffer,
        SemanticResourceDescriptor.Texture, SemanticResourceDescriptor.TextureView,
        SemanticResourceDescriptor.Sampler, SemanticResourceDescriptor.QueryPool,
        SemanticResourceDescriptor.Fence {

    ResourceClass resourceClass();

    default int contentPlaneCount() {
        return 0;
    }

    default long contentPlaneCapacity(int plane) {
        throw new IllegalArgumentException("Resource does not contain byte-addressable storage");
    }

    record Buffer(long usageBits, long byteSize) implements SemanticResourceDescriptor {
        public Buffer {
            if (usageBits < 0L || byteSize < 0L) {
                throw new IllegalArgumentException("Invalid buffer descriptor");
            }
        }

        @Override
        public ResourceClass resourceClass() {
            return ResourceClass.BUFFER;
        }

        @Override
        public int contentPlaneCount() {
            return 1;
        }

        @Override
        public long contentPlaneCapacity(int plane) {
            if (plane != 0) throw new IllegalArgumentException("A buffer has exactly one content plane");
            return byteSize;
        }
    }

    record Texture(long usageBits, SemanticFormat format, int width, int height, int layers, int mipLevels,
            boolean cubeCompatible, SemanticTextureDimension dimension, int depth, int sampleCount)
            implements SemanticResourceDescriptor {
        /**
         * Compatibility constructor for the original Minecraft-shaped descriptor.
         * Minecraft's GpuTexture contract is a single-sampled two-dimensional image;
         * the mapping layer uses the full constructor to make those facts explicit.
         */
        public Texture(long usageBits, SemanticFormat format, int width, int height, int layers, int mipLevels,
                boolean cubeCompatible) {
            this(usageBits, format, width, height, layers, mipLevels, cubeCompatible,
                    SemanticTextureDimension.TEXTURE_2D, 1, 1);
        }

        public Texture {
            Objects.requireNonNull(format, "format");
            Objects.requireNonNull(dimension, "dimension");
            if (usageBits < 0L || width <= 0 || height <= 0 || depth <= 0 || layers <= 0
                    || mipLevels <= 0 || sampleCount <= 0) {
                throw new IllegalArgumentException("Invalid texture descriptor");
            }
            if (dimension == SemanticTextureDimension.TEXTURE_1D && (height != 1 || depth != 1)) {
                throw new IllegalArgumentException("One-dimensional textures must have height and depth of one");
            }
            if (dimension == SemanticTextureDimension.TEXTURE_2D && depth != 1) {
                throw new IllegalArgumentException("Two-dimensional textures must have depth of one");
            }
            if (dimension == SemanticTextureDimension.TEXTURE_3D && layers != 1) {
                throw new IllegalArgumentException("Three-dimensional textures must have one array layer");
            }
            if (cubeCompatible && (dimension != SemanticTextureDimension.TEXTURE_2D || layers % 6 != 0)) {
                throw new IllegalArgumentException("Cube-compatible texture layers must be a multiple of six");
            }
            if (sampleCount > 1 && (dimension != SemanticTextureDimension.TEXTURE_2D || mipLevels != 1)) {
                throw new IllegalArgumentException("Multisample textures must be two-dimensional with one mip level");
            }
            if (Integer.bitCount(sampleCount) != 1) {
                throw new IllegalArgumentException("Texture sample count must be a power of two");
            }
            Math.multiplyExact(layers, mipLevels);
        }

        @Override
        public ResourceClass resourceClass() {
            return ResourceClass.TEXTURE;
        }

        @Override
        public int contentPlaneCount() {
            return Math.multiplyExact(dimension == SemanticTextureDimension.TEXTURE_3D ? 1 : layers, mipLevels);
        }

        @Override
        public long contentPlaneCapacity(int plane) {
            if (plane < 0 || plane >= contentPlaneCount()) {
                throw new IllegalArgumentException("Texture content plane is out of range");
            }
            int planesPerMip = dimension == SemanticTextureDimension.TEXTURE_3D ? 1 : layers;
            int mipLevel = plane / planesPerMip;
            long texels = Math.multiplyExact(Math.multiplyExact((long)mipWidth(mipLevel), mipHeight(mipLevel)),
                    mipDepth(mipLevel));
            return Math.multiplyExact(Math.multiplyExact(texels, format.byteSize()), sampleCount);
        }

        public int plane(int mipLevel, int layer) {
            int planeLayers = dimension == SemanticTextureDimension.TEXTURE_3D ? 1 : layers;
            if (mipLevel < 0 || mipLevel >= mipLevels || layer < 0 || layer >= planeLayers) {
                throw new IllegalArgumentException("Texture subresource is out of range");
            }
            return Math.addExact(Math.multiplyExact(mipLevel, planeLayers), layer);
        }

        public int mipWidth(int mipLevel) {
            requireMipLevel(mipLevel);
            return mipExtent(width, mipLevel);
        }

        public int mipHeight(int mipLevel) {
            requireMipLevel(mipLevel);
            return mipExtent(height, mipLevel);
        }

        public int mipDepth(int mipLevel) {
            requireMipLevel(mipLevel);
            return dimension == SemanticTextureDimension.TEXTURE_3D ? mipExtent(depth, mipLevel) : 1;
        }

        private void requireMipLevel(int mipLevel) {
            if (mipLevel < 0 || mipLevel >= mipLevels) {
                throw new IllegalArgumentException("Texture mip level is out of range");
            }
        }

        private static int mipExtent(int baseExtent, int mipLevel) {
            return mipLevel >= Integer.SIZE - 1 ? 1 : Math.max(1, baseExtent >> mipLevel);
        }
    }

    record TextureView(SemanticResourceId texture, int baseMipLevel, int mipLevels, int baseArrayLayer,
            int arrayLayerCount, SemanticTextureViewDimension dimension, SemanticTextureAspect aspect)
            implements SemanticResourceDescriptor {
        /**
         * Compatibility constructor for pre-shape semantic tests. Such a view
         * is not executable by a backend because its source view facts were not captured.
         */
        public TextureView(SemanticResourceId texture, int baseMipLevel, int mipLevels) {
            this(texture, baseMipLevel, mipLevels, 0, 0, SemanticTextureViewDimension.UNSPECIFIED,
                    SemanticTextureAspect.UNSPECIFIED);
        }

        public TextureView {
            Objects.requireNonNull(texture, "texture");
            Objects.requireNonNull(dimension, "dimension");
            Objects.requireNonNull(aspect, "aspect");
            if (baseMipLevel < 0 || mipLevels <= 0 || baseArrayLayer < 0 || arrayLayerCount < 0) {
                throw new IllegalArgumentException("Invalid texture-view descriptor");
            }
            boolean exact = dimension != SemanticTextureViewDimension.UNSPECIFIED
                    || aspect != SemanticTextureAspect.UNSPECIFIED || arrayLayerCount != 0;
            if (exact && (dimension == SemanticTextureViewDimension.UNSPECIFIED
                    || aspect == SemanticTextureAspect.UNSPECIFIED || arrayLayerCount == 0)) {
                throw new IllegalArgumentException("Texture-view facts must be complete or fully unspecified");
            }
        }

        public boolean executable() {
            return dimension != SemanticTextureViewDimension.UNSPECIFIED
                    && aspect != SemanticTextureAspect.UNSPECIFIED && arrayLayerCount > 0;
        }

        @Override
        public ResourceClass resourceClass() {
            return ResourceClass.TEXTURE_VIEW;
        }
    }

    record Sampler(AddressMode addressU, AddressMode addressV, FilterMode minFilter, FilterMode magFilter,
            int maxAnisotropy, OptionalDouble maxLod) implements SemanticResourceDescriptor {
        public Sampler {
            Objects.requireNonNull(addressU, "addressU");
            Objects.requireNonNull(addressV, "addressV");
            Objects.requireNonNull(minFilter, "minFilter");
            Objects.requireNonNull(magFilter, "magFilter");
            Objects.requireNonNull(maxLod, "maxLod");
            if (maxAnisotropy <= 0 || maxLod.isPresent() && !Double.isFinite(maxLod.getAsDouble())) {
                throw new IllegalArgumentException("Invalid sampler descriptor");
            }
        }

        @Override
        public ResourceClass resourceClass() {
            return ResourceClass.SAMPLER;
        }
    }

    record QueryPool(int capacity) implements SemanticResourceDescriptor {
        public QueryPool {
            if (capacity <= 0) throw new IllegalArgumentException("Query-pool capacity must be positive");
        }

        @Override
        public ResourceClass resourceClass() {
            return ResourceClass.QUERY_POOL;
        }
    }

    record Fence() implements SemanticResourceDescriptor {
        @Override
        public ResourceClass resourceClass() {
            return ResourceClass.FENCE;
        }
    }

    enum ResourceClass {
        BUFFER,
        TEXTURE,
        TEXTURE_VIEW,
        SAMPLER,
        QUERY_POOL,
        FENCE
    }

    enum AddressMode {
        REPEAT,
        CLAMP_TO_EDGE
    }

    enum FilterMode {
        NEAREST,
        LINEAR
    }
}

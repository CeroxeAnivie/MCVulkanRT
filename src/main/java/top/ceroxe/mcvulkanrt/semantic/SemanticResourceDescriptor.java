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
            boolean cubeCompatible) implements SemanticResourceDescriptor {
        public Texture {
            Objects.requireNonNull(format, "format");
            if (usageBits < 0L || width <= 0 || height <= 0 || layers <= 0 || mipLevels <= 0) {
                throw new IllegalArgumentException("Invalid texture descriptor");
            }
            if (cubeCompatible && layers % 6 != 0) {
                throw new IllegalArgumentException("Cube-compatible texture layers must be a multiple of six");
            }
            Math.multiplyExact(layers, mipLevels);
        }

        @Override
        public ResourceClass resourceClass() {
            return ResourceClass.TEXTURE;
        }

        @Override
        public int contentPlaneCount() {
            return Math.multiplyExact(layers, mipLevels);
        }

        @Override
        public long contentPlaneCapacity(int plane) {
            if (plane < 0 || plane >= contentPlaneCount()) {
                throw new IllegalArgumentException("Texture content plane is out of range");
            }
            int mipLevel = plane / layers;
            return Math.multiplyExact(Math.multiplyExact((long)mipWidth(mipLevel), mipHeight(mipLevel)),
                    format.byteSize());
        }

        public int plane(int mipLevel, int layer) {
            if (mipLevel < 0 || mipLevel >= mipLevels || layer < 0 || layer >= layers) {
                throw new IllegalArgumentException("Texture subresource is out of range");
            }
            return Math.addExact(Math.multiplyExact(mipLevel, layers), layer);
        }

        public int mipWidth(int mipLevel) {
            requireMipLevel(mipLevel);
            return mipExtent(width, mipLevel);
        }

        public int mipHeight(int mipLevel) {
            requireMipLevel(mipLevel);
            return mipExtent(height, mipLevel);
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

    record TextureView(SemanticResourceId texture, int baseMipLevel, int mipLevels)
            implements SemanticResourceDescriptor {
        public TextureView {
            Objects.requireNonNull(texture, "texture");
            if (baseMipLevel < 0 || mipLevels <= 0) {
                throw new IllegalArgumentException("Invalid texture-view descriptor");
            }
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

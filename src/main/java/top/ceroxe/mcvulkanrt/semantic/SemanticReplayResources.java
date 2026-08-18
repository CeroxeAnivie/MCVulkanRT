package top.ceroxe.mcvulkanrt.semantic;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Current resource/lifetime state used by the synchronous replay validator.
 * Entries describe only resources that are still retained by the semantic
 * device; no command or prior-version collection is kept.
 */
final class SemanticReplayResources {
    private final int maximumResources;
    private final Map<SemanticResourceId, Entry> resources = new HashMap<>();

    SemanticReplayResources(int maximumResources) {
        if (maximumResources <= 0) throw new IllegalArgumentException("Resource capacity must be positive");
        this.maximumResources = maximumResources;
    }

    void register(SemanticResourceId id, SemanticResourceDescriptor descriptor) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(descriptor, "descriptor");
        if (resources.containsKey(id)) throw new IllegalStateException("Resource is already registered");
        if (resources.size() >= maximumResources) throw new IllegalStateException("Replay resource capacity exceeded");
        if (descriptor instanceof SemanticResourceDescriptor.TextureView view) {
            Entry texture = requireOpen(view.texture());
            if (!(texture.descriptor instanceof SemanticResourceDescriptor.Texture value)
                    || view.baseMipLevel() < 0 || view.mipLevels() <= 0
                    || view.baseMipLevel() > value.mipLevels() - view.mipLevels()) {
                throw new IllegalArgumentException("Texture view does not fit its texture");
            }
            ++texture.dependentViews;
        }
        resources.put(id, new Entry(descriptor));
    }

    SemanticResourceDescriptor descriptor(SemanticResourceId id) {
        return requireRetained(id).descriptor;
    }

    void requireClass(SemanticResourceId id, SemanticResourceDescriptor.ResourceClass expected) {
        if (requireOpen(id).descriptor.resourceClass() != expected) {
            throw new IllegalStateException("Semantic resource class mismatch");
        }
    }

    void requireBufferRange(SemanticResourceId id, long offset, long length) {
        Entry entry = requireOpen(id);
        if (!(entry.descriptor instanceof SemanticResourceDescriptor.Buffer buffer)
                || offset < 0L || length < 0L || offset > buffer.byteSize() - length) {
            throw new IllegalStateException("Semantic buffer range is invalid");
        }
    }

    void requireContentSlice(SemanticContentSlice slice) {
        Objects.requireNonNull(slice, "slice");
        Entry entry = requireOpen(slice.resource());
        if (slice.plane() >= entry.descriptor.contentPlaneCount()
                || slice.offset() > entry.descriptor.contentPlaneCapacity(slice.plane()) - slice.length()) {
            throw new IllegalStateException("Semantic content range is invalid");
        }
    }

    SemanticResourceDescriptor.Texture requireTextureRegion(SemanticTextureRegion region) {
        Objects.requireNonNull(region, "region");
        Entry entry = requireOpen(region.texture());
        if (!(entry.descriptor instanceof SemanticResourceDescriptor.Texture texture)
                || region.mipLevel() >= texture.mipLevels()
                || region.layer() > texture.layers() - region.layerCount()
                || region.x() > texture.mipWidth(region.mipLevel()) - region.width()
                || region.y() > texture.mipHeight(region.mipLevel()) - region.height()) {
            throw new IllegalStateException("Semantic texture region is invalid");
        }
        return texture;
    }

    SemanticResourceDescriptor.Texture requireTextureViewAspect(SemanticResourceId id, boolean depth) {
        Entry viewEntry = requireOpen(id);
        if (!(viewEntry.descriptor instanceof SemanticResourceDescriptor.TextureView view)) {
            throw new IllegalStateException("Expected a texture view");
        }
        Entry textureEntry = requireRetained(view.texture());
        if (!(textureEntry.descriptor instanceof SemanticResourceDescriptor.Texture texture)) {
            throw new IllegalStateException("Texture view dependency is not a texture");
        }
        SemanticFormat.Aspect aspect = texture.format().aspect();
        boolean valid = depth
                ? aspect == SemanticFormat.Aspect.DEPTH || aspect == SemanticFormat.Aspect.DEPTH_STENCIL
                : aspect == SemanticFormat.Aspect.COLOR;
        if (!valid) throw new IllegalStateException("Texture-view attachment aspect is invalid");
        return texture;
    }

    void requireTextureView(SemanticResourceId id) {
        Entry view = requireOpen(id);
        if (!(view.descriptor instanceof SemanticResourceDescriptor.TextureView textureView)) {
            throw new IllegalStateException("Expected a texture view");
        }
        requireRetained(textureView.texture());
    }

    void observePromotion(SemanticContentSlice slice, ContentPromotion promotion) {
        requireContentSlice(slice);
        validatePromotion(slice.resource(), promotion, promotion.changed());
    }

    void observePromotion(SemanticTextureRegion region, ContentPromotion promotion) {
        SemanticResourceDescriptor.Texture texture = requireTextureRegion(region);
        requireSingleLayerTransfer(region);
        if (region.x() > texture.mipWidth(region.mipLevel()) - region.width()
                || region.y() > texture.mipHeight(region.mipLevel()) - region.height()) {
            throw new IllegalStateException("Texture promotion region is invalid");
        }
        validatePromotion(region.texture(), promotion, promotion.changed());
    }

    void observeBorrow(SemanticContentSlice slice, BorrowedByteWindow source, long version) {
        requireContentSlice(slice);
        if (source.length() != slice.length()) throw new IllegalStateException("Borrowed content length changed");
        validateNextVersion(slice.resource(), version);
    }

    void requireContentLength(SemanticContentSlice slice, long length) {
        requireContentSlice(slice);
        if (slice.length() != length) throw new IllegalStateException("Promoted content length changed");
    }

    void observeBorrow(SemanticTextureRegion region, BorrowedByteWindow source, long version) {
        SemanticResourceDescriptor.Texture texture = requireTextureRegion(region);
        requireSingleLayerTransfer(region);
        long bytes = Math.multiplyExact(Math.multiplyExact((long)region.width(), region.height()),
                texture.format().byteSize());
        if (source.length() != bytes) throw new IllegalStateException("Borrowed texture length changed");
        validateNextVersion(region.texture(), version);
    }

    void requireTextureContentLength(SemanticTextureRegion region, long length) {
        SemanticResourceDescriptor.Texture texture = requireTextureRegion(region);
        requireSingleLayerTransfer(region);
        long expected = Math.multiplyExact(Math.multiplyExact((long)region.width(), region.height()),
                texture.format().byteSize());
        if (expected != length) throw new IllegalStateException("Promoted texture length changed");
    }

    void observeCopy(SemanticContentSlice source, SemanticContentSlice destination, long version) {
        requireContentSlice(source);
        requireContentSlice(destination);
        if (source.length() != destination.length()) throw new IllegalStateException("Content copy size changed");
        validateCurrentOrNextVersion(destination.resource(), version);
    }

    void observeOwnedCopy(SemanticContentSlice source, SemanticContentSlice destination,
            ContentPromotion promotion) {
        requireContentSlice(source);
        requireContentSlice(destination);
        if (source.length() != destination.length()) throw new IllegalStateException("Content copy size changed");
        validatePromotion(destination.resource(), promotion, promotion.changed());
    }

    void observeExternalMutation(SemanticResourceId id, long version) {
        Entry entry = requireOpen(id);
        if (entry.descriptor.contentPlaneCount() == 0) {
            throw new IllegalStateException("External mutation targets a non-storage resource");
        }
        validateNextVersion(id, version);
    }

    void observeRenderTargetWrite(SemanticResourceId textureView, long version) {
        Entry viewEntry = requireOpen(textureView);
        if (!(viewEntry.descriptor instanceof SemanticResourceDescriptor.TextureView view)) {
            throw new IllegalStateException("Render-target write does not reference a texture view");
        }
        Entry textureEntry = requireRetained(view.texture());
        if (!(textureEntry.descriptor instanceof SemanticResourceDescriptor.Texture)) {
            throw new IllegalStateException("Texture view dependency is not a texture");
        }
        validateNextVersion(textureEntry, version);
    }

    void observeTextureMutation(SemanticTextureRegion region, long version) {
        requireTextureRegion(region);
        validateNextVersion(region.texture(), version);
    }

    void observeBufferToTexture(SemanticBufferSlice source, int sourceX, int sourceY, int sourceWidth,
            int sourceHeight, SemanticTextureRegion destination, long version) {
        requireBufferSlice(source);
        SemanticResourceDescriptor.Texture texture = requireTextureRegion(destination);
        requireSingleLayerTransfer(destination);
        if (sourceX < 0 || sourceY < 0 || sourceWidth <= 0 || sourceHeight <= 0
                || sourceX > sourceWidth - destination.width()
                || sourceY > sourceHeight - destination.height()) {
            throw new IllegalStateException("Buffer-to-texture grid is invalid");
        }
        long bytes = Math.multiplyExact(Math.multiplyExact((long)sourceWidth, sourceHeight),
                texture.format().byteSize());
        if (bytes > source.length()) throw new IllegalStateException("Buffer-to-texture range exceeds source");
        observeTextureMutation(destination, version);
    }

    void observeTextureToBuffer(SemanticTextureRegion source, SemanticBufferSlice destination, long version) {
        SemanticResourceDescriptor.Texture texture = requireTextureRegion(source);
        requireSingleLayerTransfer(source);
        requireBufferSlice(destination);
        long bytes = Math.multiplyExact(Math.multiplyExact((long)source.width(), source.height()),
                texture.format().byteSize());
        if (bytes > destination.length()) throw new IllegalStateException("Texture-to-buffer range exceeds destination");
        validateNextVersion(destination.buffer(), version);
    }

    void observeTextureCopy(SemanticTextureRegion source, SemanticTextureRegion destination, long version) {
        requireTextureRegion(source);
        requireTextureRegion(destination);
        requireSingleLayerTransfer(source);
        requireSingleLayerTransfer(destination);
        if (source.width() != destination.width() || source.height() != destination.height()) {
            throw new IllegalStateException("Texture copy extent changed");
        }
        observeTextureMutation(destination, version);
    }

    void close(SemanticResourceId id) {
        Entry entry = requireOpen(id);
        entry.sourceClosed = true;
        if (entry.descriptor instanceof SemanticResourceDescriptor.TextureView view) {
            resources.remove(id);
            Entry texture = requireRetained(view.texture());
            if (texture.dependentViews <= 0) throw new IllegalStateException("Texture-view dependency underflow");
            --texture.dependentViews;
            if (texture.sourceClosed && texture.dependentViews == 0) resources.remove(view.texture());
        } else if (!(entry.descriptor instanceof SemanticResourceDescriptor.Texture)
                || entry.dependentViews == 0) {
            resources.remove(id);
        }
    }

    int size() {
        return resources.size();
    }

    void clearOnSourceClose() {
        resources.clear();
    }

    private void requireBufferSlice(SemanticBufferSlice slice) {
        Objects.requireNonNull(slice, "slice");
        requireBufferRange(slice.buffer(), slice.offset(), slice.length());
    }

    private static void requireSingleLayerTransfer(SemanticTextureRegion region) {
        if (region.layerCount() != 1) {
            throw new IllegalStateException("Texture byte transfer requires exactly one layer");
        }
    }

    private void validatePromotion(SemanticResourceId id, ContentPromotion promotion, boolean changed) {
        Objects.requireNonNull(promotion, "promotion");
        Entry entry = requireOpen(id);
        long expected = changed ? Math.incrementExact(entry.contentVersion) : entry.contentVersion;
        if (promotion.resourceVersion() != expected) throw new IllegalStateException("Content version diverged");
        entry.contentVersion = promotion.resourceVersion();
    }

    private void validateNextVersion(SemanticResourceId id, long version) {
        validateNextVersion(requireOpen(id), version);
    }

    private static void validateNextVersion(Entry entry, long version) {
        long expected = Math.incrementExact(entry.contentVersion);
        if (version != expected) throw new IllegalStateException("Content version did not advance exactly once");
        entry.contentVersion = version;
    }

    private void validateCurrentOrNextVersion(SemanticResourceId id, long version) {
        Entry entry = requireOpen(id);
        long expectedNext = Math.incrementExact(entry.contentVersion);
        if (version != entry.contentVersion && version != expectedNext) {
            throw new IllegalStateException("Content copy version is not current or next");
        }
        entry.contentVersion = version;
    }

    private Entry requireOpen(SemanticResourceId id) {
        Entry entry = requireRetained(id);
        if (entry.sourceClosed) throw new IllegalStateException("Resource source is closed");
        return entry;
    }

    private Entry requireRetained(SemanticResourceId id) {
        Entry entry = resources.get(Objects.requireNonNull(id, "id"));
        if (entry == null) throw new IllegalStateException("Resource is not retained");
        return entry;
    }

    private static final class Entry {
        private final SemanticResourceDescriptor descriptor;
        private long contentVersion;
        private int dependentViews;
        private boolean sourceClosed;

        private Entry(SemanticResourceDescriptor descriptor) {
            this.descriptor = descriptor;
        }
    }
}

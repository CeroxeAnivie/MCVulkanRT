package top.ceroxe.mcvulkanrt.semantic;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Bounded ownership boundary for persistent platform-independent resources.
 * It keeps one current content version per resource and delegates sparse bytes
 * to a paged store; no previous version or command history is retained.
 */
public final class OwnedSemanticAssets implements SemanticAssetView {
    /**
     * COW granularity for pinned frame views.  A 64 KiB page made every small dynamic-uniform
     * update copy an entire page while the previous frame was being audited.  4 KiB keeps the
     * immutable ownership contract but bounds a render-thread update to the changed cache-line
     * neighbourhood instead of the backing allocation's coarse page.
     */
    public static final int DEFAULT_PAGE_SIZE = 4 * 1024;

    private final int maximumResources;
    private final long maximumOwnedBytes;
    private final PagedByteStore byteStore;
    private final Map<SemanticResourceId, ResourceEntry> resources = new HashMap<>();
    /**
     * A capture hold is semantic ownership, not a source-resource lifetime.  Minecraft may close a
     * backing buffer while the current world interval still references its already-promoted
     * bytes.  Keeping that distinction here prevents the source close callback from destroying
     * the only exact bytes before the provider has assembled the frame.
     */
    private final Map<SemanticResourceId, Integer> captureHolds = new HashMap<>();
    private long changedPromotions;
    private long unchangedPromotions;
    private long sourceBytesCopied;
    private long internalTransferBytes;
    private long externalMutations;

    public OwnedSemanticAssets(int maximumResources, long maximumOwnedBytes) {
        this(maximumResources, maximumOwnedBytes, DEFAULT_PAGE_SIZE);
    }

    public OwnedSemanticAssets(int maximumResources, long maximumOwnedBytes, int pageSize) {
        if (maximumResources <= 0 || maximumOwnedBytes < 0L || pageSize < 256
                || Integer.bitCount(pageSize) != 1) {
            throw new IllegalArgumentException("Invalid semantic asset limits");
        }
        this.maximumResources = maximumResources;
        this.maximumOwnedBytes = maximumOwnedBytes;
        this.byteStore = new PagedByteStore(maximumOwnedBytes, pageSize);
    }

    public synchronized void register(SemanticResourceId id, SemanticResourceDescriptor descriptor) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(descriptor, "descriptor");
        if (resources.containsKey(id)) {
            ResourceEntry existing = resources.get(id);
            if (existing.ingressReservation && existing.descriptor.equals(descriptor)) {
                existing.ingressReservation = false;
                return;
            }
            throw new IllegalStateException("Resource is already registered: " + id.value());
        }
        if (resources.size() >= maximumResources) {
            throw new IllegalStateException("Semantic resource capacity exceeded: " + maximumResources);
        }
        ResourceEntry texture = null;
        int updatedDependentViews = 0;
        if (descriptor instanceof SemanticResourceDescriptor.TextureView view) {
            texture = requireOpenResource(view.texture());
            validateTextureView(texture.descriptor, view);
            updatedDependentViews = Math.incrementExact(texture.dependentViews);
        }
        resources.put(id, new ResourceEntry(descriptor));
        // Commit the dependency only after the view entry is published. A
        // failed map mutation therefore cannot strand a phantom dependency
        // that keeps texture storage alive forever.
        if (texture != null) texture.dependentViews = updatedDependentViews;
    }

    /**
     * Publishes only a descriptor reservation before an asynchronous reducer event.  No bytes,
     * pages, versions, or capture holds are created here; the worker still performs all semantic
     * reduction and payload ownership.  A later {@link #register} must match this descriptor
     * exactly or the stream fails closed.
     */
    public synchronized void reserveForIngress(SemanticResourceId id, SemanticResourceDescriptor descriptor) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(descriptor, "descriptor");
        if (resources.containsKey(id)) {
            throw new IllegalStateException("Resource is already registered: " + id.value());
        }
        if (resources.size() >= maximumResources) {
            throw new IllegalStateException("Semantic resource capacity exceeded: " + maximumResources);
        }
        ResourceEntry texture = null;
        int updatedDependentViews = 0;
        if (descriptor instanceof SemanticResourceDescriptor.TextureView view) {
            texture = requireOpenResource(view.texture());
            validateTextureView(texture.descriptor, view);
            updatedDependentViews = Math.incrementExact(texture.dependentViews);
        }
        ResourceEntry entry = new ResourceEntry(descriptor);
        entry.ingressReservation = true;
        resources.put(id, entry);
        if (texture != null) texture.dependentViews = updatedDependentViews;
    }

    public synchronized SemanticResourceDescriptor descriptor(SemanticResourceId id) {
        return requireOpenResource(id).descriptor;
    }

    /**
     * Returns a descriptor for a resource retained by an active capture hold.
     * The ordinary descriptor lookup remains strict for source-handle callers;
     * package sealing uses this explicit capture lifetime view.
     */
    public synchronized SemanticResourceDescriptor descriptorForCapture(SemanticResourceId id) {
        SemanticResourceDescriptor descriptor = descriptorForCaptureIfRetained(id);
        if (descriptor == null) {
            Objects.requireNonNull(id, "id");
            if (!resources.containsKey(id)) throw new IllegalStateException("Resource is not registered: " + id.value());
            throw new IllegalStateException("Resource is closed: " + id.value());
        }
        return descriptor;
    }

    /**
     * Allocation-free probe used by the package seal hot path. Missing or
     * already-retired resources are ordinary fail-closed data, not exceptional
     * control flow; callers that need diagnostics can use the strict method.
     */
    public synchronized SemanticResourceDescriptor descriptorForCaptureIfRetained(SemanticResourceId id) {
        Objects.requireNonNull(id, "id");
        ResourceEntry entry = resources.get(id);
        if (entry == null || entry.sourceClosed && !captureHolds.containsKey(id)) return null;
        return entry.descriptor;
    }

    public synchronized long contentVersion(SemanticResourceId id) {
        return requireOpenResource(id).contentVersion;
    }

    /**
     * Non-throwing version probe for a worker-owned mapped view lifetime.  A negative result means the
     * source resource is no longer retained by the capture transaction and must be rejected;
     * callers must never turn that state into a guessed version or a default payload.
     */
    public synchronized long contentVersionIfRetained(SemanticResourceId id) {
        Objects.requireNonNull(id, "id");
        ResourceEntry entry = resources.get(id);
        if (entry == null || entry.sourceClosed && !captureHolds.containsKey(id)) return -1L;
        return entry.contentVersion;
    }

    public synchronized ContentPromotion promote(SemanticContentSlice destination, BorrowedByteWindow source) {
        Objects.requireNonNull(source, "source");
        ResourceEntry entry = requireStorage(destination);
        PagedByteStore.WriteResult result = byteStore.promote(destination,
                entry.descriptor.contentPlaneCapacity(destination.plane()), source);
        return recordPromotion(entry, result);
    }

    /** Applies a deferred payload while its explicit capture hold keeps a closed source alive. */
    public synchronized ContentPromotion promoteForCapture(SemanticContentSlice destination,
            BorrowedByteWindow source) {
        Objects.requireNonNull(source, "source");
        ResourceEntry entry = requireRetainedStorage(destination);
        PagedByteStore.WriteResult result = byteStore.promote(destination,
                entry.descriptor.contentPlaneCapacity(destination.plane()), source);
        return recordPromotion(entry, result);
    }

    public synchronized ContentPromotion promoteTexture(SemanticTextureRegion destination, BorrowedByteWindow source) {
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(source, "source");
        ResourceEntry entry = requireOpenResource(destination.texture());
        if (!(entry.descriptor instanceof SemanticResourceDescriptor.Texture texture)) {
            throw new IllegalArgumentException("Texture promotion destination is not a texture");
        }
        validateTextureRegion(texture, destination);
        requireSingleLayerTransfer(destination);
        return recordPromotion(entry, byteStore.promoteTexture(texture, destination, source));
    }

    /** Texture counterpart of {@link #promoteForCapture}, valid after source-handle close. */
    public synchronized ContentPromotion promoteTextureForCapture(SemanticTextureRegion destination,
            BorrowedByteWindow source) {
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(source, "source");
        ResourceEntry entry = requireRetainedResource(destination.texture());
        if (!(entry.descriptor instanceof SemanticResourceDescriptor.Texture texture)) {
            throw new IllegalArgumentException("Texture promotion destination is not a texture");
        }
        validateTextureRegion(texture, destination);
        requireSingleLayerTransfer(destination);
        return recordPromotion(entry, byteStore.promoteTexture(texture, destination, source));
    }

    public synchronized ContentPromotion copy(SemanticContentSlice source, SemanticContentSlice destination) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(destination, "destination");
        ResourceEntry sourceEntry = requireStorage(source);
        ResourceEntry destinationEntry = requireStorage(destination);
        PagedByteStore.WriteResult result = byteStore.copy(source, destination,
                destinationEntry.descriptor.contentPlaneCapacity(destination.plane()));
        if (!result.changed()) {
            return new ContentPromotion(destinationEntry.contentVersion, false, 0L, 0L);
        }
        internalTransferBytes = Math.addExact(internalTransferBytes, source.length());
        destinationEntry.contentVersion = Math.incrementExact(destinationEntry.contentVersion);
        return new ContentPromotion(destinationEntry.contentVersion, true, 0L, result.newlyOwnedBytes());
    }

    /**
     * Promotes a buffer-to-texture copy as an owned semantic transfer.  The source is already
     * immutable in this store (usually because a persistent transient upload was observed), so
     * the texture receives exact row-wise bytes rather than being merely invalidated.
     */
    public synchronized ContentPromotion copyBufferToTexture(SemanticBufferSlice source, int sourceX,
            int sourceY, int sourceWidth, int sourceHeight, SemanticTextureRegion destination) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(destination, "destination");
        requireStorage(new SemanticContentSlice(source.buffer(), 0, source.offset(), source.length()));
        ResourceEntry destinationEntry = requireOpenResource(destination.texture());
        if (!(destinationEntry.descriptor instanceof SemanticResourceDescriptor.Texture texture)) {
            throw new IllegalArgumentException("Texture copy destination is not a texture");
        }
        validateTextureRegion(texture, destination);
        requireSingleLayerTransfer(destination);
        PagedByteStore.WriteResult result = byteStore.copyBufferToTexture(source, sourceX, sourceY,
                sourceWidth, sourceHeight, destination, texture);
        return recordPromotion(destinationEntry, result);
    }

    public synchronized void read(SemanticContentSlice source, ByteBuffer destination) {
        requireStorage(source);
        byteStore.read(source, destination);
    }

    /**
     * Returns whether every byte in the requested range is owned and current.
     *
     * <p>A resource descriptor alone never proves that its bytes are available.  The
     * projection boundary uses this predicate before constructing an API upload or binding;
     * an unknown range must remain unknown instead of being materialized as zeroes.</p>
     */
    @Override
    public synchronized boolean hasKnownContent(SemanticContentSlice source) {
        requireRetainedStorage(source);
        return byteStore.hasKnown(source);
    }

    /**
     * Non-throwing ownership probe for package sealing.  Closed source handles
     * are normal at a submit boundary; turning that state into an exception and
     * formatting the slice made ordinary sealing allocate a stack trace and a
     * diagnostic string for every retired resource.
     */
    /**
     * Reports whether an already-retained range is fully readable without taking
     * another ownership view.  This is intentionally a non-throwing query:
     * capture adapters use it to decide whether a mapped range needs promotion,
     * while a missing/closed range must remain an explicit unknown for the later
     * package completeness gate.
     */
    public synchronized boolean hasKnownContentIfRetained(SemanticContentSlice source) {
        Objects.requireNonNull(source, "source");
        ResourceEntry entry = resources.get(source.resource());
        if (entry == null || entry.sourceClosed && !captureHolds.containsKey(source.resource())) return false;
        return byteStore.hasKnown(source);
    }

    /**
     * Fails closed unless the complete requested range is owned, then reads it exactly once.
     */
    @Override
    public synchronized void readKnown(SemanticContentSlice source, ByteBuffer destination) {
        requireRetainedStorage(source);
        byteStore.read(source, destination);
    }

    /** Reads one native-endian indirect argument without allocating a semantic-side buffer. */
    @Override
    public synchronized int readIntKnown(SemanticContentSlice source, long relativeOffset, ByteOrder order) {
        requireRetainedStorage(source);
        return byteStore.readInt(source, relativeOffset, order);
    }

    public synchronized long markExternallyModified(SemanticResourceId id) {
        ResourceEntry entry = requireOpenResource(id);
        if (entry.descriptor.contentPlaneCount() == 0) {
            throw new IllegalArgumentException("Resource does not contain mutable storage");
        }
        byteStore.invalidateResource(id);
        return recordExternalMutation(entry);
    }

    public synchronized long markExternallyModified(SemanticContentSlice slice) {
        ResourceEntry entry = requireStorage(slice);
        byteStore.invalidate(slice);
        return recordExternalMutation(entry);
    }

    public synchronized long markExternallyModified(SemanticTextureRegion region) {
        Objects.requireNonNull(region, "region");
        ResourceEntry entry = requireOpenResource(region.texture());
        if (!(entry.descriptor instanceof SemanticResourceDescriptor.Texture texture)) {
            throw new IllegalArgumentException("Modified texture region is not a texture");
        }
        validateTextureRegion(texture, region);
        byteStore.invalidateTexture(texture, region);
        return recordExternalMutation(entry);
    }

    /**
     * Invalidates the image actually attached by an OpenGL framebuffer view.
     *
     * <p>{@code glNamedFramebufferTexture} selects the view's base mip level;
     * it does not write every mip exposed by that view. It can address every
     * layer of that selected image, so all layers of the base mip become
     * unknown while every other mip remains valid. The source texture handle
     * may already be closed while an existing view still legally owns and
     * addresses that storage.</p>
     */
    public synchronized long markTextureViewExternallyModified(SemanticResourceId textureView) {
        return markRenderTargetWritten(resolveRenderTargetWrite(textureView));
    }

    /**
     * Resolves an attachment view once for reuse while its render pass is active.
     * The token holds no original Minecraft object and no borrowed data; it only
     * caches the owned texture entry and exact base-mip planes selected by the
     * already registered generic view descriptor.
     */
    public synchronized RenderTargetWrite resolveRenderTargetWrite(SemanticResourceId textureView) {
        ResourceEntry viewEntry = requireOpenResource(textureView);
        if (!(viewEntry.descriptor instanceof SemanticResourceDescriptor.TextureView view)) {
            throw new IllegalArgumentException("Render-target write does not reference a texture view");
        }
        ResourceEntry textureEntry = requireRetainedResource(view.texture());
        if (!(textureEntry.descriptor instanceof SemanticResourceDescriptor.Texture texture)) {
            throw new IllegalStateException("Texture view dependency is not a texture");
        }
        if (viewEntry.renderTargetWrite == null) {
            viewEntry.renderTargetWrite = new RenderTargetWrite(this, textureEntry,
                    byteStore.textureMipKeys(view.texture(), texture, view.baseMipLevel()));
        }
        return viewEntry.renderTargetWrite;
    }

    /**
     * Returns the retained texture descriptor addressed by an open view.
     * A source texture may be closed while the view still owns its storage,
     * so attachment validation must not use the public source-handle lookup.
     */
    public synchronized SemanticResourceDescriptor.Texture textureDescriptorForView(SemanticResourceId textureView) {
        ResourceEntry viewEntry = requireOpenResource(textureView);
        if (!(viewEntry.descriptor instanceof SemanticResourceDescriptor.TextureView view)) {
            throw new IllegalArgumentException("Attachment does not reference a texture view");
        }
        ResourceEntry textureEntry = requireRetainedResource(view.texture());
        if (!(textureEntry.descriptor instanceof SemanticResourceDescriptor.Texture texture)) {
            throw new IllegalStateException("Texture view dependency is not a texture");
        }
        return texture;
    }

    /**
     * Advances exactly one texture content version for a physical write and
     * invalidates only the cached pages of the attached mip. Callers may reuse
     * a token only while the originating view remains bound by an active pass.
     */
    public synchronized long markRenderTargetWritten(RenderTargetWrite target) {
        Objects.requireNonNull(target, "target");
        if (target.owner != this) throw new IllegalArgumentException("Render-target token belongs to another asset store");
        byteStore.invalidate(target.keys);
        return recordExternalMutation(target.textureEntry);
    }

    /**
     * Records one physical attachment write while invalidating its pages at most once per pass.
     * The epoch is supplied by the owning semantic stream, so the asset store does not need a
     * per-command history collection merely to suppress repeated page walks.
     */
    public synchronized RenderTargetWriteResult markRenderTargetWritten(RenderTargetWrite target,
            long passEpoch) {
        Objects.requireNonNull(target, "target");
        if (passEpoch < 0L) throw new IllegalArgumentException("render-pass epoch must be non-negative");
        if (target.owner != this) throw new IllegalArgumentException("Render-target token belongs to another asset store");
        boolean invalidated = target.lastInvalidationEpoch != passEpoch;
        if (invalidated) {
            byteStore.invalidate(target.keys);
            target.lastInvalidationEpoch = passEpoch;
        }
        return new RenderTargetWriteResult(recordExternalMutation(target.textureEntry), invalidated);
    }

    public synchronized void close(SemanticResourceId id) {
        Objects.requireNonNull(id, "id");
        ResourceEntry entry = requireOpenResource(id);
        entry.sourceClosed = true;
        if (entry.descriptor instanceof SemanticResourceDescriptor.TextureView view) {
            releaseClosedViewIfUnheld(id, entry, view);
            return;
        }
        releaseClosedStorageIfUnheld(id, entry);
    }

    /**
     * Retains one exact resource for the active captured world interval.  This is deliberately
     * explicit and bounded by the resource table: it does not copy bytes or retain a Minecraft
     * object, it only delays physical release of data already promoted into this store.
     */
    public synchronized void retainForCapture(SemanticResourceId id) {
        Objects.requireNonNull(id, "id");
        ResourceEntry entry = requireRetainedResource(id);
        captureHolds.merge(id, 1, Math::addExact);
        if (entry.descriptor instanceof SemanticResourceDescriptor.TextureView view) {
            requireRetainedResource(view.texture());
            captureHolds.merge(view.texture(), 1, Math::addExact);
        }
    }

    /** Releases one capture hold and performs any source close that was waiting behind it. */
    public synchronized void releaseCapture(SemanticResourceId id) {
        Objects.requireNonNull(id, "id");
        releaseCaptureHold(id);
        ResourceEntry entry = resources.get(id);
        if (entry == null) return;
        if (entry.descriptor instanceof SemanticResourceDescriptor.TextureView view) {
            releaseCaptureHold(view.texture());
            releaseClosedViewIfUnheld(id, entry, view);
        } else {
            releaseClosedStorageIfUnheld(id, entry);
        }
    }

    public synchronized State state() {
        PagedByteStore.KnownPageState knownPages = byteStore.knownPageState();
        return new State(resources.size(), byteStore.ownedBytes(), maximumResources, maximumOwnedBytes,
                changedPromotions, unchangedPromotions, sourceBytesCopied, internalTransferBytes,
                externalMutations, knownPages.fullPages(), knownPages.partialPages());
    }

    /**
     * Takes ownership of only the immutable ranges a captured frame can decode. The source store
     * is locked for the copy, so a following host upload cannot overwrite a matrix while a
     * downstream consumer is assembling the frame. This is an explicit ownership lift.
     */
    public synchronized SemanticAssetView ownedViewFor(Iterable<SemanticContentSlice> requested) {
        Objects.requireNonNull(requested, "requested");
        return new OwnedView(byteStore.frameView(requested));
    }

    /** Internal typed form used when a payload storage must close the pinned page view. */
    synchronized OwnedView ownedViewForOwned(Iterable<SemanticContentSlice> requested) {
        Objects.requireNonNull(requested, "requested");
        return new OwnedView(byteStore.frameView(requested));
    }

    /**
     * Pins one already-promoted range without copying it. This is the payload
     * boundary used by ordinary capture: the source callback has already
     * been consumed by {@link #promote(SemanticContentSlice, BorrowedByteWindow)}
     * and the immutable page view is therefore the only additional storage
     * needed for a later replay.  A subsequent promotion COWs pinned pages,
     * preserving the version represented by this view.
     */
    synchronized OwnedView ownedSnapshot(SemanticContentSlice slice) {
        Objects.requireNonNull(slice, "slice");
        return new OwnedView(byteStore.frameView(List.of(slice)));
    }

    /** Stable byte view used by a downstream execution worker. */
    public static final class OwnedView implements SemanticAssetView, AutoCloseable {
        private final PagedByteStore.FrameView frameView;

        private OwnedView(PagedByteStore.FrameView frameView) {
            this.frameView = Objects.requireNonNull(frameView, "frameView");
        }

        @Override
        public boolean hasKnownContent(SemanticContentSlice source) {
            return frameView.hasKnown(source);
        }

        @Override
        public void readKnown(SemanticContentSlice source, ByteBuffer destination) {
            frameView.read(source, destination);
        }

        @Override
        public int readIntKnown(SemanticContentSlice source, long relativeOffset, ByteOrder order) {
            return frameView.readInt(source, relativeOffset, order);
        }

        @Override
        public long ownedBytes() {
            return frameView.ownedBytes();
        }

        @Override
        public void close() { frameView.close(); }
    }

    private ContentPromotion recordPromotion(ResourceEntry entry, PagedByteStore.WriteResult result) {
        if (!result.changed()) {
            ++unchangedPromotions;
            return new ContentPromotion(entry.contentVersion, false, 0L, 0L);
        }
        ++changedPromotions;
        sourceBytesCopied = Math.addExact(sourceBytesCopied, result.sourceBytesCopied());
        entry.contentVersion = Math.incrementExact(entry.contentVersion);
        return new ContentPromotion(entry.contentVersion, true, result.sourceBytesCopied(),
                result.newlyOwnedBytes());
    }

    private long recordExternalMutation(ResourceEntry entry) {
        entry.contentVersion = Math.incrementExact(entry.contentVersion);
        ++externalMutations;
        return entry.contentVersion;
    }

    private ResourceEntry requireStorage(SemanticContentSlice slice) {
        Objects.requireNonNull(slice, "slice");
        ResourceEntry entry = requireOpenResource(slice.resource());
        return validateStorageSlice(slice, entry);
    }

    /** Read-only provider access may cross a source close only while the frame hold is present. */
    private ResourceEntry requireRetainedStorage(SemanticContentSlice slice) {
        Objects.requireNonNull(slice, "slice");
        ResourceEntry entry = requireRetainedResource(slice.resource());
        if (entry.sourceClosed && !captureHolds.containsKey(slice.resource())) {
            throw new IllegalStateException("Resource is closed: " + slice.resource().value());
        }
        return validateStorageSlice(slice, entry);
    }

    private static ResourceEntry validateStorageSlice(SemanticContentSlice slice, ResourceEntry entry) {
        if (slice.plane() >= entry.descriptor.contentPlaneCount()) {
            throw new IllegalArgumentException("Content plane is out of range");
        }
        long capacity = entry.descriptor.contentPlaneCapacity(slice.plane());
        if (slice.offset() > capacity - slice.length()) {
            throw new IllegalArgumentException("Content slice exceeds its resource plane");
        }
        return entry;
    }

    private ResourceEntry requireOpenResource(SemanticResourceId id) {
        ResourceEntry entry = requireRetainedResource(id);
        if (entry.sourceClosed) throw new IllegalStateException("Resource is closed: " + id.value());
        return entry;
    }

    private ResourceEntry requireRetainedResource(SemanticResourceId id) {
        ResourceEntry entry = resources.get(Objects.requireNonNull(id, "id"));
        if (entry == null) throw new IllegalStateException("Resource is not registered: " + id.value());
        return entry;
    }

    private void releaseResource(SemanticResourceId id) {
        ResourceEntry removed = resources.remove(id);
        if (removed == null) throw new IllegalStateException("Resource is not retained: " + id.value());
        byteStore.releaseResource(id);
        captureHolds.remove(id);
        removed.ingressReservation = false;
    }

    private void releaseClosedViewIfUnheld(SemanticResourceId id, ResourceEntry entry,
            SemanticResourceDescriptor.TextureView view) {
        if (!entry.sourceClosed || captureHolds.containsKey(id)) return;
        releaseResource(id);
        ResourceEntry texture = requireRetainedResource(view.texture());
        if (texture.dependentViews <= 0) {
            throw new IllegalStateException("Texture-view dependency accounting underflow");
        }
        --texture.dependentViews;
        releaseClosedStorageIfUnheld(view.texture(), texture);
    }

    private void releaseClosedStorageIfUnheld(SemanticResourceId id, ResourceEntry entry) {
        if (!entry.sourceClosed || entry.dependentViews != 0 || captureHolds.containsKey(id)) return;
        releaseResource(id);
    }

    private void releaseCaptureHold(SemanticResourceId id) {
        Integer count = captureHolds.get(id);
        if (count == null) return;
        if (count == 1) captureHolds.remove(id);
        else captureHolds.put(id, count - 1);
    }

    private static void validateTextureRegion(SemanticResourceDescriptor.Texture texture,
            SemanticTextureRegion region) {
        if (region.mipLevel() >= texture.mipLevels() || region.layer() > texture.layers() - region.layerCount()
                || region.x() > texture.mipWidth(region.mipLevel()) - region.width()
                || region.y() > texture.mipHeight(region.mipLevel()) - region.height()) {
            throw new IllegalArgumentException("Texture region exceeds its subresource");
        }
    }

    private static void validateTextureView(SemanticResourceDescriptor descriptor,
            SemanticResourceDescriptor.TextureView view) {
        if (!(descriptor instanceof SemanticResourceDescriptor.Texture texture)
                || view.baseMipLevel() > texture.mipLevels() - view.mipLevels()) {
            throw new IllegalArgumentException("Texture view does not fit its texture");
        }
        if (!view.executable()) return;
        if (view.baseArrayLayer() > texture.layers() - view.arrayLayerCount()) {
            throw new IllegalArgumentException("Texture view layer range does not fit its texture");
        }
        if (!viewAspectFits(texture.format().aspect(), view.aspect())) {
            throw new IllegalArgumentException("Texture view aspect does not fit its texture format");
        }
    }

    private static boolean viewAspectFits(SemanticFormat.Aspect formatAspect, SemanticTextureAspect viewAspect) {
        return switch (formatAspect) {
            case COLOR -> viewAspect == SemanticTextureAspect.COLOR;
            case DEPTH -> viewAspect == SemanticTextureAspect.DEPTH;
            case STENCIL -> viewAspect == SemanticTextureAspect.STENCIL;
            case DEPTH_STENCIL -> viewAspect == SemanticTextureAspect.DEPTH
                    || viewAspect == SemanticTextureAspect.STENCIL
                    || viewAspect == SemanticTextureAspect.DEPTH_STENCIL;
        };
    }

    private static void requireSingleLayerTransfer(SemanticTextureRegion region) {
        if (region.layerCount() != 1) {
            throw new IllegalArgumentException("Texture byte promotion requires exactly one layer");
        }
    }

    private static final class ResourceEntry {
        private final SemanticResourceDescriptor descriptor;
        private long contentVersion;
        private int dependentViews;
        private boolean sourceClosed;
        private boolean ingressReservation;
        private RenderTargetWrite renderTargetWrite;

        private ResourceEntry(SemanticResourceDescriptor descriptor) {
            this.descriptor = descriptor;
        }
    }

    /** Opaque, owned attachment lookup token used only during an active semantic pass. */
    public static final class RenderTargetWrite {
        private final OwnedSemanticAssets owner;
        private final ResourceEntry textureEntry;
        private final PagedByteStore.ContentKey[] keys;
        private long lastInvalidationEpoch = Long.MIN_VALUE;

        private RenderTargetWrite(OwnedSemanticAssets owner, ResourceEntry textureEntry,
                PagedByteStore.ContentKey[] keys) {
            this.owner = owner;
            this.textureEntry = textureEntry;
            this.keys = keys;
        }
    }

    public record RenderTargetWriteResult(long contentVersion, boolean pagesInvalidated) {
        public RenderTargetWriteResult {
            if (contentVersion < 0L) throw new IllegalArgumentException("content version must be non-negative");
        }
    }

    public record State(int resources, long ownedBytes, int maximumResources, long maximumOwnedBytes,
            long changedPromotions, long unchangedPromotions, long sourceBytesCopied,
            long internalTransferBytes, long externalMutations, int fullKnownPages, int partialKnownPages) {
        public State {
            if (resources < 0 || ownedBytes < 0L || resources > maximumResources
                    || ownedBytes > maximumOwnedBytes || changedPromotions < 0L || unchangedPromotions < 0L
                    || sourceBytesCopied < 0L || internalTransferBytes < 0L || externalMutations < 0L
                    || fullKnownPages < 0 || partialKnownPages < 0) {
                throw new IllegalArgumentException("Invalid semantic asset state");
            }
        }

        public boolean bounded() {
            return resources <= maximumResources && ownedBytes <= maximumOwnedBytes;
        }
    }
}

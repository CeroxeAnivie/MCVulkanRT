package top.ceroxe.mcvulkanrt.semantic;

import java.nio.ByteOrder;
import java.nio.ByteBuffer;
import java.util.BitSet;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.Collections;
import java.util.List;
import java.util.ArrayList;

/** Sparse, bounded current-content storage shared by all semantic resources. */
final class PagedByteStore {
    private final long maximumOwnedBytes;
    private final int pageSize;
    private final byte[] transferScratch;
    private final Map<ContentKey, PagedContent> contentByPlane = new HashMap<>();
    /** Pages detached by copy-on-write but still retained by an immutable frame view. */
    private final Set<OwnedPage> detachedPages = Collections.newSetFromMap(new IdentityHashMap<>());
    /*
     * Render-target writes carry a new semantic version on every draw. Keeping a
     * resource-local index prevents one such write from scanning every texture
     * and buffer currently owned by the generic asset store just to discover
     * that the target was already invalidated by an earlier draw in the pass.
     */
    private final Map<SemanticResourceId, Set<ContentKey>> contentKeysByResource = new HashMap<>();
    private long ownedBytes;

    PagedByteStore(long maximumOwnedBytes, int pageSize) {
        this.maximumOwnedBytes = maximumOwnedBytes;
        this.pageSize = pageSize;
        this.transferScratch = new byte[pageSize];
    }

    WriteResult promote(SemanticContentSlice destination, long capacity, BorrowedByteWindow source) {
        int length = Math.toIntExact(destination.length());
        if (source.length() != length) {
            throw new IllegalArgumentException("Borrowed byte count differs from the destination slice");
        }
        if (length == 0) return WriteResult.UNCHANGED;
        ContentKey key = new ContentKey(destination.resource(), destination.plane());
        PagedContent content = contentByPlane.get(key);
        long additional = requiredPageCharge(content, capacity, destination.offset(), destination.length());
        reserve(additional);
        content = requireContent(key);
        ensurePages(content, capacity, destination.offset(), destination.length());
        // Unknown pages are written directly from the synchronous borrowed source.  The old
        // path copied every range through transferScratch before publishing it, which doubled
        // render-thread memory traffic for the overwhelmingly common first-write case.  Known
        // pages still use the scratch comparison so equal content keeps its version unchanged.
        if (!copyBorrowedBytesIfChanged(content, destination.offset(), source, 0, length)) {
            return WriteResult.UNCHANGED;
        }
        ownedBytes = Math.addExact(ownedBytes, additional);
        return new WriteResult(true, length, additional);
    }

    WriteResult promoteTexture(SemanticResourceDescriptor.Texture texture, SemanticTextureRegion destination,
            BorrowedByteWindow source) {
        if (destination.layerCount() != 1) {
            throw new IllegalArgumentException("Texture promotion requires exactly one destination layer");
        }
        int texelBytes = texture.format().byteSize();
        int rowBytes = Math.multiplyExact(destination.width(), texelBytes);
        int sourceLength = Math.multiplyExact(rowBytes, destination.height());
        if (source.length() != sourceLength) {
            throw new IllegalArgumentException("Borrowed byte count differs from the texture region");
        }
        int plane = texture.plane(destination.mipLevel(), destination.layer());
        int rowStride = Math.multiplyExact(texture.mipWidth(destination.mipLevel()), texelBytes);
        long firstRowOffset = Math.multiplyExact((long)destination.y(), rowStride)
                + Math.multiplyExact((long)destination.x(), texelBytes);
        ContentKey key = new ContentKey(destination.texture(), plane);
        PagedContent content = contentByPlane.get(key);
        long capacity = texture.contentPlaneCapacity(plane);
        long additional = requiredTexturePageCharge(content, capacity, firstRowOffset, rowStride,
                rowBytes, destination.height());
        reserve(additional);
        content = requireContent(key);
        boolean changed = false;
        for (int row = 0; row < destination.height(); ++row) {
            long rowOffset = Math.addExact(firstRowOffset, Math.multiplyExact((long)row, rowStride));
            ensurePages(content, capacity, rowOffset, rowBytes);
            changed |= copyBorrowedBytesIfChanged(content, rowOffset, source,
                    Math.multiplyExact(row, rowBytes), rowBytes);
        }
        if (!changed) return WriteResult.UNCHANGED;
        ownedBytes = Math.addExact(ownedBytes, additional);
        return new WriteResult(true, sourceLength, additional);
    }

    WriteResult copy(SemanticContentSlice source, SemanticContentSlice destination, long destinationCapacity) {
        if (source.length() != destination.length()) {
            throw new IllegalArgumentException("Resource copy lengths differ");
        }
        requireKnown(source);
        if (source.length() == 0L || ownedRangesEqual(source, destination)) return WriteResult.UNCHANGED;
        ContentKey destinationKey = new ContentKey(destination.resource(), destination.plane());
        PagedContent destinationContent = contentByPlane.get(destinationKey);
        long additional = requiredPageCharge(destinationContent, destinationCapacity,
                destination.offset(), destination.length());
        reserve(additional);
        destinationContent = requireContent(destinationKey);
        ensurePages(destinationContent, destinationCapacity, destination.offset(), destination.length());
        PagedContent sourceContent = contentByPlane.get(new ContentKey(source.resource(), source.plane()));
        boolean samePlane = source.resource().equals(destination.resource()) && source.plane() == destination.plane();
        copyOwnedBytes(sourceContent, source.offset(), destinationContent, destination.offset(),
                source.length(), samePlane);
        ownedBytes = Math.addExact(ownedBytes, additional);
        return new WriteResult(true, 0L, additional);
    }

    /**
     * Copies an owned buffer image into one texture region using the exact source grid and
     * destination row pitch from the semantic command.  The previous implementation only
     * invalidated the destination, which made atlas uploads appear as four unknown 128 KiB
     * reads even though the transient staging bytes were already owned.
     */
    WriteResult copyBufferToTexture(SemanticBufferSlice source, int sourceX, int sourceY,
            int sourceWidth, int sourceHeight, SemanticTextureRegion destination,
            SemanticResourceDescriptor.Texture texture) {
        int texelBytes = texture.format().byteSize();
        int rowBytes = Math.multiplyExact(destination.width(), texelBytes);
        long requiredSourceBytes = Math.multiplyExact(
                Math.multiplyExact((long)sourceWidth, sourceHeight), texelBytes);
        if (requiredSourceBytes > source.length()) {
            throw new IllegalArgumentException("Texture copy source grid exceeds its buffer slice");
        }
        SemanticContentSlice sourceRange = new SemanticContentSlice(source.buffer(), 0, source.offset(),
                requiredSourceBytes);
        requireKnown(sourceRange);

        int plane = texture.plane(destination.mipLevel(), destination.layer());
        long capacity = texture.contentPlaneCapacity(plane);
        int rowStride = Math.multiplyExact(texture.mipWidth(destination.mipLevel()), texelBytes);
        long firstDestinationOffset = Math.multiplyExact((long)destination.y(), rowStride)
                + Math.multiplyExact((long)destination.x(), texelBytes);
        ContentKey key = new ContentKey(destination.texture(), plane);
        PagedContent content = contentByPlane.get(key);
        long additional = requiredTexturePageCharge(content, capacity, firstDestinationOffset, rowStride,
                rowBytes, destination.height());
        reserve(additional);
        content = requireContent(key);
        boolean changed = false;
        PagedContent sourceContent = contentByPlane.get(new ContentKey(source.buffer(), 0));
        for (int row = 0; row < destination.height(); ++row) {
            long sourceOffset = Math.addExact(source.offset(), Math.multiplyExact(
                    Math.addExact(Math.multiplyExact((long)sourceY + row, sourceWidth), sourceX), texelBytes));
            long destinationOffset = Math.addExact(firstDestinationOffset,
                    Math.multiplyExact((long)row, rowStride));
            ensurePages(content, capacity, destinationOffset, rowBytes);
            SemanticContentSlice sourceRow = new SemanticContentSlice(source.buffer(), 0, sourceOffset, rowBytes);
            SemanticContentSlice destinationRow = new SemanticContentSlice(destination.texture(), plane,
                    destinationOffset, rowBytes);
            if (!ownedRangesEqual(sourceRow, destinationRow)) {
                copyOwnedBytes(sourceContent, sourceOffset, content, destinationOffset, rowBytes, false);
                changed = true;
            }
        }
        if (!changed) return WriteResult.UNCHANGED;
        ownedBytes = Math.addExact(ownedBytes, additional);
        return new WriteResult(true, 0L, additional);
    }

    void read(SemanticContentSlice source, ByteBuffer destination) {
        Objects.requireNonNull(destination, "destination");
        requireKnown(source);
        int length = Math.toIntExact(source.length());
        if (destination.remaining() < length) {
            throw new IllegalArgumentException("Destination does not have enough remaining bytes");
        }
        PagedContent content = contentByPlane.get(new ContentKey(source.resource(), source.plane()));
        long absoluteOffset = source.offset();
        int written = 0;
        while (written < length) {
            OwnedPage page = content.pages.get(absoluteOffset / pageSize);
            int pageOffset = (int)(absoluteOffset % pageSize);
            int chunk = Math.min(length - written, page.data.length - pageOffset);
            destination.put(page.data, pageOffset, chunk);
            absoluteOffset += chunk;
            written += chunk;
        }
    }

    int readInt(SemanticContentSlice source, long relativeOffset, ByteOrder order) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(order, "order");
        if (relativeOffset < 0L || relativeOffset > source.length() - 4L) {
            throw new IllegalArgumentException("Integer read exceeds owned source range");
        }
        requireKnown(source);
        long absolute = Math.addExact(source.offset(), relativeOffset);
        int first = Byte.toUnsignedInt(byteAt(source.resource(), source.plane(), absolute));
        int second = Byte.toUnsignedInt(byteAt(source.resource(), source.plane(), absolute + 1L));
        int third = Byte.toUnsignedInt(byteAt(source.resource(), source.plane(), absolute + 2L));
        int fourth = Byte.toUnsignedInt(byteAt(source.resource(), source.plane(), absolute + 3L));
        return order == ByteOrder.BIG_ENDIAN
                ? (first << 24) | (second << 16) | (third << 8) | fourth
                : first | (second << 8) | (third << 16) | (fourth << 24);
    }

    private byte byteAt(SemanticResourceId resource, int plane, long absoluteOffset) {
        PagedContent content = contentByPlane.get(new ContentKey(resource, plane));
        if (content == null) throw new IllegalStateException("Content plane is not owned");
        OwnedPage page = content.pages.get(absoluteOffset / pageSize);
        if (page == null) throw new IllegalStateException("Content page is not owned");
        return page.data[(int)(absoluteOffset % pageSize)];
    }

    /**
     * Creates a zero-copy immutable view of the requested ranges.
     *
     * <p>The old implementation copied every requested range into a new byte array at the
     * terminal OpenGL callback.  That made the callback proportional to the whole Minecraft
     * frame.  A frame view pins the already-owned pages instead; later promotions or invalidations
     * clone only pages that are actually about to change.</p>
     */
    FrameView frameView(Iterable<SemanticContentSlice> requested) {
        Objects.requireNonNull(requested, "requested");
        LinkedHashMap<SliceKey, FrameSlice> slices = new LinkedHashMap<>();
        IdentityHashMap<OwnedPage, Boolean> pinned = new IdentityHashMap<>();
        try {
            for (SemanticContentSlice slice : requested) {
                Objects.requireNonNull(slice, "requested slice");
                SliceKey key = new SliceKey(slice.resource(), slice.plane(), slice.offset(), slice.length());
                if (slices.containsKey(key)) continue;
                requireKnown(slice);
                FrameSlice frameSlice = frameSlice(slice, pinned);
                slices.put(key, frameSlice);
            }
            return new FrameView(this, List.copyOf(slices.values()), List.copyOf(pinned.keySet()));
        } catch (RuntimeException failure) {
            releaseSnapshotPages(pinned.keySet());
            throw failure;
        }
    }

    private FrameSlice frameSlice(SemanticContentSlice slice, IdentityHashMap<OwnedPage, Boolean> pinned) {
        if (slice.length() == 0L) return new FrameSlice(slice.resource(), slice.plane(),
                slice.offset(), slice.length(), 0L, List.of());
        ContentKey key = new ContentKey(slice.resource(), slice.plane());
        PagedContent content = contentByPlane.get(key);
        if (content == null) throw new IllegalStateException("Source content has not been promoted");
        long firstPage = slice.offset() / pageSize;
        long lastPage = (Math.addExact(slice.offset(), slice.length()) - 1L) / pageSize;
        ArrayList<OwnedPage> pages = new ArrayList<>(Math.toIntExact(lastPage - firstPage + 1L));
        for (long pageIndex = firstPage; pageIndex <= lastPage; ++pageIndex) {
            OwnedPage page = content.pages.get(pageIndex);
            if (page == null) throw new IllegalStateException("Source content has an unknown page");
            page.snapshotRefs = Math.addExact(page.snapshotRefs, 1);
            pinned.put(page, Boolean.TRUE);
            pages.add(page);
        }
        return new FrameSlice(slice.resource(), slice.plane(), slice.offset(), slice.length(),
                firstPage, List.copyOf(pages));
    }

    private synchronized void releaseSnapshotPages(Iterable<OwnedPage> pages) {
        for (OwnedPage page : pages) {
            if (page.snapshotRefs <= 0) throw new IllegalStateException("frame-view page pin underflow");
            --page.snapshotRefs;
            if (page.snapshotRefs == 0 && detachedPages.remove(page)) {
                ownedBytes = Math.subtractExact(ownedBytes, page.charge);
            }
        }
    }

    /** Immutable page-backed content view used by one worker-owned frame. */
    static final class FrameView implements AutoCloseable {
        private final PagedByteStore owner;
        private final List<FrameSlice> slices;
        private final List<OwnedPage> pinnedPages;
        private boolean closed;

        private FrameView(PagedByteStore owner, List<FrameSlice> slices, List<OwnedPage> pinnedPages) {
            this.owner = owner;
            this.slices = slices;
            this.pinnedPages = pinnedPages;
        }

        boolean hasKnown(SemanticContentSlice source) {
            requireOpen();
            return find(source) != null;
        }

        void read(SemanticContentSlice source, ByteBuffer destination) {
            requireOpen();
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(destination, "destination");
            FrameSlice value = find(source);
            if (value == null) throw new IllegalStateException("frame view does not contain bytes: " + source);
            if (destination.remaining() < source.length()) {
                throw new IllegalArgumentException("Destination does not have enough remaining bytes");
            }
            if (source.length() == 0L) return;
            long absolute = source.offset();
            int written = 0;
            while (written < source.length()) {
                int pageIndex = Math.toIntExact(absolute / owner.pageSize - value.firstPage);
                OwnedPage page = value.pages.get(pageIndex);
                int pageOffset = Math.toIntExact(absolute % owner.pageSize);
                int chunk = Math.min(Math.toIntExact(source.length() - written), page.data.length - pageOffset);
                destination.put(page.data, pageOffset, chunk);
                absolute += chunk;
                written += chunk;
            }
        }

        int readInt(SemanticContentSlice source, long relativeOffset, ByteOrder order) {
            requireOpen();
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(order, "order");
            if (relativeOffset < 0L || relativeOffset > source.length() - 4L) {
                throw new IllegalArgumentException("Integer read exceeds owned frame range");
            }
            if (find(source) == null) throw new IllegalStateException("frame view does not contain bytes: " + source);
            long absolute = Math.addExact(source.offset(), relativeOffset);
            int first = Byte.toUnsignedInt(byteAt(source, absolute));
            int second = Byte.toUnsignedInt(byteAt(source, absolute + 1L));
            int third = Byte.toUnsignedInt(byteAt(source, absolute + 2L));
            int fourth = Byte.toUnsignedInt(byteAt(source, absolute + 3L));
            return order == ByteOrder.BIG_ENDIAN
                    ? (first << 24) | (second << 16) | (third << 8) | fourth
                    : first | (second << 8) | (third << 16) | (fourth << 24);
        }

        long ownedBytes() {
            requireOpen();
            long total = 0L;
            for (OwnedPage page : pinnedPages) total = Math.addExact(total, page.data.length);
            return total;
        }

        private FrameSlice find(SemanticContentSlice source) {
            long end = Math.addExact(source.offset(), source.length());
            for (FrameSlice value : slices) {
                if (!value.resource.equals(source.resource()) || value.plane != source.plane()) continue;
                if (source.offset() >= value.offset && end <= Math.addExact(value.offset, value.length)) return value;
            }
            return null;
        }

        private byte byteAt(SemanticContentSlice source, long absolute) {
            FrameSlice value = find(new SemanticContentSlice(source.resource(), source.plane(), absolute, 1L));
            if (value == null) throw new IllegalStateException("frame view does not contain byte: " + source);
            int pageIndex = Math.toIntExact(absolute / owner.pageSize - value.firstPage);
            OwnedPage page = value.pages.get(pageIndex);
            return page.data[(int)(absolute % owner.pageSize)];
        }

        private void requireOpen() {
            if (closed) throw new IllegalStateException("semantic frame view is closed");
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            owner.releaseSnapshotPages(pinnedPages);
        }
    }

    private record SliceKey(SemanticResourceId resource, int plane, long offset, long length) {
    }

    private record FrameSlice(SemanticResourceId resource, int plane, long offset, long length,
            long firstPage, List<OwnedPage> pages) {
    }

    boolean hasKnown(SemanticContentSlice source) {
        if (source.length() == 0L) return true;
        ContentKey key = new ContentKey(source.resource(), source.plane());
        PagedContent content = contentByPlane.get(key);
        if (content == null) return false;
        long absoluteOffset = source.offset();
        long remaining = source.length();
        while (remaining > 0L) {
            OwnedPage page = content.pages.get(absoluteOffset / pageSize);
            if (page == null) return false;
            int pageOffset = (int)(absoluteOffset % pageSize);
            int chunk = (int)Math.min(remaining, page.data.length - pageOffset);
            if (!page.hasKnownRange(pageOffset, chunk)) return false;
            absoluteOffset += chunk;
            remaining -= chunk;
        }
        return true;
    }

    void invalidate(SemanticContentSlice slice) {
        invalidateRange(new ContentKey(slice.resource(), slice.plane()), slice.offset(), slice.length());
    }

    /**
     * Creates stable lookup keys for one framebuffer-addressable texture mip.
     * The keys are created once when the view is first used as an attachment,
     * then reused for every physical draw in that pass. This avoids allocating
     * transient region/key objects on the hot draw path without weakening the
     * byte-exact invalidation rule.
     */
    ContentKey[] textureMipKeys(SemanticResourceId texture, SemanticResourceDescriptor.Texture descriptor,
            int mipLevel) {
        if (mipLevel < 0 || mipLevel >= descriptor.mipLevels()) {
            throw new IllegalArgumentException("Texture mip level is out of range");
        }
        ContentKey[] keys = new ContentKey[descriptor.layers()];
        for (int layer = 0; layer < keys.length; ++layer) {
            keys[layer] = new ContentKey(texture, descriptor.plane(mipLevel, layer));
        }
        return keys;
    }

    /** Invalidates cached content for a pre-resolved framebuffer attachment. */
    void invalidate(ContentKey[] keys) {
        Objects.requireNonNull(keys, "keys");
        for (ContentKey key : keys) {
            invalidateRange(Objects.requireNonNull(key, "contentKey"), 0L, Long.MAX_VALUE);
        }
    }

    void invalidateTexture(SemanticResourceDescriptor.Texture texture, SemanticTextureRegion region) {
        int texelBytes = texture.format().byteSize();
        int rowBytes = Math.multiplyExact(region.width(), texelBytes);
        int rowStride = Math.multiplyExact(texture.mipWidth(region.mipLevel()), texelBytes);
        long firstRowOffset = Math.multiplyExact((long)region.y(), rowStride)
                + Math.multiplyExact((long)region.x(), texelBytes);
        for (int layer = region.layer(); layer < region.layer() + region.layerCount(); ++layer) {
            ContentKey key = new ContentKey(region.texture(), texture.plane(region.mipLevel(), layer));
            for (int row = 0; row < region.height(); ++row) {
                long rowOffset = Math.addExact(firstRowOffset, Math.multiplyExact((long)row, rowStride));
                invalidateRange(key, rowOffset, rowBytes);
            }
        }
    }

    void invalidateResource(SemanticResourceId resource) {
        releaseResource(resource);
    }

    void releaseResource(SemanticResourceId resource) {
        Set<ContentKey> keys = contentKeysByResource.remove(resource);
        if (keys == null) return;
        for (ContentKey key : keys) {
            PagedContent content = contentByPlane.remove(key);
            if (content != null) release(content);
        }
    }

    long ownedBytes() {
        return ownedBytes;
    }

    KnownPageState knownPageState() {
        int fullPages = 0;
        int partialPages = 0;
        for (PagedContent content : contentByPlane.values()) {
            for (OwnedPage page : content.pages.values()) {
                if (page.fullyKnown) ++fullPages;
                else if (page.hasPartialKnown()) ++partialPages;
            }
        }
        return new KnownPageState(fullPages, partialPages);
    }

    private long requiredPageCharge(PagedContent content, long capacity, long offset, long length) {
        if (length == 0L) return 0L;
        long firstPage = offset / pageSize;
        long lastPage = (offset + length - 1L) / pageSize;
        long charge = 0L;
        for (long pageIndex = firstPage; pageIndex <= lastPage; ++pageIndex) {
            if (content == null || !content.pages.containsKey(pageIndex)) {
                charge = Math.addExact(charge, OwnedPage.charge(pageLength(capacity, pageIndex)));
            }
        }
        return charge;
    }

    private long requiredTexturePageCharge(PagedContent content, long capacity, long firstRowOffset,
            int rowStride, int rowBytes, int height) {
        long charge = 0L;
        long lastCountedPage = -1L;
        for (int row = 0; row < height; ++row) {
            long rowOffset = Math.addExact(firstRowOffset, Math.multiplyExact((long)row, rowStride));
            long firstPage = rowOffset / pageSize;
            long lastPage = (rowOffset + rowBytes - 1L) / pageSize;
            for (long pageIndex = Math.max(firstPage, lastCountedPage + 1L);
                    pageIndex <= lastPage; ++pageIndex) {
                if (content == null || !content.pages.containsKey(pageIndex)) {
                    charge = Math.addExact(charge, OwnedPage.charge(pageLength(capacity, pageIndex)));
                }
            }
            lastCountedPage = Math.max(lastCountedPage, lastPage);
        }
        return charge;
    }

    private void reserve(long additional) {
        if (additional > maximumOwnedBytes - ownedBytes) {
            throw new IllegalStateException("Semantic owned-byte capacity exceeded: " + maximumOwnedBytes);
        }
    }

    private void ensurePages(PagedContent content, long capacity, long offset, long length) {
        if (length == 0L) return;
        long firstPage = offset / pageSize;
        long lastPage = (offset + length - 1L) / pageSize;
        for (long pageIndex = firstPage; pageIndex <= lastPage; ++pageIndex) {
            int bytes = pageLength(capacity, pageIndex);
            content.pages.computeIfAbsent(pageIndex, ignored -> new OwnedPage(bytes));
        }
    }

    private int pageLength(long capacity, long pageIndex) {
        long pageStart = Math.multiplyExact(pageIndex, pageSize);
        return Math.toIntExact(Math.min(pageSize, capacity - pageStart));
    }

    private boolean copyBorrowedBytesIfChanged(PagedContent content, long offset, BorrowedByteWindow source,
            int sourceOffset, int length) {
        long absoluteOffset = offset;
        int copied = 0;
        boolean changed = false;
        while (copied < length) {
            OwnedPage page = content.pages.get(absoluteOffset / pageSize);
            int pageOffset = (int)(absoluteOffset % pageSize);
            int chunk = Math.min(length - copied, page.data.length - pageOffset);
            boolean known = page.hasKnownRange(pageOffset, chunk);
            if (!known) {
                changed = true;
                page = writablePage(content, absoluteOffset / pageSize);
                source.copyTo(sourceOffset + copied, page.data, pageOffset, chunk);
                page.markKnown(pageOffset, chunk);
            } else {
                // Compare while the callback window is still live. The previous path copied
                // every already-known range into transferScratch before comparing, doubling
                // render-thread bandwidth and retaining a second transient byte image. A direct
                // bounded comparison preserves the same fail-closed change proof and only copies
                // when the source bytes actually differ.
                if (!source.contentEquals(sourceOffset + copied, page.data, pageOffset, chunk)) {
                    changed = true;
                    page = writablePage(content, absoluteOffset / pageSize);
                    source.copyTo(sourceOffset + copied, page.data, pageOffset, chunk);
                    page.markKnown(pageOffset, chunk);
                }
            }
            absoluteOffset += chunk;
            copied += chunk;
        }
        return changed;
    }

    private static boolean bytesEqual(byte[] left, int leftOffset, byte[] right, int rightOffset, int length) {
        return Arrays.mismatch(left, leftOffset, leftOffset + length,
                right, rightOffset, rightOffset + length) < 0;
    }

    private void requireKnown(SemanticContentSlice slice) {
        if (slice.length() == 0L) return;
        PagedContent content = contentByPlane.get(new ContentKey(slice.resource(), slice.plane()));
        if (content == null) throw new IllegalStateException("Source content has not been promoted");
        long absoluteOffset = slice.offset();
        long remaining = slice.length();
        while (remaining > 0L) {
            OwnedPage page = content.pages.get(absoluteOffset / pageSize);
            if (page == null) throw new IllegalStateException("Source content has an unknown page");
            int pageOffset = (int)(absoluteOffset % pageSize);
            int chunk = (int)Math.min(remaining, page.data.length - pageOffset);
            if (!page.hasKnownRange(pageOffset, chunk)) {
                throw new IllegalStateException("Source content has unknown bytes");
            }
            absoluteOffset += chunk;
            remaining -= chunk;
        }
    }

    private boolean ownedRangesEqual(SemanticContentSlice source, SemanticContentSlice destination) {
        PagedContent sourceContent = contentByPlane.get(new ContentKey(source.resource(), source.plane()));
        PagedContent destinationContent = contentByPlane.get(
                new ContentKey(destination.resource(), destination.plane()));
        if (destinationContent == null) return false;
        long sourceOffset = source.offset();
        long destinationOffset = destination.offset();
        long remaining = source.length();
        while (remaining > 0L) {
            OwnedPage sourcePage = sourceContent.pages.get(sourceOffset / pageSize);
            OwnedPage destinationPage = destinationContent.pages.get(destinationOffset / pageSize);
            if (destinationPage == null) return false;
            int sourceInPage = (int)(sourceOffset % pageSize);
            int destinationInPage = (int)(destinationOffset % pageSize);
            int chunk = (int)Math.min(remaining,
                    Math.min(sourcePage.data.length - sourceInPage, destinationPage.data.length - destinationInPage));
            if (!destinationPage.hasKnownRange(destinationInPage, chunk)) return false;
            for (int i = 0; i < chunk; ++i) {
                if (sourcePage.data[sourceInPage + i] != destinationPage.data[destinationInPage + i]) return false;
            }
            sourceOffset += chunk;
            destinationOffset += chunk;
            remaining -= chunk;
        }
        return true;
    }

    private void copyOwnedBytes(PagedContent source, long sourceOffset, PagedContent destination,
            long destinationOffset, long length, boolean samePlane) {
        boolean backwards = samePlane && destinationOffset > sourceOffset && destinationOffset < sourceOffset + length;
        long processed = 0L;
        while (processed < length) {
            int chunk = (int)Math.min(transferScratch.length, length - processed);
            long logicalOffset = backwards ? length - processed - chunk : processed;
            readIntoScratch(source, sourceOffset + logicalOffset, chunk);
            writeFromScratch(destination, destinationOffset + logicalOffset, chunk);
            processed += chunk;
        }
    }

    private void readIntoScratch(PagedContent source, long offset, int length) {
        int copied = 0;
        while (copied < length) {
            OwnedPage page = source.pages.get(offset / pageSize);
            int pageOffset = (int)(offset % pageSize);
            int chunk = Math.min(length - copied, page.data.length - pageOffset);
            System.arraycopy(page.data, pageOffset, transferScratch, copied, chunk);
            offset += chunk;
            copied += chunk;
        }
    }

    private void writeFromScratch(PagedContent destination, long offset, int length) {
        int copied = 0;
        while (copied < length) {
            OwnedPage page = destination.pages.get(offset / pageSize);
            int pageOffset = (int)(offset % pageSize);
            int chunk = Math.min(length - copied, page.data.length - pageOffset);
            page = writablePage(destination, offset / pageSize);
            System.arraycopy(transferScratch, copied, page.data, pageOffset, chunk);
            page.markKnown(pageOffset, chunk);
            offset += chunk;
            copied += chunk;
        }
    }

    private void invalidateRange(ContentKey key, long offset, long length) {
        PagedContent content = contentByPlane.get(key);
        if (content == null || length == 0L) return;
        if (offset == 0L && length == Long.MAX_VALUE) {
            contentByPlane.remove(key);
            Set<ContentKey> keys = contentKeysByResource.get(key.resource());
            if (keys != null) {
                keys.remove(key);
                if (keys.isEmpty()) contentKeysByResource.remove(key.resource());
            }
            release(content);
            return;
        }
        long absoluteOffset = offset;
        long remaining = length;
        while (remaining > 0L) {
            long pageIndex = absoluteOffset / pageSize;
            int pageOffset = (int)(absoluteOffset % pageSize);
            OwnedPage page = content.pages.get(pageIndex);
            int pageCapacity = page != null ? page.data.length : pageSize;
            int chunk = (int)Math.min(remaining, pageCapacity - pageOffset);
            if (page != null) {
                page = writablePage(content, pageIndex);
                if (!page.clearKnown(pageOffset, chunk)) {
                    content.pages.remove(pageIndex);
                    discardCurrentPage(page);
                }
            }
            absoluteOffset += chunk;
            remaining -= chunk;
        }
        if (content.pages.isEmpty()) removeContent(key);
    }

    private PagedContent requireContent(ContentKey key) {
        PagedContent existing = contentByPlane.get(key);
        if (existing != null) return existing;
        PagedContent created = new PagedContent();
        contentByPlane.put(key, created);
        contentKeysByResource.computeIfAbsent(key.resource(), ignored -> new HashSet<>()).add(key);
        return created;
    }

    private void removeContent(ContentKey key) {
        contentByPlane.remove(key);
        Set<ContentKey> keys = contentKeysByResource.get(key.resource());
        if (keys == null) return;
        keys.remove(key);
        if (keys.isEmpty()) contentKeysByResource.remove(key.resource());
    }

    private OwnedPage writablePage(PagedContent content, long pageIndex) {
        OwnedPage page = content.pages.get(pageIndex);
        if (page == null) throw new IllegalStateException("content page is missing: " + pageIndex);
        if (page.snapshotRefs == 0) return page;
        /*
         * A pinned frame view makes the old page live after the current store switches to the
         * replacement.  The replacement is therefore a real additional ownership charge, even
         * when the logical destination page already exists.  The old implementation only
         * reserved pages created by ensurePages(); a write to a pinned page could consequently
         * push ownedBytes past maximumOwnedBytes and make the later diagnostic state() call throw
         * on the Render thread.  Reserve before publishing the replacement so the invariant is
         * maintained at every mutation boundary and the worker can reject the operation cleanly.
         */
        reserve(page.charge);
        OwnedPage copy = page.copy();
        content.pages.put(pageIndex, copy);
        detachedPages.add(page);
        ownedBytes = Math.addExact(ownedBytes, copy.charge);
        return copy;
    }

    private void discardCurrentPage(OwnedPage page) {
        if (page.snapshotRefs == 0) ownedBytes = Math.subtractExact(ownedBytes, page.charge);
        else detachedPages.add(page);
    }

    private void release(PagedContent content) {
        for (OwnedPage page : content.pages.values()) {
            if (page.snapshotRefs == 0) ownedBytes = Math.subtractExact(ownedBytes, page.charge);
            else detachedPages.add(page);
        }
    }

    record WriteResult(boolean changed, long sourceBytesCopied, long newlyOwnedBytes) {
        private static final WriteResult UNCHANGED = new WriteResult(false, 0L, 0L);
    }

    record KnownPageState(int fullPages, int partialPages) {
        KnownPageState {
            if (fullPages < 0 || partialPages < 0) throw new IllegalArgumentException("Negative known-page count");
        }
    }

    record ContentKey(SemanticResourceId resource, int plane) {
    }

    private static final class PagedContent {
        private final Map<Long, OwnedPage> pages = new HashMap<>();
    }

    private static final class OwnedPage {
        private static final int MAXIMUM_COMPACT_RANGES = 64;

        private final byte[] data;
        private final long charge;
        private int snapshotRefs;
        /*
         * Terrain uploads normally cover whole pages.  Eagerly constructing a
         * bit per byte for those pages used an additional 12.5% heap and was
         * the largest remaining capture allocation in JFR.  A full-page flag
         * represents the common case exactly.  Partial updates are also
         * commonly a handful of contiguous upload spans, so they stay as
         * merged ranges until their shape is genuinely too fragmented for that
         * form.  The bitmap remains the exact fallback for the pathological
         * case; no byte is treated as known without source evidence.
         */
        private boolean fullyKnown;
        private int[] compactRanges;
        private int compactRangeCount;
        private BitSet sparseKnown;

        private OwnedPage(int bytes) {
            this.data = new byte[bytes];
            this.charge = charge(bytes);
        }

        private OwnedPage copy() {
            OwnedPage copy = new OwnedPage(data.length);
            System.arraycopy(data, 0, copy.data, 0, data.length);
            copy.fullyKnown = fullyKnown;
            copy.compactRanges = compactRanges == null ? null : compactRanges.clone();
            copy.compactRangeCount = compactRangeCount;
            copy.sparseKnown = sparseKnown == null ? null : (BitSet)sparseKnown.clone();
            return copy;
        }

        private boolean hasKnownRange(int offset, int length) {
            if (fullyKnown) return true;
            int end = offset + length;
            if (sparseKnown != null) return sparseKnown.nextClearBit(offset) >= end;
            for (int index = 0; index < compactRangeCount; ++index) {
                int start = compactRanges[index * 2];
                if (offset < start) return false;
                if (end <= compactRanges[index * 2 + 1]) return true;
            }
            return false;
        }

        private void markKnown(int offset, int length) {
            if (fullyKnown) return;
            int end = offset + length;
            if (offset == 0 && end == data.length) {
                fullyKnown = true;
                compactRanges = null;
                compactRangeCount = 0;
                sparseKnown = null;
                return;
            }
            if (sparseKnown != null) {
                sparseKnown.set(offset, end);
                if (sparseKnown.nextClearBit(0) >= data.length) setFullyKnown();
                return;
            }
            addCompactRange(offset, end);
            if (compactRangeCount == 1 && compactRanges[0] == 0 && compactRanges[1] == data.length) {
                setFullyKnown();
            } else if (compactRangeCount > MAXIMUM_COMPACT_RANGES) {
                promoteCompactRangesToBitmap();
            }
        }

        /** Returns whether the page still has any known bytes after the clear. */
        private boolean clearKnown(int offset, int length) {
            int end = offset + length;
            if (offset == 0 && end == data.length) {
                fullyKnown = false;
                compactRanges = null;
                compactRangeCount = 0;
                sparseKnown = null;
                return false;
            }
            if (fullyKnown) {
                fullyKnown = false;
                compactRanges = new int[] {0, data.length};
                compactRangeCount = 1;
            }
            if (sparseKnown != null) {
                sparseKnown.clear(offset, end);
                return !sparseKnown.isEmpty();
            }
            return clearCompactRange(offset, end);
        }

        private boolean hasPartialKnown() {
            return compactRangeCount > 0 || sparseKnown != null && !sparseKnown.isEmpty();
        }

        private void setFullyKnown() {
            fullyKnown = true;
            compactRanges = null;
            compactRangeCount = 0;
            sparseKnown = null;
        }

        private void addCompactRange(int start, int end) {
            int first = 0;
            while (first < compactRangeCount && compactRanges[first * 2 + 1] < start) ++first;
            int last = first;
            while (last < compactRangeCount && compactRanges[last * 2] <= end) {
                start = Math.min(start, compactRanges[last * 2]);
                end = Math.max(end, compactRanges[last * 2 + 1]);
                ++last;
            }
            ensureCompactRangeCapacity(compactRangeCount - (last - first) + 1);
            int trailingValues = (compactRangeCount - last) * 2;
            if (trailingValues > 0) {
                System.arraycopy(compactRanges, last * 2, compactRanges, (first + 1) * 2, trailingValues);
            }
            compactRanges[first * 2] = start;
            compactRanges[first * 2 + 1] = end;
            compactRangeCount = compactRangeCount - (last - first) + 1;
        }

        private boolean clearCompactRange(int start, int end) {
            for (int index = 0; index < compactRangeCount; ) {
                int rangeStart = compactRanges[index * 2];
                int rangeEnd = compactRanges[index * 2 + 1];
                if (end <= rangeStart) break;
                if (start >= rangeEnd) {
                    ++index;
                    continue;
                }
                if (start <= rangeStart && end >= rangeEnd) {
                    int trailingValues = (compactRangeCount - index - 1) * 2;
                    if (trailingValues > 0) {
                        System.arraycopy(compactRanges, (index + 1) * 2, compactRanges, index * 2, trailingValues);
                    }
                    --compactRangeCount;
                    continue;
                }
                if (start <= rangeStart) {
                    compactRanges[index * 2] = end;
                    return true;
                }
                if (end >= rangeEnd) {
                    compactRanges[index * 2 + 1] = start;
                    ++index;
                    continue;
                }
                ensureCompactRangeCapacity(compactRangeCount + 1);
                int trailingValues = (compactRangeCount - index - 1) * 2;
                if (trailingValues > 0) {
                    System.arraycopy(compactRanges, (index + 1) * 2, compactRanges, (index + 2) * 2, trailingValues);
                }
                compactRanges[index * 2 + 1] = start;
                compactRanges[(index + 1) * 2] = end;
                compactRanges[(index + 1) * 2 + 1] = rangeEnd;
                ++compactRangeCount;
                return true;
            }
            return compactRangeCount > 0;
        }

        private void ensureCompactRangeCapacity(int requiredRanges) {
            int requiredValues = Math.multiplyExact(requiredRanges, 2);
            if (compactRanges != null && compactRanges.length >= requiredValues) return;
            int current = compactRanges == null ? 0 : compactRanges.length;
            int capacity = Math.max(4, current);
            while (capacity < requiredValues) capacity = Math.multiplyExact(capacity, 2);
            int[] replacement = new int[capacity];
            if (compactRanges != null) System.arraycopy(compactRanges, 0, replacement, 0, compactRangeCount * 2);
            compactRanges = replacement;
        }

        private void promoteCompactRangesToBitmap() {
            BitSet bitmap = new BitSet();
            for (int index = 0; index < compactRangeCount; ++index) {
                bitmap.set(compactRanges[index * 2], compactRanges[index * 2 + 1]);
            }
            compactRanges = null;
            compactRangeCount = 0;
            sparseKnown = bitmap;
            if (sparseKnown.nextClearBit(0) >= data.length) {
                fullyKnown = true;
                sparseKnown = null;
            }
        }

        private static long charge(int bytes) {
            return Math.addExact(bytes, (bytes + 7L) / 8L);
        }
    }
}

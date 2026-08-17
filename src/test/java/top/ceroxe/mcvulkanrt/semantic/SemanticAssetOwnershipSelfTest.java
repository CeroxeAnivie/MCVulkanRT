package top.ceroxe.mcvulkanrt.semantic;

import java.lang.reflect.Field;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collection;
import java.util.Queue;
import java.util.concurrent.Executor;

public final class SemanticAssetOwnershipSelfTest {
    private SemanticAssetOwnershipSelfTest() {
    }

    public static void main(String[] args) {
        verifyContentEqualityControlsPromotion();
        verifyTextureRegionPromotion();
        verifyOwnedCopiesAndInvalidation();
        verifyTextureViewRetainsClosedTextureStorage();
        verifyHardCapacityLimits();
        verifyBorrowLifetimeEnforcement();
        verifyStoreCannotRetainBorrowedBuffersOrWorkQueues();
        System.out.println("SEMANTIC_ASSET_OWNERSHIP_OK");
    }

    private static void verifyTextureRegionPromotion() {
        OwnedSemanticAssets assets = new OwnedSemanticAssets(2, 32 * 1024L, 256);
        SemanticResourceId textureId = new SemanticResourceId(5L);
        SemanticResourceDescriptor.Texture texture = new SemanticResourceDescriptor.Texture(0L,
                SemanticFormat.RGBA8_UNORM, 64, 4, 1, 1, false);
        assets.register(textureId, texture);
        SemanticTextureRegion region = new SemanticTextureRegion(textureId, 0, 0, 1, 0, 62, 4);
        byte[] pixels = new byte[62 * 4 * 4];
        for (int i = 0; i < pixels.length; ++i) pixels[i] = (byte)(i * 17);

        try (BorrowedByteWindow bytes = BorrowedByteWindow.open(ByteBuffer.wrap(pixels))) {
            ContentPromotion promotion = assets.promoteTexture(region, bytes);
            require(promotion.changed() && promotion.resourceVersion() == 1L,
                    "texture region was not promoted atomically");
        }
        ByteBuffer equivalent = ByteBuffer.allocateDirect(pixels.length).put(pixels).flip();
        try (BorrowedByteWindow bytes = BorrowedByteWindow.open(equivalent)) {
            ContentPromotion promotion = assets.promoteTexture(region, bytes);
            require(!promotion.changed() && promotion.resourceVersion() == 1L,
                    "equivalent texture bytes advanced the content version");
        }
        require(Arrays.equals(pixels, readTextureRegion(assets, texture, region)),
                "texture row layout changed during ownership promotion");

        SemanticTextureRegion invalidated = new SemanticTextureRegion(textureId, 0, 0, 10, 1, 4, 1);
        assets.markExternallyModified(invalidated);
        expectFailure(() -> readTextureRegion(assets, texture, region),
                "partially invalidated texture content remained fully readable");
        SemanticContentSlice unaffectedRow = new SemanticContentSlice(textureId, texture.plane(0, 0),
                4L, 6L * 4L);
        assets.read(unaffectedRow, ByteBuffer.allocate(Math.toIntExact(unaffectedRow.length())));
    }

    private static void verifyContentEqualityControlsPromotion() {
        OwnedSemanticAssets assets = new OwnedSemanticAssets(4, 32 * 1024L, 256);
        SemanticResourceId buffer = new SemanticResourceId(1L);
        assets.register(buffer, new SemanticResourceDescriptor.Buffer(7L, 1024L));
        SemanticContentSlice slice = new SemanticContentSlice(buffer, 0, 250L, 12L);
        byte[] expected = new byte[] {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11};

        ContentPromotion first;
        try (BorrowedByteWindow bytes = BorrowedByteWindow.open(ByteBuffer.wrap(expected.clone()))) {
            first = assets.promote(slice, bytes);
        }
        require(first.changed() && first.resourceVersion() == 1L && first.sourceBytesCopied() == expected.length,
                "first ownership promotion was not recorded exactly once");

        ByteBuffer equivalent = ByteBuffer.allocateDirect(expected.length);
        equivalent.put(expected).flip();
        ContentPromotion second;
        try (BorrowedByteWindow bytes = BorrowedByteWindow.open(equivalent)) {
            second = assets.promote(slice, bytes);
        }
        require(!second.changed() && second.resourceVersion() == 1L && second.sourceBytesCopied() == 0L,
                "equivalent content from a different object caused a rebuild");

        byte[] changed = expected.clone();
        changed[5] = 99;
        try (BorrowedByteWindow bytes = BorrowedByteWindow.open(ByteBuffer.wrap(changed))) {
            ContentPromotion third = assets.promote(slice, bytes);
            require(third.changed() && third.resourceVersion() == 2L
                            && third.sourceBytesCopied() == changed.length,
                    "real content change did not replace the current owned bytes");
        }

        ByteBuffer readback = ByteBuffer.allocate(changed.length);
        assets.read(slice, readback);
        require(Arrays.equals(changed, readback.array()), "owned bytes differ from their promoted source");
        OwnedSemanticAssets.State state = assets.state();
        require(state.changedPromotions() == 2L && state.unchangedPromotions() == 1L
                        && state.sourceBytesCopied() == changed.length * 2L && state.bounded(),
                "promotion accounting is inconsistent");
    }

    private static void verifyOwnedCopiesAndInvalidation() {
        OwnedSemanticAssets assets = new OwnedSemanticAssets(4, 32 * 1024L, 256);
        SemanticResourceId source = new SemanticResourceId(10L);
        SemanticResourceId destination = new SemanticResourceId(11L);
        assets.register(source, new SemanticResourceDescriptor.Buffer(0L, 1024L));
        assets.register(destination, new SemanticResourceDescriptor.Buffer(0L, 1024L));
        byte[] payload = new byte[300];
        for (int i = 0; i < payload.length; ++i) payload[i] = (byte)(i * 31);
        SemanticContentSlice sourceSlice = new SemanticContentSlice(source, 0, 100L, payload.length);
        SemanticContentSlice destinationSlice = new SemanticContentSlice(destination, 0, 333L, payload.length);
        try (BorrowedByteWindow bytes = BorrowedByteWindow.open(ByteBuffer.wrap(payload))) {
            assets.promote(sourceSlice, bytes);
        }
        ContentPromotion copied = assets.copy(sourceSlice, destinationSlice);
        require(copied.changed() && copied.sourceBytesCopied() == 0L,
                "owned resource copy was misreported as a borrowed promotion");
        ByteBuffer readback = ByteBuffer.allocate(payload.length);
        assets.read(destinationSlice, readback);
        require(Arrays.equals(payload, readback.array()), "owned resource copy changed byte order or range");

        ContentPromotion duplicateCopy = assets.copy(sourceSlice, destinationSlice);
        require(!duplicateCopy.changed(), "equivalent owned copy advanced the destination version");

        SemanticContentSlice overlappingDestination = new SemanticContentSlice(source, 0, 120L, payload.length);
        assets.copy(sourceSlice, overlappingDestination);
        ByteBuffer overlapReadback = ByteBuffer.allocate(payload.length);
        assets.read(overlappingDestination, overlapReadback);
        require(Arrays.equals(payload, overlapReadback.array()), "overlapping owned copy violated memmove ordering");

        long beforeInvalidation = assets.contentVersion(destination);
        long afterInvalidation = assets.markExternallyModified(destination);
        require(afterInvalidation == beforeInvalidation + 1L, "external mutation did not advance content version");
        expectFailure(() -> assets.read(destinationSlice, ByteBuffer.allocate(payload.length)),
                "invalidated bytes remained readable");

        long ownedBeforeClose = assets.state().ownedBytes();
        require(ownedBeforeClose > 0L, "test did not establish owned storage");
        assets.close(source);
        assets.close(destination);
        require(assets.state().resources() == 0 && assets.state().ownedBytes() == 0L,
                "resource close retained owned pages");
    }

    private static void verifyHardCapacityLimits() {
        OwnedSemanticAssets resourceLimited = new OwnedSemanticAssets(1, 4096L, 256);
        resourceLimited.register(new SemanticResourceId(20L), new SemanticResourceDescriptor.Buffer(0L, 1L));
        expectFailure(() -> resourceLimited.register(new SemanticResourceId(21L),
                new SemanticResourceDescriptor.Buffer(0L, 1L)), "resource capacity did not reject growth");

        OwnedSemanticAssets byteLimited = new OwnedSemanticAssets(1, 100L, 256);
        SemanticResourceId buffer = new SemanticResourceId(22L);
        byteLimited.register(buffer, new SemanticResourceDescriptor.Buffer(0L, 256L));
        try (BorrowedByteWindow bytes = BorrowedByteWindow.open(ByteBuffer.wrap(new byte[] {1}))) {
            expectFailure(() -> byteLimited.promote(new SemanticContentSlice(buffer, 0, 0L, 1L), bytes),
                    "owned-byte capacity did not reject page allocation");
        }
        require(byteLimited.state().ownedBytes() == 0L && byteLimited.contentVersion(buffer) == 0L,
                "failed capacity check partially mutated the asset store");
    }

    private static void verifyTextureViewRetainsClosedTextureStorage() {
        OwnedSemanticAssets assets = new OwnedSemanticAssets(4, 4096L, 256);
        SemanticResourceId texture = new SemanticResourceId(30L);
        SemanticResourceId view = new SemanticResourceId(31L);
        SemanticResourceId lateView = new SemanticResourceId(32L);
        SemanticResourceDescriptor.Texture descriptor = new SemanticResourceDescriptor.Texture(0L,
                SemanticFormat.RGBA8_UNORM, 4, 4, 1, 1, false);
        assets.register(texture, descriptor);
        assets.register(view, new SemanticResourceDescriptor.TextureView(texture, 0, 1));
        try (BorrowedByteWindow bytes = BorrowedByteWindow.open(ByteBuffer.wrap(new byte[] {1, 2, 3, 4}))) {
            assets.promote(new SemanticContentSlice(texture, 0, 0L, 4L), bytes);
        }

        assets.close(texture);
        require(assets.state().resources() == 2 && assets.state().ownedBytes() > 0L,
                "closing a viewed texture released storage still owned by its view");
        expectFailure(() -> assets.descriptor(texture), "closed texture handle remained directly accessible");
        expectFailure(() -> assets.register(lateView,
                new SemanticResourceDescriptor.TextureView(texture, 0, 1)),
                "a new view was created from a closed texture handle");

        assets.close(view);
        require(assets.state().resources() == 0 && assets.state().ownedBytes() == 0L,
                "closing the last view did not release retained texture storage");
    }

    private static void verifyBorrowLifetimeEnforcement() {
        BorrowedByteWindow bytes = BorrowedByteWindow.open(ByteBuffer.wrap(new byte[] {7, 8, 9}));
        require(bytes.get(1) == 8, "borrowed byte access failed while the window was open");
        bytes.close();
        expectFailure(bytes::length, "closed borrowed bytes remained accessible");
    }

    private static byte[] readTextureRegion(OwnedSemanticAssets assets,
            SemanticResourceDescriptor.Texture texture, SemanticTextureRegion region) {
        int texelBytes = texture.format().byteSize();
        int rowBytes = region.width() * texelBytes;
        int rowStride = texture.mipWidth(region.mipLevel()) * texelBytes;
        byte[] result = new byte[rowBytes * region.height()];
        for (int row = 0; row < region.height(); ++row) {
            long offset = (long)(region.y() + row) * rowStride + (long)region.x() * texelBytes;
            ByteBuffer destination = ByteBuffer.wrap(result, row * rowBytes, rowBytes).slice();
            assets.read(new SemanticContentSlice(region.texture(), texture.plane(region.mipLevel(), region.layer()),
                    offset, rowBytes), destination);
        }
        return result;
    }

    private static void verifyStoreCannotRetainBorrowedBuffersOrWorkQueues() {
        for (Field field : OwnedSemanticAssets.class.getDeclaredFields()) {
            Class<?> type = field.getType();
            require(!Buffer.class.isAssignableFrom(type), "asset store retains a borrowed Buffer: " + field);
            require(!Collection.class.isAssignableFrom(type), "asset store retains command history: " + field);
            require(!Queue.class.isAssignableFrom(type), "asset store owns a work queue: " + field);
            require(!Executor.class.isAssignableFrom(type), "asset store owns an executor: " + field);
        }
    }

    private static void expectFailure(Runnable action, String message) {
        try {
            action.run();
        } catch (IllegalArgumentException | IllegalStateException | IndexOutOfBoundsException expected) {
            return;
        }
        throw new AssertionError(message);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

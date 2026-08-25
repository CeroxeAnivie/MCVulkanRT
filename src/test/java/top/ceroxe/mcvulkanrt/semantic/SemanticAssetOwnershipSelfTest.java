package top.ceroxe.mcvulkanrt.semantic;

import java.lang.reflect.Field;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.Executor;

public final class SemanticAssetOwnershipSelfTest {
    private SemanticAssetOwnershipSelfTest() {
    }

    public static void main(String[] args) {
        verifyContentEqualityControlsPromotion();
        verifyWholePageKnowledgeStaysBitmapFreeUntilPartialStateIsRequired();
        verifyTextureRegionPromotion();
        verifyOwnedCopiesAndInvalidation();
        verifyFrameSnapshotUsesCopyOnWritePages();
        verifyTextureViewRetainsClosedTextureStorage();
        verifyCaptureDescriptorSurvivesSourceClose();
        verifyRenderTargetInvalidationIsConfinedToAttachedMip();
        verifyLayeredRegionInvalidationAndSingleLayerPromotionGate();
        verifyRepeatedRenderTargetWritesPreserveUnrelatedOwnedContent();
        verifyHardCapacityLimits();
        verifyBorrowLifetimeEnforcement();
        verifyStoreCannotRetainBorrowedBuffersOrWorkQueues();
        System.out.println("SEMANTIC_ASSET_OWNERSHIP_OK");
    }

    private static void verifyTextureRegionPromotion() {
        OwnedSemanticAssets assets = new OwnedSemanticAssets(2, 32 * 1024L, 256);
        SemanticResourceId textureId = new SemanticResourceId(5L);
        SemanticResourceDescriptor.Texture texture = new SemanticResourceDescriptor.Texture(0L,
                SemanticFormat.RGBA8_UNORM, 64, 4, 1, 1, false,
                SemanticTextureDimension.TEXTURE_2D, 1, 1);
        assets.register(textureId, texture);
        SemanticTextureRegion region = new SemanticTextureRegion(textureId, 0, 0, 1, 0, 0, 62, 4);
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

        SemanticTextureRegion invalidated = new SemanticTextureRegion(textureId, 0, 0, 1, 10, 1, 4, 1);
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

    private static void verifyWholePageKnowledgeStaysBitmapFreeUntilPartialStateIsRequired() {
        OwnedSemanticAssets assets = new OwnedSemanticAssets(1, 4096L, 256);
        SemanticResourceId buffer = new SemanticResourceId(3L);
        assets.register(buffer, new SemanticResourceDescriptor.Buffer(0L, 256L));
        SemanticContentSlice wholePage = new SemanticContentSlice(buffer, 0, 0L, 256L);
        byte[] bytes = new byte[256];
        Arrays.fill(bytes, (byte)0x5A);
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(ByteBuffer.wrap(bytes))) {
            assets.promote(wholePage, borrowed);
        }
        OwnedSemanticAssets.State complete = assets.state();
        require(complete.fullKnownPages() == 1 && complete.partialKnownPages() == 0,
                "a complete owned page allocated byte-granular validity state");

        assets.markExternallyModified(new SemanticContentSlice(buffer, 0, 37L, 1L));
        OwnedSemanticAssets.State partial = assets.state();
        require(partial.fullKnownPages() == 0 && partial.partialKnownPages() == 1,
                "a partial invalidation did not retain exact byte-range knowledge");
        assets.read(new SemanticContentSlice(buffer, 0, 0L, 37L), ByteBuffer.allocate(37));
        expectFailure(() -> assets.read(new SemanticContentSlice(buffer, 0, 37L, 1L), ByteBuffer.allocate(1)),
                "partially invalidated byte was still readable");

        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(ByteBuffer.wrap(bytes))) {
            assets.promote(wholePage, borrowed);
        }
        OwnedSemanticAssets.State restored = assets.state();
        require(restored.fullKnownPages() == 1 && restored.partialKnownPages() == 0,
                "a complete rewrite did not compact known-byte state back to whole-page form");

        SemanticResourceId fragmentedBuffer = new SemanticResourceId(4L);
        assets.close(buffer);
        assets.register(fragmentedBuffer, new SemanticResourceDescriptor.Buffer(0L, 256L));
        for (int index = 0; index < 65; ++index) {
            byte value = (byte)(index + 1);
            SemanticContentSlice byteSlice = new SemanticContentSlice(fragmentedBuffer, 0, index * 2L, 1L);
            try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(ByteBuffer.wrap(new byte[] {value}))) {
                assets.promote(byteSlice, borrowed);
            }
            ByteBuffer readback = ByteBuffer.allocate(1);
            assets.read(byteSlice, readback);
            require(readback.array()[0] == value, "fragmented known byte changed during range promotion");
        }
        require(assets.state().partialKnownPages() == 1,
                "fragmented ownership did not retain partial-page knowledge");
        expectFailure(() -> assets.read(new SemanticContentSlice(fragmentedBuffer, 0, 0L, 2L),
                ByteBuffer.allocate(2)), "fragmented partial knowledge treated an unknown byte as readable");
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

    private static void verifyFrameSnapshotUsesCopyOnWritePages() {
        OwnedSemanticAssets assets = new OwnedSemanticAssets(1, 4096L, 256);
        SemanticResourceId id = new SemanticResourceId(12L);
        SemanticResourceDescriptor.Buffer descriptor = new SemanticResourceDescriptor.Buffer(0L, 256L);
        SemanticContentSlice slice = new SemanticContentSlice(id, 0, 0L, 256L);
        assets.register(id, descriptor);
        byte[] first = new byte[256];
        Arrays.fill(first, (byte) 7);
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(ByteBuffer.wrap(first))) {
            assets.promote(slice, borrowed);
        }
        long ownedBeforeSnapshot = assets.state().ownedBytes();
        AutoCloseable closable = (AutoCloseable) assets.ownedViewFor(List.of(slice));
        SemanticAssetView view = (SemanticAssetView) closable;

        byte[] second = new byte[256];
        Arrays.fill(second, (byte) 9);
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(ByteBuffer.wrap(second))) {
            assets.promote(slice, borrowed);
        }
        ByteBuffer oldView = ByteBuffer.allocate(256);
        view.readKnown(slice, oldView);
        require(oldView.array()[0] == 7, "frame snapshot observed a later source mutation");
        ByteBuffer current = ByteBuffer.allocate(256);
        assets.read(slice, current);
        require(current.array()[0] == 9, "live owned store did not receive the later mutation");
        require(assets.state().ownedBytes() == ownedBeforeSnapshot * 2L,
                "copy-on-write did not account for one pinned replacement page");

        try {
            closable.close();
        } catch (Exception failure) {
            throw new AssertionError("frame snapshot close failed", failure);
        }
        assets.close(id);
        require(assets.state().ownedBytes() == 0L,
                "closing a frame snapshot left detached pages resident");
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

        // A 256-byte page charges its exact data plus the compact known-range metadata (288
        // bytes total).  Leave capacity for the initial page but not for its pinned COW copy.
        OwnedSemanticAssets cowLimited = new OwnedSemanticAssets(1, 288L, 256);
        SemanticResourceId cowBuffer = new SemanticResourceId(23L);
        SemanticContentSlice cowSlice = new SemanticContentSlice(cowBuffer, 0, 0L, 256L);
        cowLimited.register(cowBuffer, new SemanticResourceDescriptor.Buffer(0L, 256L));
        try (BorrowedByteWindow first = BorrowedByteWindow.open(ByteBuffer.wrap(new byte[256]))) {
            cowLimited.promote(cowSlice, first);
        }
        AutoCloseable pinned = (AutoCloseable) cowLimited.ownedViewFor(List.of(cowSlice));
        try {
            byte[] changed = new byte[256];
            Arrays.fill(changed, (byte) 1);
            try (BorrowedByteWindow second = BorrowedByteWindow.open(ByteBuffer.wrap(changed))) {
                expectFailure(() -> cowLimited.promote(cowSlice, second),
                        "pinned-page COW exceeded capacity without rejection");
            }
            require(cowLimited.state().ownedBytes() == 288L && cowLimited.contentVersion(cowBuffer) == 1L,
                    "pinned-page capacity rejection mutated ownership or version");
        } finally {
            try {
                pinned.close();
            } catch (Exception failure) {
                throw new AssertionError("pinned-page capacity view close failed", failure);
            }
            cowLimited.close(cowBuffer);
        }
    }

    private static void verifyTextureViewRetainsClosedTextureStorage() {
        OwnedSemanticAssets assets = new OwnedSemanticAssets(4, 4096L, 256);
        SemanticResourceId texture = new SemanticResourceId(30L);
        SemanticResourceId view = new SemanticResourceId(31L);
        SemanticResourceId lateView = new SemanticResourceId(32L);
        SemanticResourceDescriptor.Texture descriptor = new SemanticResourceDescriptor.Texture(0L,
                SemanticFormat.RGBA8_UNORM, 4, 4, 1, 1, false,
                SemanticTextureDimension.TEXTURE_2D, 1, 1);
        assets.register(texture, descriptor);
        assets.register(view, new SemanticResourceDescriptor.TextureView(texture, 0, 1, 0, 1,
                SemanticTextureViewDimension.TEXTURE_2D, SemanticTextureAspect.COLOR));
        try (BorrowedByteWindow bytes = BorrowedByteWindow.open(ByteBuffer.wrap(new byte[] {1, 2, 3, 4}))) {
            assets.promote(new SemanticContentSlice(texture, 0, 0L, 4L), bytes);
        }

        assets.close(texture);
        require(assets.state().resources() == 2 && assets.state().ownedBytes() > 0L,
                "closing a viewed texture released storage still owned by its view");
        expectFailure(() -> assets.descriptor(texture), "closed texture handle remained directly accessible");
        expectFailure(() -> assets.register(lateView,
                new SemanticResourceDescriptor.TextureView(texture, 0, 1, 0, 1,
                        SemanticTextureViewDimension.TEXTURE_2D, SemanticTextureAspect.COLOR)),
                "a new view was created from a closed texture handle");

        assets.close(view);
        require(assets.state().resources() == 0 && assets.state().ownedBytes() == 0L,
                "closing the last view did not release retained texture storage");
    }

    private static void verifyCaptureDescriptorSurvivesSourceClose() {
        OwnedSemanticAssets assets = new OwnedSemanticAssets(2, 256L);
        SemanticResourceId buffer = new SemanticResourceId(90L);
        SemanticResourceDescriptor.Buffer descriptor = new SemanticResourceDescriptor.Buffer(0L, 16L);
        assets.register(buffer, descriptor);
        assets.retainForCapture(buffer);
        assets.close(buffer);
        require(assets.descriptorForCapture(buffer).equals(descriptor),
                "capture hold did not preserve the closed resource descriptor");
        expectFailure(() -> assets.descriptor(buffer),
                "ordinary descriptor lookup crossed a closed source lifetime");
        assets.releaseCapture(buffer);
        require(assets.state().resources() == 0,
                "capture descriptor release did not retire the closed resource");
    }

    private static void verifyRepeatedRenderTargetWritesPreserveUnrelatedOwnedContent() {
        OwnedSemanticAssets assets = new OwnedSemanticAssets(4, 4096L, 256);
        SemanticResourceDescriptor.Texture descriptor = new SemanticResourceDescriptor.Texture(0L,
                SemanticFormat.RGBA8_UNORM, 4, 4, 1, 1, false,
                SemanticTextureDimension.TEXTURE_2D, 1, 1);
        SemanticResourceId renderedTexture = new SemanticResourceId(40L);
        SemanticResourceId renderedView = new SemanticResourceId(41L);
        SemanticResourceId retainedTexture = new SemanticResourceId(42L);
        SemanticResourceId retainedView = new SemanticResourceId(43L);
        assets.register(renderedTexture, descriptor);
        assets.register(renderedView, new SemanticResourceDescriptor.TextureView(renderedTexture, 0, 1, 0, 1,
                SemanticTextureViewDimension.TEXTURE_2D, SemanticTextureAspect.COLOR));
        assets.register(retainedTexture, descriptor);
        assets.register(retainedView, new SemanticResourceDescriptor.TextureView(retainedTexture, 0, 1, 0, 1,
                SemanticTextureViewDimension.TEXTURE_2D, SemanticTextureAspect.COLOR));

        SemanticContentSlice renderedBytes = new SemanticContentSlice(renderedTexture, 0, 0L, 4L);
        SemanticContentSlice retainedBytes = new SemanticContentSlice(retainedTexture, 0, 0L, 4L);
        try (BorrowedByteWindow bytes = BorrowedByteWindow.open(ByteBuffer.wrap(new byte[] {1, 2, 3, 4}))) {
            assets.promote(renderedBytes, bytes);
        }
        try (BorrowedByteWindow bytes = BorrowedByteWindow.open(ByteBuffer.wrap(new byte[] {5, 6, 7, 8}))) {
            assets.promote(retainedBytes, bytes);
        }

        for (long expectedVersion = 2L; expectedVersion <= 1025L; ++expectedVersion) {
            require(assets.markTextureViewExternallyModified(renderedView) == expectedVersion,
                    "render-target write did not advance exactly one texture version");
        }
        expectFailure(() -> assets.read(renderedBytes, ByteBuffer.allocate(4)),
                "render-target writes retained stale CPU-owned color data");
        ByteBuffer retainedReadback = ByteBuffer.allocate(4);
        assets.read(retainedBytes, retainedReadback);
        require(Arrays.equals(new byte[] {5, 6, 7, 8}, retainedReadback.array()),
                "render-target invalidation crossed into an unrelated texture");

        assets.close(renderedView);
        assets.close(renderedTexture);
        assets.close(retainedView);
        assets.close(retainedTexture);
        require(assets.state().resources() == 0 && assets.state().ownedBytes() == 0L,
                "repeated render-target invalidation retained closed texture pages");
    }

    private static void verifyRenderTargetInvalidationIsConfinedToAttachedMip() {
        OwnedSemanticAssets assets = new OwnedSemanticAssets(2, 32 * 1024L, 256);
        SemanticResourceId textureId = new SemanticResourceId(44L);
        SemanticResourceId attachmentView = new SemanticResourceId(45L);
        SemanticResourceDescriptor.Texture texture = new SemanticResourceDescriptor.Texture(0L,
                SemanticFormat.RGBA8_UNORM, 8, 8, 2, 3, false,
                SemanticTextureDimension.TEXTURE_2D, 1, 1);
        assets.register(textureId, texture);
        assets.register(attachmentView, new SemanticResourceDescriptor.TextureView(textureId, 1, 2, 0, 2,
                SemanticTextureViewDimension.TEXTURE_2D_ARRAY, SemanticTextureAspect.COLOR));

        SemanticContentSlice attachedLayerZero = texturePlane(textureId, texture, 1, 0);
        SemanticContentSlice attachedLayerOne = texturePlane(textureId, texture, 1, 1);
        SemanticContentSlice retainedBaseMip = texturePlane(textureId, texture, 0, 0);
        SemanticContentSlice retainedHigherMip = texturePlane(textureId, texture, 2, 1);
        promoteExact(assets, attachedLayerZero, (byte)1);
        promoteExact(assets, attachedLayerOne, (byte)2);
        promoteExact(assets, retainedBaseMip, (byte)3);
        promoteExact(assets, retainedHigherMip, (byte)4);

        assets.markTextureViewExternallyModified(attachmentView);
        expectFailure(() -> assets.read(attachedLayerZero,
                ByteBuffer.allocate(Math.toIntExact(attachedLayerZero.length()))),
                "render-target write retained stale base-mip layer zero data");
        expectFailure(() -> assets.read(attachedLayerOne,
                ByteBuffer.allocate(Math.toIntExact(attachedLayerOne.length()))),
                "render-target write retained stale base-mip layer one data");
        assertReadable(assets, retainedBaseMip, (byte)3,
                "render-target write invalidated an unrelated lower mip");
        assertReadable(assets, retainedHigherMip, (byte)4,
                "render-target write invalidated an unrelated higher mip");
    }

    private static void verifyLayeredRegionInvalidationAndSingleLayerPromotionGate() {
        OwnedSemanticAssets assets = new OwnedSemanticAssets(1, 32 * 1024L, 256);
        SemanticResourceId textureId = new SemanticResourceId(46L);
        SemanticResourceDescriptor.Texture texture = new SemanticResourceDescriptor.Texture(0L,
                SemanticFormat.RGBA8_UNORM, 4, 4, 3, 1, false,
                SemanticTextureDimension.TEXTURE_2D, 1, 1);
        assets.register(textureId, texture);
        SemanticContentSlice retainedLayer = texturePlane(textureId, texture, 0, 0);
        SemanticContentSlice changedLayerOne = texturePlane(textureId, texture, 0, 1);
        SemanticContentSlice changedLayerTwo = texturePlane(textureId, texture, 0, 2);
        promoteExact(assets, retainedLayer, (byte)1);
        promoteExact(assets, changedLayerOne, (byte)2);
        promoteExact(assets, changedLayerTwo, (byte)3);

        SemanticTextureRegion layeredClear = new SemanticTextureRegion(textureId, 0, 1, 2, 0, 0, 4, 4);
        assets.markExternallyModified(layeredClear);
        assertReadable(assets, retainedLayer, (byte)1,
                "layered clear invalidated a layer outside its subresource range");
        expectFailure(() -> assets.read(changedLayerOne,
                ByteBuffer.allocate(Math.toIntExact(changedLayerOne.length()))),
                "layered clear retained stale first-layer bytes");
        expectFailure(() -> assets.read(changedLayerTwo,
                ByteBuffer.allocate(Math.toIntExact(changedLayerTwo.length()))),
                "layered clear retained stale second-layer bytes");

        byte[] pixels = new byte[4 * 4 * 4];
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(ByteBuffer.wrap(pixels))) {
            expectFailure(() -> assets.promoteTexture(layeredClear, borrowed),
                    "one source image was accepted as a multi-layer promotion");
        }
    }

    private static SemanticContentSlice texturePlane(SemanticResourceId textureId,
            SemanticResourceDescriptor.Texture texture, int mipLevel, int layer) {
        int plane = texture.plane(mipLevel, layer);
        return new SemanticContentSlice(textureId, plane, 0L, texture.contentPlaneCapacity(plane));
    }

    private static void promoteExact(OwnedSemanticAssets assets, SemanticContentSlice slice, byte value) {
        byte[] bytes = new byte[Math.toIntExact(slice.length())];
        Arrays.fill(bytes, value);
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(ByteBuffer.wrap(bytes))) {
            require(assets.promote(slice, borrowed).changed(), "texture plane promotion was not recorded");
        }
    }

    private static void assertReadable(OwnedSemanticAssets assets, SemanticContentSlice slice, byte value,
            String message) {
        ByteBuffer readback = ByteBuffer.allocate(Math.toIntExact(slice.length()));
        assets.read(slice, readback);
        for (byte actual : readback.array()) {
            require(actual == value, message);
        }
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

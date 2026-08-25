package top.ceroxe.mcvulkanrt.pipeline;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.lang.reflect.Modifier;
import top.ceroxe.mcvulkanrt.semantic.BorrowedByteWindow;
import top.ceroxe.mcvulkanrt.semantic.BorrowedPayloadLease;
import top.ceroxe.mcvulkanrt.semantic.OwnedSemanticAssets;
import top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.SemanticEventSequenceRecorder;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceDescriptor;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;

/** Verifies bounded ingress completion and the submit callback ordering contract. */
public final class SemanticPackageIngressSelfTest {
    private SemanticPackageIngressSelfTest() {
    }

    public static void main(String[] args) {
        verifySubmitAfterBeginOrdering();
        verifySubmitBeforeBeginIsDeferred();
        verifyAuditBoundaryIsWorkerOrdered();
        verifyDeferredPayloadPromotesOnWorker();
        verifyPayloadAdmissionDuringCommandSeal();
        verifyPayloadLeaseTransferBoundary();
        verifyDeferredHoldReleaseIsSerialized();
        System.out.println("SEMANTIC_PACKAGE_INGRESS_OK");
    }

    private static void verifySubmitAfterBeginOrdering() {
        SemanticFramePackage.Builder builder = new SemanticFramePackage.Builder();
        AtomicBoolean submitted = new AtomicBoolean();
        AtomicBoolean overflowed = new AtomicBoolean();
        SemanticPackageIngress ingress = new SemanticPackageIngress(builder, 2, 8,
                () -> overflowed.set(true), () -> submitted.set(true));
        SemanticResourceId resource = new SemanticResourceId(1L);
        SemanticResourceDescriptor descriptor = new SemanticResourceDescriptor.Buffer(0L, 64L);
        try {
            ingress.beginFrame(1L);
            ingress.resourceRegistered(resource, descriptor);
            ingress.closeCommandInterval();
            ingress.submitted(3L, 2L);
            ingress.submissionTail();
            ingress.awaitIdle();
            require(submitted.get(), "submit callback ran before the worker reduced the submit event");
            require(!overflowed.get(), "bounded ingress reported overflow for a bounded sequence");
        } finally {
            ingress.close();
        }
    }

    /** Pre-frame terminal callbacks must not contaminate the next BEGIN interval. */
    private static void verifySubmitBeforeBeginIsDeferred() {
        SemanticFramePackage.Builder builder = new SemanticFramePackage.Builder();
        AtomicInteger callbacks = new AtomicInteger();
        AtomicBoolean overflowed = new AtomicBoolean();
        SemanticPackageIngress ingress = new SemanticPackageIngress(builder, 2, 8,
                () -> overflowed.set(true), () -> { }, callbacks::incrementAndGet);
        try {
            // This models a terminal callback from a previous host interval reaching ingress
            // before the next BEGIN marker. It is not replayed into the next package.
            ingress.submitted(7L, 4L);
            ingress.submissionTail();
            ingress.awaitIdle();
            require(callbacks.get() == 0, "pre-frame submit contaminated the next package");
            require(!overflowed.get(), "a single deferred submit was treated as queue overflow");

            ingress.beginFrame(9L);
            ingress.closeCommandInterval();
            ingress.submitted(8L, 4L);
            ingress.submissionTail();
            ingress.awaitIdle();
            require(callbacks.get() == 1, "current-frame submit was not delivered after BEGIN_FRAME");
            require(!overflowed.get(), "deferred submit retry reported overflow");
        } finally {
            ingress.close();
        }
    }

    /** A sealed package must finish the recorder before the next BEGIN_FRAME is admitted. */
    private static void verifyAuditBoundaryIsWorkerOrdered() {
        String previous = System.getProperty("mcvulkanrt.semantic.audit");
        System.setProperty("mcvulkanrt.semantic.audit", "true");
        SemanticFramePackage.Builder builder = new SemanticFramePackage.Builder();
        SemanticEventSequenceRecorder recorder = new SemanticEventSequenceRecorder();
        SemanticPackageIngress ingress = new SemanticPackageIngress(builder, 2, 8,
                () -> { }, () -> { }, () -> { }, recorder);
        SemanticResourceId resource = new SemanticResourceId(11L);
        SemanticResourceDescriptor descriptor = new SemanticResourceDescriptor.Buffer(0L, 4L);
        try {
            ingress.beginFrame(1L);
            ingress.resourceRegistered(resource, descriptor);
            ingress.closeCommandInterval();
            ingress.submitted(1L, 1L);
            ingress.submissionTail();
            ingress.awaitIdle();
            ingress.frameSealing();
            ingress.awaitIdle();
            builder.abort();
            // This is the seal-worker boundary. It must be reduced after the current chunk and
            // before a subsequent BEGIN_FRAME can mutate the recorder's baseline.
            ingress.frameSealed();
            ingress.awaitIdle();
            ingress.beginFrame(2L);
            ingress.closeCommandInterval();
            ingress.submitted(2L, 1L);
            ingress.submissionTail();
            ingress.awaitIdle();
            // Reaching this point without "audit is already active" or "baseline outside
            // history" proves that FRAME_SEALED was reduced before BEGIN_FRAME(2).
        } finally {
            ingress.close();
            if (previous == null) System.clearProperty("mcvulkanrt.semantic.audit");
            else System.setProperty("mcvulkanrt.semantic.audit", previous);
        }
    }

    /** The producer detaches bytes once; ownership becomes readable only after worker reduction. */
    private static void verifyDeferredPayloadPromotesOnWorker() {
        SemanticFramePackage.Builder builder = new SemanticFramePackage.Builder();
        OwnedSemanticAssets assets = new OwnedSemanticAssets(16, 4096L);
        SemanticResourceId resource = new SemanticResourceId(21L);
        SemanticResourceDescriptor descriptor = new SemanticResourceDescriptor.Buffer(0L, 4L);
        assets.register(resource, descriptor);
        SemanticPackageIngress ingress = new SemanticPackageIngress(builder, 2, 8,
                () -> { }, () -> { });
        ingress.attachSourceAssets(assets);
        SemanticContentSlice slice = new SemanticContentSlice(resource, 0, 0L, 4L);
        byte[] expected = new byte[] { 3, 1, 4, 1 };
        try {
            ingress.beginFrame(1L);
            ingress.resourceRegistered(resource, descriptor);
            try (BorrowedByteWindow source = BorrowedByteWindow.open(ByteBuffer.wrap(expected))) {
                ingress.deferResourceContent(slice, source);
            }
            ingress.closeCommandInterval();
            ingress.submitted(1L, 1L);
            ingress.submissionTail();
            ingress.awaitIdle();
            require(assets.hasKnownContent(slice), "worker did not promote deferred payload");
            ByteBuffer actual = ByteBuffer.allocate(4);
            assets.readKnown(slice, actual);
            require(java.util.Arrays.equals(expected, actual.array()),
                    "worker promotion changed detached payload bytes");
        } finally {
            ingress.close();
            assets.close(resource);
        }
    }

    /**
     * Closing the world-command gate must not discard a resource upload that completes while a
     * previous package is being detached.  This is the regression for the observed atlas/index
     * failure: registration survived, but the payload was silently returned before the worker.
     */
    private static void verifyPayloadAdmissionDuringCommandSeal() {
        SemanticFramePackage.Builder builder = new SemanticFramePackage.Builder();
        OwnedSemanticAssets assets = new OwnedSemanticAssets(16, 4096L);
        SemanticResourceId resource = new SemanticResourceId(31L);
        SemanticResourceDescriptor descriptor = new SemanticResourceDescriptor.Buffer(0L, 4L);
        assets.register(resource, descriptor);
        SemanticPackageIngress ingress = new SemanticPackageIngress(builder, assets, 2, 8,
                () -> { }, () -> { }, () -> { }, null);
        SemanticContentSlice slice = new SemanticContentSlice(resource, 0, 0L, 4L);
        byte[] expected = new byte[] { 8, 6, 7, 5 };
        try {
            ingress.beginFrame(1L);
            ingress.setAccepting(false);
            try (BorrowedByteWindow source = BorrowedByteWindow.open(ByteBuffer.wrap(expected))) {
                ingress.deferResourceContent(slice, source);
            }
            ingress.awaitIdle();
            require(assets.hasKnownContent(slice),
                    "payload admission was closed together with world-command admission");
            ByteBuffer actual = ByteBuffer.allocate(4);
            assets.readKnown(slice, actual);
            require(java.util.Arrays.equals(expected, actual.array()),
                    "payload admitted during command seal changed bytes");
        } finally {
            ingress.close();
            assets.close(resource);
        }
    }

    /**
     * The producer and worker share the deferred hold ledger.  Keep the monitor requirement
     * executable so a future throughput refactor cannot reintroduce concurrent HashMap mutation.
     */
    private static void verifyDeferredHoldReleaseIsSerialized() {
        try {
            var method = SemanticPackageIngress.class.getDeclaredMethod("releaseDeferred",
                    SemanticResourceId.class);
            require(Modifier.isSynchronized(method.getModifiers()),
                    "deferred hold release must use the ingress monitor");
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("deferred hold release contract disappeared", failure);
        }
    }

    /** A transferred native view is readable only by the worker lease and is closed exactly once. */
    private static void verifyPayloadLeaseTransferBoundary() {
        byte[] payload = new byte[] { 9, 2, 6, 5 };
        BorrowedPayloadLease lease;
        try (BorrowedByteWindow source = BorrowedByteWindow.open(ByteBuffer.wrap(payload))) {
            lease = source.transferToWorker();
            boolean closed = false;
            try {
                source.length();
            } catch (IllegalStateException expected) {
                closed = true;
            }
            require(closed, "transferring a payload did not close the producer window");
        }
        try {
            require(java.util.Arrays.equals(payload, lease.copyToArray()),
                    "worker lease changed the transferred payload");
        } finally {
            lease.close();
        }
        boolean closed = false;
        try {
            lease.length();
        } catch (IllegalStateException expected) {
            closed = true;
        }
        require(closed, "closing a worker lease left its payload readable");
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}

package top.ceroxe.mcvulkanrt.integration.presentation;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import top.ceroxe.rt.renderer.api.interop.vulkan.GpuFrameLease;

import java.util.Optional;
import java.util.Set;
import org.lwjgl.vulkan.VK10;

/** Host-only G6 world-composition mailbox, supersession, failure and ownership gate. */
public final class RtVulkanLeasePresenterSelfTest {
    private static final GpuFrameLease.FrameDescriptor DESCRIPTOR =
            GpuFrameLease.FrameDescriptor.builder()
                    .resourceId(1L).frameSequence(1L).renderedSceneRevision(1L)
                    .extent(1920, 1080)
                    .format(new GpuFrameLease.VulkanFormat(37))
                    .imageType(new GpuFrameLease.VulkanImageType(1))
                    .imageTiling(new GpuFrameLease.VulkanImageTiling(1))
                    .imageUsage(new GpuFrameLease.VulkanImageUsage(1))
                    .imageCreateFlags(new GpuFrameLease.VulkanImageCreateFlags(0))
                    .imageLayout(new GpuFrameLease.VulkanImageLayout(1))
                    .mipLevels(1).arrayLayers(1)
                    .sampleCount(new GpuFrameLease.VulkanSampleCount(1))
                    .sharingMode(new GpuFrameLease.VulkanSharingMode(0))
                    .producerQueueFamily(new GpuFrameLease.VulkanQueueFamily(0))
                    .memoryTypeIndex(0).allocationSize(8_294_400L)
                    .allocationOffset(0L).dedicatedAllocation(true)
                    .build();

    private RtVulkanLeasePresenterSelfTest() {
    }

    public static void main(String[] arguments) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        replacementClosesExactPreviousOwner();
        blockedAdmissionRetainsCallerOwnership();
        invalidLeaseFailsClosed();
        orphanPostWorldReplayFailsClosed();
        completionCapabilityIntersection();
        exactCopyFastPathSelection();
        staleViewportLeaseIsRejectedBeforeGpuUse();
        mainTargetLayoutContract();
        Throughput throughput = throughput();
        System.out.printf(
                "G6_WORLD_COMPOSITION_SELF_TEST_PASS accepted=%d acceptedPerSecond=%d elapsedNanos=%d%n",
                throughput.accepted(), throughput.acceptedPerSecond(), throughput.elapsedNanos()
        );
    }

    private static void replacementClosesExactPreviousOwner() {
        RtVulkanLeasePresenter presenter = new RtVulkanLeasePresenter();
        presenter.semanticBlocked(false);
        FakeLease first = new FakeLease();
        FakeLease second = new FakeLease();
        check(presenter.accept(first), "first valid lease was rejected");
        check(presenter.accept(second), "replacement valid lease was rejected");
        check(first.state() == GpuFrameLease.LeaseState.CLOSED
                        && second.state() == GpuFrameLease.LeaseState.ACTIVE,
                "mailbox did not close exactly the superseded lease");
        presenter.close();
        RtPresentationGateSnapshot snapshot = presenter.snapshot();
        check(second.state() == GpuFrameLease.LeaseState.CLOSED
                        && snapshot.leasesAccepted() == 2L
                        && snapshot.queuedLeasesSuperseded() == 1L
                        && snapshot.queuedLeasesRetiredWithoutSubmission() == 2L
                        && snapshot.leasesClosed() == 2L
                        && !snapshot.queuedLease() && snapshot.closed(),
                "mailbox close broke lease conservation: " + snapshot);
    }

    private static void blockedAdmissionRetainsCallerOwnership() {
        RtVulkanLeasePresenter presenter = new RtVulkanLeasePresenter();
        FakeLease lease = new FakeLease();
        check(!presenter.accept(lease), "semantic blocker transferred a presentation lease");
        RtPresentationGateSnapshot snapshot = presenter.snapshot();
        check(lease.state() == GpuFrameLease.LeaseState.ACTIVE
                        && snapshot.leasesAccepted() == 0L
                        && snapshot.leasesRejectedForReadiness() == 1L,
                "blocked admission mutated caller ownership: " + snapshot);
        lease.close();
        presenter.close();
    }

    private static void invalidLeaseFailsClosed() {
        RtVulkanLeasePresenter presenter = new RtVulkanLeasePresenter();
        presenter.semanticBlocked(false);
        FakeLease closed = new FakeLease();
        closed.close();
        check(!presenter.accept(closed), "closed lease was accepted");
        check(presenter.snapshot().gateFailed()
                        && presenter.snapshot().lastFailureCode()
                        == RtPresentationFailureCode.INVALID_LEASE,
                "invalid lease did not fail G10 closed");
        presenter.close();
    }

    private static void orphanPostWorldReplayFailsClosed() {
        RtVulkanLeasePresenter presenter = new RtVulkanLeasePresenter();
        presenter.postWorldPresentationReplayed();
        RtPresentationGateSnapshot snapshot = presenter.snapshot();
        check(snapshot.gateFailed()
                        && snapshot.lastFailureCode() == RtPresentationFailureCode.INTERNAL_ERROR
                        && snapshot.worldCompositions() == 0L
                        && snapshot.postWorldPresentationReplays() == 0L,
                "presentation replay without an RT composition did not fail closed: " + snapshot);
        presenter.close();
    }

    private static void completionCapabilityIntersection() {
        GpuFrameLease.ConsumerCompletionCapabilities cpuAndBinary =
                GpuFrameLease.ConsumerCompletionCapabilities.cpuAndBinarySemaphore();
        check(RtVulkanPresentationSession.selectCompletionMode(0L, cpuAndBinary)
                        == RtVulkanPresentationSession.SubmitOutcome.CPU_FENCE,
                "Provider binary support was mistaken for Minecraft export support");
        check(RtVulkanPresentationSession.selectCompletionMode(1L, cpuAndBinary)
                        == RtVulkanPresentationSession.SubmitOutcome.EXTERNAL_SEMAPHORE,
                "mutually supported binary completion did not select the fast path");

        GpuFrameLease.ConsumerCompletionCapabilities binaryOnly =
                new GpuFrameLease.ConsumerCompletionCapabilities(
                        false, Set.of(GpuFrameLease.SemaphoreKind.BINARY)
                );
        boolean rejected = false;
        try {
            RtVulkanPresentationSession.selectCompletionMode(0L, binaryOnly);
        } catch (UnsupportedOperationException expected) {
            rejected = true;
        }
        check(rejected, "an impossible completion hand-off was not rejected before submit");
    }

    private static void exactCopyFastPathSelection() {
        check(RtVulkanCopyRecorder.canCopyDirect(37, 2560, 1440, 37, 2560, 1440),
                "exact presentation extent/format did not select vkCmdCopyImage");
        check(!RtVulkanCopyRecorder.canCopyDirect(37, 2560, 1440, 44, 2560, 1440),
                "format conversion incorrectly selected the copy-only path");
        check(!RtVulkanCopyRecorder.canCopyDirect(37, 1920, 1080, 37, 2560, 1440),
                "extent scaling incorrectly selected the copy-only path");
    }

    private static void staleViewportLeaseIsRejectedBeforeGpuUse() {
        check(RtVulkanLeasePresenter.matchesTarget(DESCRIPTOR, 37, 1920, 1080),
                "exact Provider frame did not match the Minecraft target");
        check(!RtVulkanLeasePresenter.matchesTarget(DESCRIPTOR, 44, 1920, 1080),
                "format-mismatched Provider frame was accepted");
        check(!RtVulkanLeasePresenter.matchesTarget(DESCRIPTOR, 37, 2560, 1440),
                "resize-stale Provider frame was accepted");
        check(!RtVulkanLeasePresenter.matchesTarget(DESCRIPTOR, 37, 0, 1080),
                "zero-width target was accepted");
    }

    private static void mainTargetLayoutContract() {
        check(RtVulkanCopyRecorder.destinationInitialLayout()
                        == VK10.VK_IMAGE_LAYOUT_GENERAL,
                "Minecraft history was not acquired from its canonical GENERAL layout");
        check(RtVulkanCopyRecorder.destinationFinalLayout()
                        == VK10.VK_IMAGE_LAYOUT_GENERAL,
                "Minecraft history was not returned to GENERAL for the vanilla command stream");
    }

    private static Throughput throughput() {
        throughput(8_192, 0L);
        return throughput(200_000, 750_000L);
    }

    private static Throughput throughput(int count, long minimumPerSecond) {
        RtVulkanLeasePresenter presenter = new RtVulkanLeasePresenter();
        presenter.semanticBlocked(false);
        long started = System.nanoTime();
        for (int index = 0; index < count; index++) {
            check(presenter.accept(new FakeLease()), "mailbox rejected lease " + index);
        }
        long elapsed = System.nanoTime() - started;
        long perSecond = count * 1_000_000_000L / elapsed;
        presenter.close();
        RtPresentationGateSnapshot snapshot = presenter.snapshot();
        check(perSecond >= minimumPerSecond,
                "G10 mailbox throughput below gate: " + perSecond);
        check(snapshot.leasesAccepted() == count
                        && snapshot.queuedLeasesSuperseded() == count - 1L
                        && snapshot.queuedLeasesRetiredWithoutSubmission() == count
                        && snapshot.leasesClosed() == count
                        && !snapshot.gateFailed(),
                "G10 throughput run leaked or miscounted ownership: " + snapshot);
        return new Throughput(count, perSecond, elapsed);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private record Throughput(long accepted, long acceptedPerSecond, long elapsedNanos) {
    }

    private static final class FakeLease implements GpuFrameLease {
        private LeaseState state = LeaseState.ACTIVE;

        @Override public FrameDescriptor descriptor() { return DESCRIPTOR; }
        @Override public ExportedNativeHandle<VulkanMemoryHandleType> memoryHandle() {
            throw new AssertionError("host-only mailbox must not touch native handles");
        }
        @Override public Optional<AcquireSignal> acquireSignal() { return Optional.empty(); }
        @Override public ConsumerCompletionCapabilities consumerCompletionCapabilities() {
            return ConsumerCompletionCapabilities.cpuOnly();
        }
        @Override public void release(ConsumerCompletion completion) { state = LeaseState.RELEASED; }
        @Override public LeaseState state() { return state; }
        @Override public void close() {
            if (state == LeaseState.CLOSED) return;
            state = LeaseState.CLOSED;
        }
    }
}

package top.ceroxe.mcvulkanrt.integration.lifecycle;

import top.ceroxe.rt.renderer.api.CpuFrame;
import top.ceroxe.rt.renderer.api.RayTracingRenderer;
import top.ceroxe.rt.renderer.api.RenderFrameRequest;
import top.ceroxe.rt.renderer.api.RendererDeviceException;
import top.ceroxe.rt.renderer.api.RendererDiagnostics;
import top.ceroxe.rt.renderer.api.RendererHealth;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import top.ceroxe.rt.renderer.api.interop.vulkan.VulkanFrameInterop;
import top.ceroxe.rt.renderer.api.interop.vulkan.GpuFrameLease;

import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Controllable public-API fake; it intentionally exposes no Provider implementation details. */
final class FakeRayTracingRenderer implements RayTracingRenderer {
    private static final RendererHealth.Failure TERMINAL_FAILURE = new RendererHealth.Failure(
            RendererHealth.Kind.BACKEND_FAILURE,
            RendererDeviceException.RecoveryAction.RECREATE_RENDERER,
            "fake-terminal",
            OptionalInt.empty()
    );

    private final boolean exposeInterop;
    private final AtomicInteger activeMutations = new AtomicInteger();
    private final AtomicInteger maxConcurrentMutations = new AtomicInteger();
    private final AtomicInteger applyCount = new AtomicInteger();
    private final AtomicInteger submitCount = new AtomicInteger();
    private final AtomicInteger closeCount = new AtomicInteger();
    private final AtomicInteger gpuPollCount = new AtomicInteger();
    private final AtomicInteger healthObservationCount = new AtomicInteger();
    private final AtomicLong latestRevision = new AtomicLong();
    private final AtomicLong latestSequence = new AtomicLong(-1L);
    private final Set<Long> mutationThreadIds = ConcurrentHashMap.newKeySet();
    private final VulkanFrameInterop interop = this::pollLatestGpuFrame;

    private volatile Status status = Status.READY;
    private volatile Status healthStatus = Status.READY;
    private volatile RendererHealth.ResourceObligations obligations = RendererHealth.ResourceObligations.none();
    private volatile ApplyMode applyMode = ApplyMode.NORMAL;
    private volatile boolean closeThrows;
    private volatile boolean closeLeavesDebt;
    private volatile CountDownLatch blockingApplyEntered;
    private volatile CountDownLatch blockingApplyRelease;
    private volatile GpuFrameLease availableGpuFrame;

    FakeRayTracingRenderer(boolean exposeInterop) {
        this.exposeInterop = exposeInterop;
    }

    void mismatchHealthAtOpen() {
        healthStatus = Status.CLOSED;
    }

    void contractMismatchOnApply() {
        applyMode = ApplyMode.CONTRACT_MISMATCH;
    }

    void nullResultOnApply() {
        applyMode = ApplyMode.NULL_RESULT;
    }

    void terminalFailureOnApply() {
        applyMode = ApplyMode.TERMINAL_FAILURE;
    }

    void blockApply(CountDownLatch entered, CountDownLatch release) {
        blockingApplyEntered = entered;
        blockingApplyRelease = release;
        applyMode = ApplyMode.BLOCK;
    }

    void outstandingLeases(int count) {
        obligations = new RendererHealth.ResourceObligations(count, false, false);
    }

    void failClose() {
        closeThrows = true;
    }

    void leaveCloseDebt() {
        closeLeavesDebt = true;
    }

    int applyCount() {
        return applyCount.get();
    }

    int closeCount() {
        return closeCount.get();
    }

    int gpuPollCount() {
        return gpuPollCount.get();
    }

    int healthObservationCount() {
        return healthObservationCount.get();
    }

    void makeGpuFrameAvailable(long renderedSceneRevision) {
        availableGpuFrame = new TestGpuFrameLease(renderedSceneRevision, () ->
                obligations = RendererHealth.ResourceObligations.none());
    }

    int maxConcurrentMutations() {
        return maxConcurrentMutations.get();
    }

    Set<Long> mutationThreadIds() {
        return Set.copyOf(mutationThreadIds);
    }

    @Override
    public Status status() {
        return status;
    }

    @Override
    public RendererHealth health() {
        healthObservationCount.incrementAndGet();
        Optional<RendererHealth.Failure> failure = healthStatus == Status.FAILED
                || healthStatus == Status.RECOVERING
                ? Optional.of(TERMINAL_FAILURE)
                : Optional.empty();
        return new RendererHealth(healthStatus, failure, obligations);
    }

    @Override
    public SceneUpdateResult apply(SceneTransaction transaction) {
        enterMutation();
        try {
            applyCount.incrementAndGet();
            return switch (applyMode) {
                case NORMAL -> accepted(transaction.revision());
                case CONTRACT_MISMATCH -> new SceneUpdateResult(transaction.revision() + 1L);
                case NULL_RESULT -> null;
                case TERMINAL_FAILURE -> {
                    status = Status.FAILED;
                    healthStatus = Status.FAILED;
                    throw new RendererDeviceException(
                            "injected terminal device failure",
                            RendererDeviceException.Reason.DEVICE_LOST,
                            RendererDeviceException.RecoveryAction.RECREATE_RENDERER,
                            "fake-apply",
                            -4
                    );
                }
                case BLOCK -> {
                    blockingApplyEntered.countDown();
                    awaitUninterruptibly(blockingApplyRelease);
                    yield accepted(transaction.revision());
                }
            };
        } finally {
            exitMutation();
        }
    }

    @Override
    public FrameSubmissionResult submit(RenderFrameRequest request) {
        enterMutation();
        try {
            submitCount.incrementAndGet();
            latestSequence.set(request.sequence());
            return FrameSubmissionResult.accepted(
                    request.sequence(),
                    request.minimumSceneRevision(),
                    Set.of()
            );
        } finally {
            exitMutation();
        }
    }

    @Override
    public FrameSubmissionAttempt trySubmit(RenderFrameRequest request) {
        return new FrameSubmitted(submit(request));
    }

    @Override
    public Optional<CpuFrame> pollLatestCpuFrame() {
        return Optional.empty();
    }

    @Override
    public <T> Optional<T> extension(Class<T> extensionType) {
        if (exposeInterop && extensionType == VulkanFrameInterop.class) {
            return Optional.of(extensionType.cast(interop));
        }
        return RayTracingRenderer.super.extension(extensionType);
    }

    @Override
    public RendererDiagnostics diagnostics() {
        return RendererDiagnostics.builder()
                .status(status)
                .latestAcceptedSceneRevision(latestRevision.get())
                .latestSubmittedFrameSequence(latestSequence.get())
                .latestCompletedFrameSequence(-1L)
                .build();
    }

    @Override
    public void close() {
        enterMutation();
        try {
            closeCount.incrementAndGet();
            if (closeThrows) throw new IllegalStateException("injected close failure");
            status = Status.CLOSED;
            healthStatus = Status.CLOSED;
            obligations = closeLeavesDebt
                    ? new RendererHealth.ResourceObligations(1, true, false)
                    : RendererHealth.ResourceObligations.none();
        } finally {
            exitMutation();
        }
    }

    private SceneUpdateResult accepted(long revision) {
        latestRevision.set(revision);
        return new SceneUpdateResult(revision);
    }

    private VulkanFrameInterop.FramePollResult pollLatestGpuFrame() {
        enterMutation();
        try {
            gpuPollCount.incrementAndGet();
            GpuFrameLease lease = availableGpuFrame;
            if (lease == null) return VulkanFrameInterop.FrameNotReady.INSTANCE;
            availableGpuFrame = null;
            obligations = new RendererHealth.ResourceObligations(1, false, false);
            return new VulkanFrameInterop.FrameAvailable(lease);
        } finally {
            exitMutation();
        }
    }

    private void enterMutation() {
        mutationThreadIds.add(Thread.currentThread().threadId());
        int concurrent = activeMutations.incrementAndGet();
        maxConcurrentMutations.accumulateAndGet(concurrent, Math::max);
    }

    private void exitMutation() {
        activeMutations.decrementAndGet();
    }

    private static void awaitUninterruptibly(CountDownLatch latch) {
        boolean interrupted = false;
        while (true) {
            try {
                latch.await();
                break;
            } catch (InterruptedException ignored) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    private enum ApplyMode {
        NORMAL,
        CONTRACT_MISMATCH,
        NULL_RESULT,
        TERMINAL_FAILURE,
        BLOCK
    }

    private static final class TestGpuFrameLease implements GpuFrameLease {
        private final FrameDescriptor descriptor;
        private final Runnable closeAction;
        private LeaseState state = LeaseState.ACTIVE;

        private TestGpuFrameLease(long renderedSceneRevision, Runnable closeAction) {
            this.closeAction = closeAction;
            descriptor = FrameDescriptor.builder()
                    .resourceId(1L)
                    .frameSequence(1L)
                    .renderedSceneRevision(renderedSceneRevision)
                    .extent(1, 1)
                    .format(new VulkanFormat(37))
                    .imageType(new VulkanImageType(1))
                    .imageTiling(new VulkanImageTiling(0))
                    .imageUsage(new VulkanImageUsage(1))
                    .imageCreateFlags(new VulkanImageCreateFlags(0))
                    .imageLayout(new VulkanImageLayout(1))
                    .mipLevels(1)
                    .arrayLayers(1)
                    .sampleCount(new VulkanSampleCount(1))
                    .sharingMode(new VulkanSharingMode(0))
                    .producerQueueFamily(new VulkanQueueFamily(0))
                    .memoryTypeIndex(0)
                    .allocationSize(4L)
                    .allocationOffset(0L)
                    .dedicatedAllocation(true)
                    .build();
        }

        @Override
        public FrameDescriptor descriptor() {
            return descriptor;
        }

        @Override
        public ExportedNativeHandle<VulkanMemoryHandleType> memoryHandle() {
            throw new UnsupportedOperationException("test lease has no native handle");
        }

        @Override
        public Optional<AcquireSignal> acquireSignal() {
            return Optional.empty();
        }

        @Override
        public ConsumerCompletionCapabilities consumerCompletionCapabilities() {
            return ConsumerCompletionCapabilities.cpuOnly();
        }

        @Override
        public void release(ConsumerCompletion completion) {
            state = LeaseState.RELEASED;
            closeAction.run();
        }

        @Override
        public LeaseState state() {
            return state;
        }

        @Override
        public void close() {
            state = LeaseState.CLOSED;
            closeAction.run();
        }
    }
}

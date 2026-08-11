package top.ceroxe.mcvulkanrt.integration.environment;

import com.sun.management.ThreadMXBean;

import java.lang.management.ManagementFactory;
import java.nio.IntBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import top.ceroxe.mcvulkanrt.integration.authority.RtFrameEnvironmentAuthorityBridgeSelfTest;

/** Adversarial G11 frame-environment ownership, atomicity, and allocation gate. */
public final class RtFrameEnvironmentSelfTest {
    private static final int PERFORMANCE_FRAMES = 100_000;

    private RtFrameEnvironmentSelfTest() {
    }

    public static void main(String[] arguments) throws Exception {
        exactRoundTripIsAtomic();
        publicFrameMappingMatchesVanillaLightmapOracle();
        incompleteDuplicateAndInvalidCapturesFailClosed();
        ownershipAndReentrancyFailClosed();
        transitionPendingAndCloseInvalidateOldFrames();
        RtFrameEnvironmentAuthorityBridgeSelfTest.assertBridge();
        concurrentReadNeverObservesTornComponents();
        RtFrameEnvironmentJfrSelfTest.assertRecorded();
        PerformanceSample performance = performance();
        System.out.printf(
                "G11_FRAME_ENVIRONMENT_PASS frames=%d framesPerSecond=%d "
                        + "allocatedBytesPerFrame=%d logicalPrimitiveBytes=%d elapsedNanos=%d%n",
                performance.frames(), performance.framesPerSecond(),
                performance.allocatedBytesPerFrame(), RtFrameEnvironmentOwner.LOGICAL_PRIMITIVE_BYTES,
                performance.elapsedNanos()
        );
    }

    private static void publicFrameMappingMatchesVanillaLightmapOracle() {
        RtFrameEnvironmentOwner owner = activeOwner();
        publish(owner, 37L);
        RtFrameEnvironmentSnapshot snapshot = requireLatest(owner);
        RtFrameLightmapCompiler compiler = new RtFrameLightmapCompiler();
        RtFrameEnvironmentMapper.Mapped mapped = RtFrameEnvironmentMapper.map(snapshot, compiler);
        IntBuffer texels = mapped.lightmap().texelsRgba8();
        check(texels.get(0) == 0xff00_0000
                        && texels.get(15) == 0xffbb_8450
                        && texels.get(15 * 16) == 0xffed_e5e5
                        && texels.get(15 * 16 + 15) == 0xffff_f6e6
                        && texels.get(7 * 16 + 9) == 0xff55_3a2e,
                "CPU lightmap transcription diverged from vanilla lightmap.fsh oracle");
        check(mapped.revision() == snapshot.revision()
                        && mapped.width() == 1920 && mapped.height() == 1080
                        && mapped.environment().cameraMedium().indexOfRefraction() == 1.333F
                        && mapped.fog().sphericalStart() == -8.0F
                        && mapped.fog().cylindricalEnd() == 128.0F
                        && mapped.depthProjection().known()
                        && mapped.depthProjection().nearPlane() == 0.05F
                        && mapped.depthProjection().farPlane() == 1024.0F,
                "complete environment snapshot lost public frame semantics");
        check(RtFrameEnvironmentMapper.map(snapshot, compiler).lightmap() == mapped.lightmap(),
                "unchanged lightmap rebuilt its 1 KiB frame table");
        var nextRevision = compiler.compile(snapshot.revision() + 1L, snapshot.lightmap());
        check(nextRevision != mapped.lightmap()
                        && nextRevision.revision() == snapshot.revision() + 1L,
                "lightmap cache reused a stale public revision across frame generations");
    }

    private static void exactRoundTripIsAtomic() {
        RtFrameEnvironmentOwner owner = activeOwner();
        publish(owner, 37L);
        RtFrameEnvironmentSnapshot snapshot = requireLatest(owner);
        check(snapshot.revision() == 1L && snapshot.levelEpoch() == 1L
                        && snapshot.transitionToken() == 1L,
                "first environment publication lost its owner stamp");
        check(snapshot.componentMask() == RtFrameEnvironmentCapture.COMPLETE_COMPONENT_MASK,
                "published environment was not component-complete");
        check(snapshot.camera().viewportWidth() == 1920
                        && snapshot.camera().viewportHeight() == 1080
                        && snapshot.camera().gameTime() == 37L
                        && snapshot.camera().positionX() == 37.25
                        && snapshot.camera().forwardZ() == -1.0f
                        && snapshot.camera().rightX() == 1.0f
                        && snapshot.camera().upY() == 1.0f
                        && snapshot.camera().verticalFovDegrees() == 70.0f
                        && snapshot.camera().mediumOrdinal() == 1
                        && snapshot.camera().initialized()
                        && !snapshot.camera().panoramic(),
                "camera field round trip diverged");
        check(snapshot.fog().fogTypeOrdinal() == 1
                        && snapshot.fog().colorAlpha() == 0.75f
                        && snapshot.fog().cloudEnd() == 96.0f
                        && snapshot.fog().depthFar() == 1024.0f,
                "fog field round trip diverged");
        check(snapshot.lightmap().needsUpdate()
                        && snapshot.lightmap().blockFactor() == 0.8f
                        && snapshot.lightmap().nightVisionColorBlue() == 0.4f
                        && snapshot.lightmap().bossOverlayWorldDarkening() == 0.15f,
                "lightmap field round trip diverged");
        check(snapshot.sky().skyboxOrdinal() == 2 && snapshot.sky().renderDarkDisc()
                        && snapshot.sky().moonPhaseOrdinal() == 5
                        && snapshot.sky().cloudHeight() == 192.0f,
                "sky field round trip diverged");
        check(snapshot.weather().intensity() == 0.65f
                        && snapshot.weather().radius() == 10
                        && snapshot.weather().rainColumnCount() == 37
                        && snapshot.weather().snowColumnCount() == 38,
                "weather aggregate round trip diverged");
        RtFrameEnvironmentGateSnapshot gate = owner.gateSnapshot();
        check(gate.captureAttempts() == 1L && gate.framesPublished() == 1L
                        && !gate.gateFailed(),
                "valid environment publication contaminated the gate: " + gate);
    }

    private static void incompleteDuplicateAndInvalidCapturesFailClosed() {
        RtFrameEnvironmentOwner incomplete = activeOwner();
        RtFrameEnvironmentCapture capture = requireCapture(incomplete);
        writeCamera(capture, 1L);
        capture.commit();
        check(incomplete.latestSnapshot() == null
                        && incomplete.gateSnapshot().incompleteCaptures() == 1L
                        && incomplete.gateSnapshot().gateFailed(),
                "incomplete component set became consumable");

        RtFrameEnvironmentOwner duplicate = activeOwner();
        capture = requireCapture(duplicate);
        writeCamera(capture, 2L);
        writeCamera(capture, 2L);
        capture.abortIfOpen();
        check(duplicate.gateSnapshot().duplicateComponents() == 1L
                        && duplicate.gateSnapshot().invalidCaptures() == 1L
                        && duplicate.latestSnapshot() == null,
                "duplicate component was not rejected");

        RtFrameEnvironmentOwner invalid = activeOwner();
        capture = requireCapture(invalid);
        capture.camera(
                1920, 1080, 3L, 0.5f,
                Double.NaN, 64.0, 3.0,
                0.0f, 0.0f, -1.0f,
                1.0f, 0.0f, 0.0f,
                0.0f, 1.0f, 0.0f,
                70.0f, 0, 0.0f, 0.0f, true, false
        );
        writeFog(capture);
        writeLightmap(capture);
        writeSky(capture);
        capture.weather(0.5f, 8, -1, 0);
        capture.commit();
        check(invalid.latestSnapshot() == null
                        && invalid.gateSnapshot().invalidCaptures() == 1L
                        && invalid.gateSnapshot().gateFailed(),
                "NaN or negative aggregate count entered the published slot");
    }

    private static void ownershipAndReentrancyFailClosed() throws InterruptedException {
        RtFrameEnvironmentOwner owner = activeOwner();
        RtFrameEnvironmentCapture first = requireCapture(owner);
        check(owner.beginCapture() == null && owner.gateSnapshot().reentrantCaptures() == 1L,
                "reentrant writer was admitted");
        first.abortIfOpen();

        AtomicReference<RtFrameEnvironmentCapture> foreignCapture = new AtomicReference<>();
        Thread foreign = Thread.ofPlatform().start(() -> foreignCapture.set(owner.beginCapture()));
        foreign.join();
        check(foreignCapture.get() == null && owner.gateSnapshot().wrongThreadCaptures() == 1L
                        && owner.gateSnapshot().gateFailed(),
                "foreign writer thread was admitted");
    }

    private static void transitionPendingAndCloseInvalidateOldFrames() {
        RtFrameEnvironmentOwner owner = activeOwner();
        publish(owner, 4L);
        check(owner.latestSnapshot() != null, "active world did not publish");

        owner.observeLevelTransition(2L);
        check(owner.latestSnapshot() == null && owner.beginCapture() == null
                        && owner.gateSnapshot().transitionPendingSkips() == 1L,
                "old-world environment survived a pending transition");
        owner.applyLevelTransition(2L, 2L, true);
        publish(owner, 5L);
        check(requireLatest(owner).levelEpoch() == 2L
                        && requireLatest(owner).transitionToken() == 2L,
                "new world retained the old environment owner stamp");

        owner.observeLevelTransition(3L);
        owner.applyLevelTransition(3L, 3L, false);
        check(owner.latestSnapshot() == null && owner.beginCapture() == null
                        && owner.gateSnapshot().inactiveLevelSkips() == 1L,
                "closed level kept an environment consumable");
        owner.close();
        check(owner.latestSnapshot() == null && owner.gateSnapshot().closed()
                        && !owner.gateSnapshot().captureOpen(),
                "owner close retained published or in-progress state");
    }

    private static void concurrentReadNeverObservesTornComponents() throws Exception {
        RtFrameEnvironmentOwner owner = activeOwner();
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread publisher = Thread.ofPlatform().start(() -> {
            try {
                start.await();
                for (long frame = 1L; frame <= 20_000L; frame++) publish(owner, frame);
            } catch (Throwable throwable) {
                failure.set(throwable);
            }
        });
        start.countDown();
        long reads = 0L;
        while (publisher.isAlive()) {
            RtFrameEnvironmentSnapshot snapshot = owner.latestSnapshot();
            if (snapshot == null) continue;
            long marker = snapshot.camera().gameTime();
            check(snapshot.camera().positionX() == marker + 0.25
                            && snapshot.weather().rainColumnCount() == (int) marker
                            && snapshot.weather().snowColumnCount() == (int) marker + 1,
                    "reader observed components from different publications");
            reads++;
        }
        publisher.join();
        if (failure.get() != null) throw new AssertionError("concurrent publisher failed", failure.get());
        check(reads > 0L && owner.gateSnapshot().framesPublished() == 20_000L,
                "concurrent snapshot test did not exercise the publication path");
    }

    private static PerformanceSample performance() {
        performance(10_000, 0L, Long.MAX_VALUE);
        return performance(PERFORMANCE_FRAMES, 500_000L, 0L);
    }

    private static PerformanceSample performance(
            int frames,
            long minimumFramesPerSecond,
            long maximumAllocatedBytesPerFrame
    ) {
        RtFrameEnvironmentOwner owner = activeOwner();
        ThreadMXBean allocation = allocationBean();
        long threadId = Thread.currentThread().threadId();
        long allocatedBefore = allocation == null ? 0L : allocation.getThreadAllocatedBytes(threadId);
        long started = System.nanoTime();
        for (int frame = 0; frame < frames; frame++) publish(owner, frame);
        long elapsed = System.nanoTime() - started;
        long allocated = allocation == null ? 0L
                : allocation.getThreadAllocatedBytes(threadId) - allocatedBefore;
        long framesPerSecond = frames * 1_000_000_000L / elapsed;
        long allocatedBytesPerFrame = allocated / frames;
        RtFrameEnvironmentGateSnapshot gate = owner.gateSnapshot();
        check(framesPerSecond >= minimumFramesPerSecond,
                "G11 frame-environment throughput below gate: " + framesPerSecond);
        check(allocation == null || allocatedBytesPerFrame <= maximumAllocatedBytesPerFrame,
                "G11 frame-environment allocation above gate: " + allocatedBytesPerFrame);
        check(!gate.gateFailed() && gate.framesPublished() == frames && !gate.captureOpen(),
                "G11 performance run leaked writer debt or failed: " + gate);
        return new PerformanceSample(frames, elapsed, framesPerSecond, allocatedBytesPerFrame);
    }

    private static RtFrameEnvironmentOwner activeOwner() {
        RtFrameEnvironmentOwner owner = new RtFrameEnvironmentOwner();
        owner.observeLevelTransition(1L);
        owner.applyLevelTransition(1L, 1L, true);
        return owner;
    }

    private static void publish(RtFrameEnvironmentOwner owner, long marker) {
        RtFrameEnvironmentCapture capture = requireCapture(owner);
        writeCamera(capture, marker);
        writeFog(capture);
        writeLightmap(capture);
        writeSky(capture);
        capture.weather(0.65f, 10, (int) marker, (int) marker + 1);
        capture.commit();
    }

    private static void writeCamera(RtFrameEnvironmentCapture capture, long marker) {
        capture.camera(
                1920, 1080, marker, 0.5f,
                marker + 0.25, 64.5, -7.75,
                0.0f, 0.0f, -1.0f,
                1.0f, 0.0f, 0.0f,
                0.0f, 1.0f, 0.0f,
                70.0f, 1, 12.0f, 35.0f, true, false
        );
    }

    private static void writeFog(RtFrameEnvironmentCapture capture) {
        capture.fog(
                1, 0.1f, 0.2f, 0.3f, 0.75f,
                -8.0f, 48.0f, 64.0f, 128.0f, 80.0f, 96.0f, 70.0f, 1024.0f
        );
    }

    private static void writeLightmap(RtFrameEnvironmentCapture capture) {
        capture.lightmap(
                true, 0.8f,
                0.9f, 0.7f, 0.6f,
                0.75f, 0.4f, 0.5f, 0.6f,
                0.05f, 0.06f, 0.07f,
                0.85f, 0.2f, 0.3f,
                0.2f, 0.3f, 0.4f,
                0.15f
        );
    }

    private static void writeSky(RtFrameEnvironmentCapture capture) {
        capture.sky(
                2, true,
                0.1f, 0.2f, 0.3f, 0.4f, 0.5f,
                0x10203040, 5, 0x50607080,
                0.6f, 0.7f, 0.8f,
                0x90A0B0C0, 192.0f
        );
    }

    private static RtFrameEnvironmentCapture requireCapture(RtFrameEnvironmentOwner owner) {
        RtFrameEnvironmentCapture capture = owner.beginCapture();
        if (capture == null) throw new AssertionError("active owner rejected capture: " + owner.gateSnapshot());
        return capture;
    }

    private static RtFrameEnvironmentSnapshot requireLatest(RtFrameEnvironmentOwner owner) {
        RtFrameEnvironmentSnapshot snapshot = owner.latestSnapshot();
        if (snapshot == null) throw new AssertionError("published snapshot was unavailable");
        return snapshot;
    }

    private static ThreadMXBean allocationBean() {
        java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        if (!(bean instanceof ThreadMXBean allocation) || !allocation.isThreadAllocatedMemorySupported()) {
            return null;
        }
        if (!allocation.isThreadAllocatedMemoryEnabled()) allocation.setThreadAllocatedMemoryEnabled(true);
        return allocation;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private record PerformanceSample(
            long frames,
            long elapsedNanos,
            long framesPerSecond,
            long allocatedBytesPerFrame
    ) {
    }
}

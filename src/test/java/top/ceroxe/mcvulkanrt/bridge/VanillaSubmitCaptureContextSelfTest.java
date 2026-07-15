package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAsset;
import top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** Locks frame ownership, nesting, abort, and real-geometry-only commit semantics. */
public final class VanillaSubmitCaptureContextSelfTest {
    private static final int PRESSURE_FRAMES = 4096;
    private static final int OWNERS_PER_FRAME = 96;

    private VanillaSubmitCaptureContextSelfTest() {
    }

    public static void main(String[] args) {
        doesNotPublishAnalyticFallbackWithoutGeometry();
        abortsFailedSubmitsWithoutLeakingFacts();
        preservesNestedSubmitOrdering();
        rejectsDuplicateRegistrationAndClearsAtFrameStart();
        sustainsFrameLocalOwnerPressure();
        keepsSmokeAggregateWindowsIndependentAndBounded();
        versionsCustomGeometryPerOwnerSlot();
        System.out.println("VanillaSubmitCaptureContextSelfTest passed");
    }

    private static void doesNotPublishAnalyticFallbackWithoutGeometry() {
        ArrayList<DynamicRenderScene.DynamicPrimitive> committed = new ArrayList<>();
        try (VanillaSubmitCaptureContext.TestSinkScope ignored =
                     VanillaSubmitCaptureContext.installTestSink(committed::add)) {
            VanillaSubmitCaptureContext.frameStart();
            EntityRenderState state = new EntityRenderState();
            DynamicRenderScene.DynamicPrimitive fallback = fallback(1L);
            VanillaSubmitCaptureContext.registerEntity(state, 1L, fallback);
            require(VanillaSubmitCaptureContext.registeredOwnerCount() == 1,
                    "entity extraction must register one pending owner");
            try (VanillaSubmitCaptureContext.CaptureSession session =
                         VanillaSubmitCaptureContext.open(state, camera())) {
                require(committed.isEmpty(), "opening submit must not publish fallback early");
                session.commit();
            }
            require(committed.isEmpty(),
                    "successful submit without real geometry must not publish an analytic placeholder");
            require(VanillaSubmitCaptureContext.registeredOwnerCount() == 0,
                    "submit must consume its owner registration");
        }
    }

    private static void abortsFailedSubmitsWithoutLeakingFacts() {
        ArrayList<DynamicRenderScene.DynamicPrimitive> committed = new ArrayList<>();
        try (VanillaSubmitCaptureContext.TestSinkScope ignored =
                     VanillaSubmitCaptureContext.installTestSink(committed::add)) {
            VanillaSubmitCaptureContext.frameStart();
            EntityRenderState state = new EntityRenderState();
            VanillaSubmitCaptureContext.registerEntity(state, 2L, fallback(2L));
            try (VanillaSubmitCaptureContext.CaptureSession session =
                         VanillaSubmitCaptureContext.open(state, camera())) {
                // Deliberately do not commit: this models renderer.submit throwing.
            }
            require(committed.isEmpty(), "aborted vanilla submit must not publish partial RT state");
            require(VanillaSubmitCaptureContext.registeredOwnerCount() == 0,
                    "aborted submit must still release its owner registration");
        }
    }

    private static void preservesNestedSubmitOrdering() {
        ArrayList<Long> committedIds = new ArrayList<>();
        try (VanillaSubmitCaptureContext.TestSinkScope ignored =
                     VanillaSubmitCaptureContext.installTestSink(primitive -> committedIds.add(primitive.id()))) {
            VanillaSubmitCaptureContext.frameStart();
            EntityRenderState outer = new EntityRenderState();
            EntityRenderState inner = new EntityRenderState();
            VanillaSubmitCaptureContext.registerEntity(outer, 10L, fallback(10L));
            VanillaSubmitCaptureContext.registerEntity(inner, 11L, fallback(11L));
            try (VanillaSubmitCaptureContext.CaptureSession outerSession =
                         VanillaSubmitCaptureContext.open(outer, camera())) {
                try (VanillaSubmitCaptureContext.CaptureSession innerSession =
                             VanillaSubmitCaptureContext.open(inner, camera())) {
                    innerSession.commit();
                }
                outerSession.commit();
            }
            require(committedIds.isEmpty(),
                    "nested submits without real geometry must not leak analytic placeholders");
        }
    }

    private static void rejectsDuplicateRegistrationAndClearsAtFrameStart() {
        try (VanillaSubmitCaptureContext.TestSinkScope ignored =
                     VanillaSubmitCaptureContext.installTestSink(primitive -> {
                     })) {
            VanillaSubmitCaptureContext.frameStart();
            EntityRenderState state = new EntityRenderState();
            DynamicRenderScene.DynamicPrimitive fallback = fallback(20L);
            VanillaSubmitCaptureContext.registerEntity(state, 20L, fallback);
            expectFailure(() -> VanillaSubmitCaptureContext.registerEntity(state, 20L, fallback));
            require(VanillaSubmitCaptureContext.registeredOwnerCount() == 1,
                    "duplicate rejection must preserve the original owner registration");
            VanillaSubmitCaptureContext.frameStart();
            require(VanillaSubmitCaptureContext.registeredOwnerCount() == 0,
                    "frame start must release render states that were extracted but never submitted");
        }
    }

    private static void sustainsFrameLocalOwnerPressure() {
        AtomicLong committed = new AtomicLong();
        EntityRenderState[] states = new EntityRenderState[OWNERS_PER_FRAME];
        for (int owner = 0; owner < states.length; owner++) {
            states[owner] = new EntityRenderState();
        }
        CameraRenderState camera = camera();
        long started = System.nanoTime();
        try (VanillaSubmitCaptureContext.TestSinkScope ignored =
                     VanillaSubmitCaptureContext.installTestSink(primitive -> committed.incrementAndGet())) {
            for (int frame = 0; frame < PRESSURE_FRAMES; frame++) {
                VanillaSubmitCaptureContext.frameStart();
                for (int owner = 0; owner < states.length; owner++) {
                    VanillaSubmitCaptureContext.registerEntity(states[owner], owner, fallback(owner));
                }
                for (EntityRenderState state : states) {
                    try (VanillaSubmitCaptureContext.CaptureSession session =
                                 VanillaSubmitCaptureContext.open(state, camera)) {
                        session.commit();
                    }
                }
                require(VanillaSubmitCaptureContext.registeredOwnerCount() == 0,
                        "pressure frame leaked owner registrations");
            }
        }
        long expectedSessions = (long) PRESSURE_FRAMES * OWNERS_PER_FRAME;
        require(committed.get() == 0L, "pressure test published analytic owner placeholders");
        double elapsedSeconds = (System.nanoTime() - started) / 1_000_000_000.0D;
        System.out.println("Vanilla submit pressure: frames=" + PRESSURE_FRAMES
                + ", ownersPerFrame=" + OWNERS_PER_FRAME
                + ", sessionsPerSecond=" + Math.round(expectedSessions / elapsedSeconds));
    }

    private static void keepsSmokeAggregateWindowsIndependentAndBounded() {
        long captureStart = 10_000_000_000L;
        long ownerStart = captureStart + 400_000_000L;
        require(!VanillaSubmitCaptureContext.smokeWindowElapsed(captureStart, captureStart + 999_999_999L),
                "capture diagnostics must not emit before one complete second");
        require(VanillaSubmitCaptureContext.smokeWindowElapsed(captureStart, captureStart + 1_000_000_000L),
                "capture diagnostics must emit at the one-second boundary");
        require(!VanillaSubmitCaptureContext.smokeWindowElapsed(ownerStart, captureStart + 1_000_000_000L),
                "owner diagnostics require their own window instead of inheriting capture time");
        require(VanillaSubmitCaptureContext.smokeWindowElapsed(ownerStart, ownerStart + 1_000_000_000L),
                "owner diagnostics must become due from their independent start");
        require(!VanillaSubmitCaptureContext.smokeWindowElapsed(ownerStart + 1_000_000_000L,
                        ownerStart + 1_000_000_001L),
                "resetting the owner window after emit must suppress per-frame log storms");
        require(!VanillaSubmitCaptureContext.smokeWindowElapsed(ownerStart, ownerStart - 1L),
                "a non-monotonic test clock must fail closed");
    }

    private static void versionsCustomGeometryPerOwnerSlot() {
        float[] positions = {
                0.0F, 0.0F, 0.0F,
                1.0F, 0.0F, 0.0F,
                1.0F, 1.0F, 0.0F,
                0.0F, 1.0F, 0.0F
        };
        int[] indices = {0, 1, 2, 0, 2, 3};
        List<DynamicMeshAsset.Face> faces = List.of(
                new DynamicMeshAsset.Face(FaceDirection.POSITIVE_Z.ordinal(), true)
        );
        DynamicMeshAsset first = VanillaSubmitCaptureContext.customGeometryAsset(
                VanillaSubmitCaptureContext.OwnerKind.ENTITY, 41L, 0, positions, indices, faces
        );
        DynamicMeshAsset second = VanillaSubmitCaptureContext.customGeometryAsset(
                VanillaSubmitCaptureContext.OwnerKind.ENTITY, 41L, 0,
                positions.clone(), indices.clone(), faces
        );
        require(first == second, "unchanged owner geometry slot must reuse its persistent asset object");

        float[] changedPositions = positions.clone();
        changedPositions[3] = 2.0F;
        DynamicMeshAsset changed = VanillaSubmitCaptureContext.customGeometryAsset(
                VanillaSubmitCaptureContext.OwnerKind.ENTITY, 41L, 0,
                changedPositions, indices, faces
        );
        require(changed.id() == first.id(), "changed owner geometry must preserve its persistent asset id");
        require(changed.revision() == first.revision() + 1L,
                "changed owner geometry must advance exactly one asset revision");

        DynamicMeshAsset otherOwner = VanillaSubmitCaptureContext.customGeometryAsset(
                VanillaSubmitCaptureContext.OwnerKind.ENTITY, 42L, 0,
                changedPositions, indices, faces
        );
        require(otherOwner.id() != changed.id(),
                "different owners must never share mutable custom asset identity");
        require(otherOwner.revision() == 1L, "a different owner's custom slot must start at revision one");

        DynamicMeshAsset otherOrdinal = VanillaSubmitCaptureContext.customGeometryAsset(
                VanillaSubmitCaptureContext.OwnerKind.ENTITY, 41L, 1,
                changedPositions, indices, faces
        );
        require(otherOrdinal.id() != changed.id(),
                "different custom ordinals for one owner must remain independent assets");
    }

    private static CameraRenderState camera() {
        CameraRenderState camera = new CameraRenderState();
        camera.pos = new net.minecraft.world.phys.Vec3(128.5D, 70.0D, -42.25D);
        return camera;
    }

    private static DynamicRenderScene.DynamicPrimitive fallback(long entityId) {
        return new DynamicRenderScene.DynamicPrimitive(
                fallbackId(entityId),
                DynamicRenderScene.PrimitiveKind.ENTITY,
                DynamicRenderScene.PrimitiveGeometryKind.IMPOSTOR,
                entityId,
                64.0D,
                0.0D,
                0.0F,
                0.0F,
                0.0F,
                0.5F,
                1.0F,
                0.5F,
                0xFFFF_FFFF,
                0,
                0x00F0_00F0,
                true,
                "context-owner-" + entityId
        );
    }

    private static long fallbackId(long entityId) {
        return 0x0100_0000_0000_0000L | entityId;
    }

    private static RuntimeException expectFailure(Runnable runnable) {
        try {
            runnable.run();
        } catch (RuntimeException ex) {
            return ex;
        }
        throw new AssertionError("expected failure");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}

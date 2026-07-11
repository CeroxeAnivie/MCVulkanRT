package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** Owns frame-local vanilla submit sessions and commits model captures atomically. */
public final class VanillaSubmitCaptureContext {
    private static final long ENTITY_MODEL_NAMESPACE = 0x0400_0000_0000_0000L;
    private static final long BLOCK_ENTITY_MODEL_NAMESPACE = 0x0500_0000_0000_0000L;
    private static final int MAX_MODELS_PER_OWNER = 256;
    private static final int MAX_CUBES_PER_MODEL = 65_536;
    private static final Object LOCK = new Object();
    private static final IdentityHashMap<Object, Owner> OWNERS = new IdentityHashMap<>();
    private static final Set<Long> COMMITTED_PRIMITIVE_IDS = new HashSet<>();
    private static final ThreadLocal<ArrayDeque<Session>> ACTIVE_SESSIONS =
            ThreadLocal.withInitial(ArrayDeque::new);
    private static final AtomicLong COMMITTED_MODEL_BATCHES = new AtomicLong();
    private static final AtomicLong COMMITTED_MODEL_PRIMITIVES = new AtomicLong();
    private static Consumer<DynamicRenderScene.DynamicPrimitive> primitiveSink =
            RenderObservationHooks::dynamicPrimitive;
    private static boolean testSinkInstalled;
    private static long frameEpoch;

    private VanillaSubmitCaptureContext() {
    }

    public static void frameStart() {
        synchronized (LOCK) {
            frameEpoch = Math.addExact(frameEpoch, 1L);
            OWNERS.clear();
            COMMITTED_PRIMITIVE_IDS.clear();
        }
        ACTIVE_SESSIONS.get().clear();
    }

    public static void registerEntity(
            EntityRenderState state,
            long entityId,
            DynamicRenderScene.DynamicPrimitive fallback
    ) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(fallback, "fallback");
        if (entityId < 0L || entityId > 0xFFFF_FFFFL) {
            throw new IllegalArgumentException("entityId must be an unsigned 32-bit value");
        }
        register(state, new Owner(OwnerKind.ENTITY, entityId, fallback));
    }

    public static void registerBlockEntity(
            BlockEntityRenderState state,
            DynamicRenderScene.DynamicPrimitive fallback
    ) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(fallback, "fallback");
        register(state, new Owner(OwnerKind.BLOCK_ENTITY, fallback.id(), fallback));
    }

    public static CaptureSession open(EntityRenderState state, CameraRenderState camera) {
        return openOwner(Objects.requireNonNull(state, "state"), camera);
    }

    public static CaptureSession open(BlockEntityRenderState state, CameraRenderState camera) {
        return openOwner(Objects.requireNonNull(state, "state"), camera);
    }

    public static void captureModel(
            Model<?> model,
            Object state,
            PoseStack poseStack,
            RenderType renderType,
            int lightCoords,
            int tintedColor,
            TextureAtlasSprite sprite
    ) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(poseStack, "poseStack");
        Objects.requireNonNull(renderType, "renderType");
        ArrayDeque<Session> stack = ACTIVE_SESSIONS.get();
        Session session = stack.peek();
        if (session == null || session.owner == null) {
            return;
        }

        Optional<VanillaModelRenderStateAdapter.MaterialPass> resolvedMaterial =
                VanillaModelMaterialResolver.resolve(renderType, sprite, tintedColor);
        if (resolvedMaterial.isEmpty()) {
            return;
        }
        PoseStack.Pose submitPose = poseStack.last().copy();
        if (!session.markSubmission(model, state, submitPose.pose())) {
            return;
        }
        int modelOrdinal = session.submissionCount() - 1;
        if (modelOrdinal >= MAX_MODELS_PER_OWNER) {
            throw new IllegalStateException("vanilla model submissions exceeded per-owner identity capacity");
        }

        VanillaModelRenderStateAdapter.MaterialPass material = resolvedMaterial.get();
        List<VanillaModelRenderStateAdapter.CapturedCube> cubes = VanillaModelRenderStateAdapter.capture(
                model,
                state,
                submitPose,
                session.cameraPosition,
                material
        );
        if (cubes.size() > MAX_CUBES_PER_MODEL) {
            throw new IllegalStateException("vanilla model cubes exceeded per-model identity capacity");
        }
        for (int cubeOrdinal = 0; cubeOrdinal < cubes.size(); cubeOrdinal++) {
            VanillaModelRenderStateAdapter.CapturedCube cube = cubes.get(cubeOrdinal);
            long primitiveId = session.owner.modelPrimitiveId(modelOrdinal, cubeOrdinal);
            VanillaModelRenderStateAdapter.WorldBounds bounds = cube.bounds();
            DynamicMeshInstance meshInstance = cube.instance();
            session.pendingPrimitives.add(new DynamicRenderScene.DynamicPrimitive(
                    primitiveId,
                    session.owner.fallback().kind(),
                    DynamicRenderScene.PrimitiveGeometryKind.MODEL,
                    bounds.centerX(),
                    bounds.centerY(),
                    bounds.centerZ(),
                    0.0F,
                    0.0F,
                    0.0F,
                    bounds.radiusX(),
                    bounds.radiusY(),
                    bounds.radiusZ(),
                    0,
                    material.textureId(),
                    lightCoords,
                    true,
                    session.owner.fallback().debugName()
                            + "/model-" + modelOrdinal
                            + "/" + cube.partPath()
                            + "/cube-" + cube.cubeIndex(),
                    meshInstance
            ));
        }
    }

    static int registeredOwnerCount() {
        synchronized (LOCK) {
            return OWNERS.size();
        }
    }

    static TestSinkScope installTestSink(Consumer<DynamicRenderScene.DynamicPrimitive> sink) {
        Objects.requireNonNull(sink, "sink");
        synchronized (LOCK) {
            if (testSinkInstalled) {
                throw new IllegalStateException("vanilla submit test sink is already installed");
            }
            testSinkInstalled = true;
            primitiveSink = sink;
            return new TestSinkScope();
        }
    }

    private static void register(Object state, Owner owner) {
        synchronized (LOCK) {
            Owner previous = OWNERS.put(state, owner);
            if (previous != null) {
                OWNERS.put(state, previous);
                throw new IllegalStateException("render state registered more than once in one frame");
            }
        }
    }

    private static CaptureSession openOwner(Object state, CameraRenderState camera) {
        Objects.requireNonNull(camera, "camera");
        Vec3 cameraPosition = Objects.requireNonNull(camera.pos, "camera.pos");
        Owner owner;
        long epoch;
        synchronized (LOCK) {
            owner = OWNERS.remove(state);
            epoch = frameEpoch;
        }
        Session session = new Session(owner, cameraPosition, epoch);
        ACTIVE_SESSIONS.get().push(session);
        return new CaptureSession(session);
    }

    private static void close(Session session, boolean commit) {
        ArrayDeque<Session> stack = ACTIVE_SESSIONS.get();
        if (stack.peek() != session) {
            throw new IllegalStateException("vanilla submit capture sessions closed out of order");
        }
        stack.pop();
        if (!commit || session.owner == null) {
            return;
        }
        synchronized (LOCK) {
            if (session.frameEpoch != frameEpoch) {
                throw new IllegalStateException("vanilla submit capture crossed a frame boundary");
            }
        }
        List<DynamicRenderScene.DynamicPrimitive> committed = session.pendingPrimitives.isEmpty()
                ? List.of(session.owner.fallback())
                : List.copyOf(session.pendingPrimitives);
        synchronized (LOCK) {
            HashSet<Long> batchIds = new HashSet<>(committed.size());
            for (DynamicRenderScene.DynamicPrimitive primitive : committed) {
                if (!batchIds.add(primitive.id()) || COMMITTED_PRIMITIVE_IDS.contains(primitive.id())) {
                    throw new IllegalStateException("duplicate dynamic primitive id in vanilla submit frame: "
                            + primitive.id());
                }
            }
            COMMITTED_PRIMITIVE_IDS.addAll(batchIds);
        }
        Consumer<DynamicRenderScene.DynamicPrimitive> sink;
        synchronized (LOCK) {
            sink = primitiveSink;
        }
        for (DynamicRenderScene.DynamicPrimitive primitive : committed) {
            sink.accept(primitive);
        }
        if (!session.pendingPrimitives.isEmpty()) {
            long batches = COMMITTED_MODEL_BATCHES.incrementAndGet();
            long primitives = COMMITTED_MODEL_PRIMITIVES.addAndGet(session.pendingPrimitives.size());
            if (batches <= 4L || batches % 256L == 0L) {
                long assets = session.pendingPrimitives.stream()
                        .map(DynamicRenderScene.DynamicPrimitive::meshInstance)
                        .filter(Objects::nonNull)
                        .map(DynamicMeshInstance::asset)
                        .map(asset -> asset.id())
                        .distinct()
                        .count();
                MCVulkanRT.LOGGER.info(
                        "vanilla model RT capture committed: batches={}, batchPrimitives={}, totalPrimitives={}, assets={}, ownerKind={}",
                        batches,
                        session.pendingPrimitives.size(),
                        primitives,
                        assets,
                        session.owner.kind()
                );
            }
        }
    }

    static final class TestSinkScope implements AutoCloseable {
        private boolean closed;

        @Override
        public void close() {
            synchronized (LOCK) {
                if (closed) {
                    throw new IllegalStateException("vanilla submit test sink scope is already closed");
                }
                closed = true;
                primitiveSink = RenderObservationHooks::dynamicPrimitive;
                testSinkInstalled = false;
            }
        }
    }

    public static final class CaptureSession implements AutoCloseable {
        private final Session session;
        private boolean commit;
        private boolean closed;

        private CaptureSession(Session session) {
            this.session = Objects.requireNonNull(session, "session");
        }

        public void commit() {
            if (closed) {
                throw new IllegalStateException("vanilla submit capture session is already closed");
            }
            commit = true;
        }

        @Override
        public void close() {
            if (closed) {
                throw new IllegalStateException("vanilla submit capture session is already closed");
            }
            closed = true;
            VanillaSubmitCaptureContext.close(session, commit);
        }
    }

    private static final class Session {
        private final Owner owner;
        private final Vec3 cameraPosition;
        private final long frameEpoch;
        private final List<SeenSubmission> submissions = new ArrayList<>();
        private final List<DynamicRenderScene.DynamicPrimitive> pendingPrimitives = new ArrayList<>();

        private Session(Owner owner, Vec3 cameraPosition, long frameEpoch) {
            this.owner = owner;
            this.cameraPosition = new Vec3(cameraPosition.x, cameraPosition.y, cameraPosition.z);
            this.frameEpoch = frameEpoch;
        }

        private boolean markSubmission(Model<?> model, Object state, Matrix4f pose) {
            int[] poseBits = matrixBits(pose);
            for (SeenSubmission submission : submissions) {
                if (submission.model() == model
                        && submission.state() == state
                        && java.util.Arrays.equals(submission.poseBits(), poseBits)) {
                    return false;
                }
            }
            submissions.add(new SeenSubmission(model, state, poseBits));
            return true;
        }

        private int submissionCount() {
            return submissions.size();
        }
    }

    private record SeenSubmission(Model<?> model, Object state, int[] poseBits) {
        private SeenSubmission {
            model = Objects.requireNonNull(model, "model");
            poseBits = java.util.Arrays.copyOf(Objects.requireNonNull(poseBits, "poseBits"), poseBits.length);
        }

        @Override
        public int[] poseBits() {
            return java.util.Arrays.copyOf(poseBits, poseBits.length);
        }
    }

    private record Owner(OwnerKind kind, long stableId, DynamicRenderScene.DynamicPrimitive fallback) {
        private Owner {
            kind = Objects.requireNonNull(kind, "kind");
            fallback = Objects.requireNonNull(fallback, "fallback");
            if (stableId < 0L) {
                throw new IllegalArgumentException("vanilla submit owner id must not be negative");
            }
        }

        private long modelPrimitiveId(int modelOrdinal, int cubeOrdinal) {
            if (modelOrdinal < 0 || modelOrdinal >= MAX_MODELS_PER_OWNER
                    || cubeOrdinal < 0 || cubeOrdinal >= MAX_CUBES_PER_MODEL) {
                throw new IllegalArgumentException("vanilla model primitive ordinal outside encoded range");
            }
            if (kind == OwnerKind.ENTITY) {
                return ENTITY_MODEL_NAMESPACE
                        | (stableId << 24)
                        | ((long) modelOrdinal << 16)
                        | cubeOrdinal;
            }
            long mixed = mix64(stableId
                    ^ (long) modelOrdinal * 0x9E37_79B9_7F4A_7C15L
                    ^ (long) cubeOrdinal * 0xD1B5_4A32_D192_ED03L);
            return BLOCK_ENTITY_MODEL_NAMESPACE | (mixed & 0x00FF_FFFF_FFFF_FFFFL);
        }
    }

    private enum OwnerKind {
        ENTITY,
        BLOCK_ENTITY
    }

    private static int[] matrixBits(Matrix4f matrix) {
        return new int[]{
                Float.floatToRawIntBits(matrix.m00()),
                Float.floatToRawIntBits(matrix.m01()),
                Float.floatToRawIntBits(matrix.m02()),
                Float.floatToRawIntBits(matrix.m03()),
                Float.floatToRawIntBits(matrix.m10()),
                Float.floatToRawIntBits(matrix.m11()),
                Float.floatToRawIntBits(matrix.m12()),
                Float.floatToRawIntBits(matrix.m13()),
                Float.floatToRawIntBits(matrix.m20()),
                Float.floatToRawIntBits(matrix.m21()),
                Float.floatToRawIntBits(matrix.m22()),
                Float.floatToRawIntBits(matrix.m23()),
                Float.floatToRawIntBits(matrix.m30()),
                Float.floatToRawIntBits(matrix.m31()),
                Float.floatToRawIntBits(matrix.m32()),
                Float.floatToRawIntBits(matrix.m33())
        };
    }

    private static long mix64(long value) {
        value ^= value >>> 33;
        value *= 0xFF51_AFD7_ED55_8CCDL;
        value ^= value >>> 33;
        value *= 0xC4CE_B9FE_1A85_EC53L;
        return value ^ value >>> 33;
    }
}

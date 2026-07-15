package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.PrimitiveTopology;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.Model;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Matrix4f;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.bridge.material.RtRuntimeTextureMirror;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAsset;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAssetIdAllocator;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.MinecraftFramePacingPolicy;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverTimeline;
import top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** Owns frame-local vanilla submit sessions and commits model captures atomically. */
public final class VanillaSubmitCaptureContext {
    private static final long ENTITY_MODEL_NAMESPACE = 0x0400_0000_0000_0000L;
    private static final long BLOCK_ENTITY_MODEL_NAMESPACE = 0x0500_0000_0000_0000L;
    private static final int CUSTOM_GEOMETRY_FEATURE_KIND = 5;
    private static final int MAX_MODELS_PER_OWNER = 256;
    private static final int MAX_FEATURES_PER_OWNER = 4_096;
    private static final int MAX_OWNER_SCOPED_CUSTOM_ASSETS = 16_384;
    private static final int MAX_CUBES_PER_MODEL = 65_536;
    private static final Object LOCK = new Object();
    private static final IdentityHashMap<Object, Owner> OWNERS = new IdentityHashMap<>();
    private static final Set<Long> COMMITTED_PRIMITIVE_IDS = new HashSet<>();
    private static final LinkedHashMap<CustomGeometrySlotKey, VersionedCustomAsset> OWNER_CUSTOM_ASSETS =
            new LinkedHashMap<>(256, 0.75F, true);
    private static final ThreadLocal<ArrayDeque<Session>> ACTIVE_SESSIONS =
            ThreadLocal.withInitial(ArrayDeque::new);
    private static final AtomicLong COMMITTED_MODEL_BATCHES = new AtomicLong();
    private static final AtomicLong COMMITTED_MODEL_PRIMITIVES = new AtomicLong();
    private static Consumer<DynamicRenderScene.DynamicPrimitive> primitiveSink =
            RenderObservationHooks::dynamicPrimitive;
    private static Consumer<DynamicRenderScene.DynamicModelInstance> modelInstanceSink =
            RenderObservationHooks::dynamicModelInstance;
    private static Consumer<DynamicRenderScene.BillboardParticle> particleSink =
            RenderObservationHooks::dynamicParticle;
    private static Consumer<DynamicRenderScene.Beam> beamSink = RenderObservationHooks::dynamicBeam;
    private static boolean testSinkInstalled;
    private static long frameEpoch;
    private static long smokeCaptureWindowStartNanos;
    private static long smokeOwnerWindowStartNanos;
    private static long smokeCaptureCalls;
    private static long smokeCapturedCubes;
    private static long smokeCommittedOwners;
    private static long smokeCommittedPrimitives;
    private static final long[] smokeStageNanos = new long[SmokeStage.values().length];
    /*
     * Vanilla gives us a view-local submission list, while the RT TLAS needs
     * persistent primitive identities. Keep the causality ledger completely
     * out of the normal path: it exists to prove whether a topology change was
     * caused by vanilla extraction/culling, model-part visibility, or our ID
     * encoding before any lifetime policy is changed.
     */
    private static final Map<OwnerIdentity, OwnerTopology> smokeCurrentOwners = new LinkedHashMap<>();
    private static Map<OwnerIdentity, OwnerTopology> smokePreviousOwners = Map.of();
    private static long smokeRegisteredOwners;
    private static long smokeOpenedOwners;
    private static long smokeCommittedModelOwners;
    private static long smokeCommittedFallbackOwners;
    private static long smokeOwnerAdded;
    private static long smokeOwnerRemoved;
    private static long smokeOwnerTopologyChanged;
    private static long smokeOwnerTransformChanged;
    private static long smokeOwnerTransformChangedPrimitives;
    private static long smokeOwnerModeChanged;
    private static long smokeOwnerDuplicateCommit;
    private static final ArrayList<String> smokeTopologySamples = new ArrayList<>(8);

    private VanillaSubmitCaptureContext() {
    }

    public static void frameStart() {
        finalizeSmokeFrame();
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

    /**
     * Opens an observation-only boundary around Minecraft's first-person hand pass.
     *
     * <p>The hand pass is not yet renderer-owned, so treating its submit nodes as
     * RT geometry would silently mix a view-space overlay into world TLAS data.
     * Keep this session diagnostic-only until the full hand composition path has
     * an explicit renderer-owned coordinate contract. It samples only a bounded
     * transform fingerprint and never resolves a material, captures a cube, or
     * submits a primitive.</p>
     */
    public static CaptureSession openFirstPersonHandDiagnostic(CameraRenderState camera) {
        Objects.requireNonNull(camera, "camera");
        long epoch;
        synchronized (LOCK) {
            epoch = frameEpoch;
        }
        Session session = Session.handDiagnostic(camera, epoch);
        ACTIVE_SESSIONS.get().push(session);
        return new CaptureSession(session);
    }

    public static void captureModel(
            Model<?> model,
            Object state,
            PoseStack poseStack,
            RenderType renderType,
            int lightCoords,
            int overlayCoords,
            int tintedColor,
            TextureAtlasSprite sprite,
            int outlineColor
    ) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(poseStack, "poseStack");
        Objects.requireNonNull(renderType, "renderType");
        ArrayDeque<Session> stack = ACTIVE_SESSIONS.get();
        Session session = stack.peek();
        if (session == null) {
            return;
        }
        if (session.handDiagnostic != null) {
            session.handDiagnostic.observe(model, state, poseStack.last().pose());
            return;
        }
        if (session.owner == null) {
            return;
        }

        boolean profile = RtTakeoverTimeline.edgeLoggingEnabled();
        long stageStart = profile ? System.nanoTime() : 0L;
        Optional<VanillaModelRenderStateAdapter.MaterialPass> resolvedMaterial =
                VanillaModelMaterialResolver.resolve(renderType, sprite, tintedColor);
        recordSmokeStage(profile, SmokeStage.MATERIAL_RESOLVE, stageStart);
        if (resolvedMaterial.isEmpty()) {
            return;
        }
        stageStart = profile ? System.nanoTime() : 0L;
        PoseStack.Pose submitPose = poseStack.last().copy();
        VanillaModelRenderStateAdapter.MaterialPass material = resolvedMaterial.get()
                .withOverlayCoords(overlayCoords)
                .withOutlineColor(outlineColor, renderType.isOutline());
        if (!session.markSubmission(model, state, submitPose.pose(), material)) {
            recordSmokeStage(profile, SmokeStage.DEDUP, stageStart);
            return;
        }
        recordSmokeStage(profile, SmokeStage.DEDUP, stageStart);
        int modelOrdinal = session.submissionCount() - 1;
        if (modelOrdinal >= MAX_MODELS_PER_OWNER) {
            throw new IllegalStateException("vanilla model submissions exceeded per-owner identity capacity");
        }

        stageStart = profile ? System.nanoTime() : 0L;
        int capturedCubes = session.captureModelIntoPendingPrimitives(
                model,
                state,
                submitPose,
                material,
                modelOrdinal,
                lightCoords
        );
        recordSmokeStage(profile, SmokeStage.CUBE_CAPTURE, stageStart);
        if (capturedCubes > MAX_CUBES_PER_MODEL) {
            throw new IllegalStateException("vanilla model cubes exceeded per-model identity capacity");
        }
        recordSmokeStage(profile, SmokeStage.PRIMITIVE_BUILD, stageStart);
        if (profile) {
            smokeCaptureCalls++;
            smokeCapturedCubes += capturedCubes;
        }
    }

    /** Adds a raw vanilla item-quad submission to the current owner's stable RT model lane. */
    public static void captureSubmittedItem(
            PoseStack poseStack,
            ItemDisplayContext displayContext,
            int lightCoords,
            int[] tintLayers,
            List<BakedQuad> quads,
            ItemStackRenderState.FoilType foilType
    ) {
        Session session = ACTIVE_SESSIONS.get().peek();
        if (session == null || session.owner == null || session.handDiagnostic != null) {
            return;
        }
        VanillaItemRenderStateAdapter.SubmittedQuadCapture capture =
                VanillaItemRenderStateAdapter.captureSubmittedQuads(
                        displayContext,
                        poseStack,
                        tintLayers,
                        quads,
                        foilType
                );
        if (capture == null) {
            return;
        }
        session.captureSubmittedItem(capture, lightCoords);
    }

    public static void captureFlame(PoseStack poseStack, EntityRenderState state, float rotationX, float rotationY,
                                    float rotationZ, float rotationW) {
        Session session = activeFeatureSession();
        if (session == null) {
            return;
        }
        session.captureFlame(poseStack, state, rotationX, rotationY, rotationZ, rotationW);
    }

    public static void captureShadow(
            PoseStack poseStack,
            float radius,
            List<EntityRenderState.ShadowPiece> pieces
    ) {
        Session session = activeFeatureSession();
        if (session == null || radius <= 0.0F || pieces.isEmpty()) {
            return;
        }
        RenderType renderType = RenderTypes.entityShadow(
                Identifier.withDefaultNamespace("textures/misc/shadow.png")
        );
        VanillaModelRenderStateAdapter.MaterialPass material = VanillaModelMaterialResolver
                .resolve(renderType, null, -1)
                .orElseThrow(() -> new IllegalStateException("vanilla shadow material did not resolve"));
        CapturingVertexConsumer vertices = new CapturingVertexConsumer();
        for (EntityRenderState.ShadowPiece piece : pieces) {
            AABB bounds = piece.shapeBelow().bounds();
            float x0 = piece.relativeX() + (float) bounds.minX;
            float x1 = piece.relativeX() + (float) bounds.maxX;
            float y = piece.relativeY() + (float) bounds.minY;
            float z0 = piece.relativeZ() + (float) bounds.minZ;
            float z1 = piece.relativeZ() + (float) bounds.maxZ;
            float u0 = -x0 / (2.0F * radius) + 0.5F;
            float u1 = -x1 / (2.0F * radius) + 0.5F;
            float v0 = -z0 / (2.0F * radius) + 0.5F;
            float v1 = -z1 / (2.0F * radius) + 0.5F;
            int alpha = Math.max(0, Math.min(255, Math.round(piece.alpha() * 255.0F)));
            addFeatureVertex(vertices, x0, y, z0, 255, 255, 255, alpha, u0, v0);
            addFeatureVertex(vertices, x0, y, z1, 255, 255, 255, alpha, u0, v1);
            addFeatureVertex(vertices, x1, y, z1, 255, 255, 255, alpha, u1, v1);
            addFeatureVertex(vertices, x1, y, z0, 255, 255, 255, alpha, u1, v0);
        }
        session.captureCustomGeometry(
                vertices.toMesh(PrimitiveTopology.QUADS, affine(poseStack.last().pose()), material),
                0x00F0_00F0
        );
    }

    public static void captureLeash(EntityRenderState.LeashState leashState) {
        Session session = activeFeatureSession();
        if (session != null) {
            session.captureLeash(leashState);
        }
    }

    public static void captureGizmoLine(Vec3 start, Vec3 end, int rgba8, float width) {
        Session session = activeFeatureSession();
        if (session != null) {
            session.captureGizmoLine(start, end, rgba8, width);
        }
    }

    public static void captureGizmoPoint(Vec3 position, int rgba8, float size) {
        Session session = activeFeatureSession();
        if (session != null) {
            session.captureGizmoPoint(position, rgba8, size);
        }
    }

    public static void captureGizmoQuad(Vec3 a, Vec3 b, Vec3 c, Vec3 d, int rgba8) {
        CapturingVertexConsumer vertices = new CapturingVertexConsumer();
        addGizmoVertex(vertices, a, rgba8); addGizmoVertex(vertices, b, rgba8);
        addGizmoVertex(vertices, c, rgba8); addGizmoVertex(vertices, d, rgba8);
        Session session = activeFeatureSession();
        if (session != null) session.captureCustomGeometry(vertices.toMesh(PrimitiveTopology.QUADS));
    }

    public static void captureGizmoFan(Vec3[] points, int rgba8) {
        if (points == null || points.length < 3) return;
        CapturingVertexConsumer vertices = new CapturingVertexConsumer();
        for (Vec3 point : points) addGizmoVertex(vertices, point, rgba8);
        Session session = activeFeatureSession();
        if (session != null) session.captureCustomGeometry(vertices.toMesh(PrimitiveTopology.TRIANGLE_FAN));
    }

    private static void addGizmoVertex(CapturingVertexConsumer vertices, Vec3 point, int rgba8) {
        vertices.addVertex((float) point.x, (float) point.y, (float) point.z).setColor(rgba8);
    }

    public static void captureShapeOutline(PoseStack poseStack, VoxelShape shape, int rgba8, float width) {
        Session session = activeFeatureSession();
        if (session != null) {
            session.captureShapeOutline(poseStack, shape, rgba8, width);
        }
    }

    public static void captureCustomGeometry(
            PoseStack poseStack,
            RenderType renderType,
            SubmitNodeCollector.CustomGeometryRenderer renderer
    ) {
        Session session = activeFeatureSession();
        if (session == null || renderType.isOutline()) {
            return;
        }
        CapturingVertexConsumer vertices = new CapturingVertexConsumer();
        PoseStack localPoseStack = new PoseStack();
        renderer.render(localPoseStack.last().copy(), vertices);
        VanillaModelRenderStateAdapter.MaterialPass material = VanillaModelMaterialResolver
                .resolve(renderType, null, -1)
                .orElseGet(() -> untexturedMaterial(renderType.hasBlending()));
        session.captureCustomGeometry(vertices.toMesh(
                renderType.primitiveTopology(),
                affine(poseStack.last().pose()),
                material
        ));
    }

    public static void captureText(
            PoseStack poseStack,
            FormattedCharSequence text,
            float x,
            float y,
            boolean dropShadow,
            Font.DisplayMode displayMode,
            int lightCoords,
            int color,
            int backgroundColor,
            int outlineColor
    ) {
        Session session = activeFeatureSession();
        if (session == null) {
            return;
        }
        Font font = Minecraft.getInstance().font;
        DynamicMeshInstance.AffineTransform transform = affine(poseStack.last().pose());
        if (outlineColor == 0) {
            capturePreparedText(
                    session,
                    font.prepareText(text, x, y, color, dropShadow, false, backgroundColor),
                    displayMode,
                    lightCoords,
                    transform
            );
            return;
        }
        capturePreparedText(
                session,
                font.prepare8xTextOutline(text, x, y, outlineColor),
                Font.DisplayMode.NORMAL,
                lightCoords,
                transform
        );
        capturePreparedText(
                session,
                font.prepareText(text, x, y, color, false, false, 0),
                Font.DisplayMode.POLYGON_OFFSET,
                lightCoords,
                transform
        );
    }

    private static void capturePreparedText(
            Session session,
            Font.PreparedText preparedText,
            Font.DisplayMode displayMode,
            int lightCoords,
            DynamicMeshInstance.AffineTransform transform
    ) {
        preparedText.visit(new Font.GlyphVisitor() {
            @Override
            public void acceptRenderable(TextRenderable renderable) {
                RtRuntimeTextureMirror.RegisteredTexture texture =
                        RtRuntimeTextureMirror.publishFontTexture(renderable.textureView());
                RenderType renderType = renderable.renderType(displayMode);
                VanillaModelRenderStateAdapter.MaterialPass material = texture.textureId()
                        != RtTextureCatalog.MISSING_TEXTURE_ID
                        ? VanillaModelMaterialResolver.materialPass(
                                renderType,
                                texture.textureId(),
                                texture.hasTransparentTexels(),
                                -1
                        )
                        : VanillaModelMaterialResolver.resolve(renderType, null, -1)
                                .orElseGet(() -> untexturedMaterial(renderType.hasBlending()));
                material = material.withAlwaysOnTop(displayMode == Font.DisplayMode.SEE_THROUGH);
                CapturingVertexConsumer vertices = new CapturingVertexConsumer();
                renderable.render(new Matrix4f(), vertices, lightCoords, false);
                session.captureCustomGeometry(
                        vertices.toMesh(renderType.primitiveTopology(), transform, material),
                        lightCoords
                );
            }
        });
    }

    private static void addFeatureVertex(
            CapturingVertexConsumer vertices,
            float x,
            float y,
            float z,
            int red,
            int green,
            int blue,
            int alpha,
            float u,
            float v
    ) {
        vertices.addVertex(x, y, z).setColor(red, green, blue, alpha).setUv(u, v);
    }

    private static Session activeFeatureSession() {
        Session session = ACTIVE_SESSIONS.get().peek();
        return session == null || session.owner == null || session.handDiagnostic != null ? null : session;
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
            if (RtTakeoverTimeline.edgeLoggingEnabled()) {
                smokeRegisteredOwners++;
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
        if (owner != null && RtTakeoverTimeline.edgeLoggingEnabled()) {
            smokeOpenedOwners++;
        }
        boolean legacyTestSink;
        synchronized (LOCK) {
            legacyTestSink = testSinkInstalled;
        }
        Session session = new Session(owner, camera, epoch, legacyTestSink);
        ACTIVE_SESSIONS.get().push(session);
        return new CaptureSession(session);
    }

    private static void close(Session session, boolean commit) {
        boolean profile = RtTakeoverTimeline.edgeLoggingEnabled();
        long stageStart = profile ? System.nanoTime() : 0L;
        ArrayDeque<Session> stack = ACTIVE_SESSIONS.get();
        if (stack.peek() != session) {
            throw new IllegalStateException("vanilla submit capture sessions closed out of order");
        }
        stack.pop();
        if (!commit) {
            return;
        }
        if (session.handDiagnostic != null) {
            session.handDiagnostic.commit();
            return;
        }
        if (session.owner == null) {
            return;
        }
        synchronized (LOCK) {
            if (session.frameEpoch != frameEpoch) {
                throw new IllegalStateException("vanilla submit capture crossed a frame boundary");
            }
        }
        List<DynamicRenderScene.DynamicPrimitive> committed = List.copyOf(session.pendingPrimitives);
        List<DynamicRenderScene.DynamicModelInstance> committedModelInstances =
                List.copyOf(session.pendingModelInstances);
        if (profile) {
            recordSmokeOwnerCommit(session.owner, committed, committedModelInstances);
        }
        recordSmokeStage(profile, SmokeStage.SESSION_CLOSE, stageStart);
        stageStart = profile ? System.nanoTime() : 0L;
        synchronized (LOCK) {
            HashSet<Long> batchIds = new HashSet<>(committed.size());
            for (DynamicRenderScene.DynamicPrimitive primitive : committed) {
                if (!batchIds.add(primitive.id()) || COMMITTED_PRIMITIVE_IDS.contains(primitive.id())) {
                    throw new IllegalStateException("duplicate dynamic primitive id in vanilla submit frame: "
                            + primitive.id());
                }
            }
            for (DynamicRenderScene.DynamicModelInstance instance : committedModelInstances) {
                if (!batchIds.add(instance.id()) || COMMITTED_PRIMITIVE_IDS.contains(instance.id())) {
                    throw new IllegalStateException("duplicate dynamic model instance id in vanilla submit frame: "
                            + instance.id());
                }
            }
            COMMITTED_PRIMITIVE_IDS.addAll(batchIds);
        }
        recordSmokeStage(profile, SmokeStage.ID_VALIDATION, stageStart);
        Consumer<DynamicRenderScene.DynamicPrimitive> sink;
        Consumer<DynamicRenderScene.DynamicModelInstance> modelSink;
        Consumer<DynamicRenderScene.BillboardParticle> particleConsumer;
        Consumer<DynamicRenderScene.Beam> beamConsumer;
        synchronized (LOCK) {
            sink = primitiveSink;
            modelSink = modelInstanceSink;
            particleConsumer = particleSink;
            beamConsumer = beamSink;
        }
        stageStart = profile ? System.nanoTime() : 0L;
        for (DynamicRenderScene.DynamicPrimitive primitive : committed) {
            sink.accept(primitive);
        }
        for (DynamicRenderScene.DynamicModelInstance instance : committedModelInstances) {
            modelSink.accept(instance);
        }
        for (DynamicRenderScene.BillboardParticle particle : session.pendingParticles) {
            particleConsumer.accept(particle);
        }
        for (DynamicRenderScene.Beam beam : session.pendingBeams) {
            beamConsumer.accept(beam);
        }
        recordSmokeStage(profile, SmokeStage.SINK, stageStart);
        if (profile) {
            smokeCommittedOwners++;
            smokeCommittedPrimitives += committed.size() + committedModelInstances.size();
            maybeLogSmokeWindow();
        }
        if (!session.pendingModelInstances.isEmpty()) {
            long batches = COMMITTED_MODEL_BATCHES.incrementAndGet();
            long primitives = COMMITTED_MODEL_PRIMITIVES.addAndGet(session.pendingModelInstances.size());
            /*
             * The per-second smoke aggregate above is the complete evidence
             * stream.  Re-formatting a model batch every 256 owners made the
             * render thread contend on Log4j while camera motion submitted
             * thousands of owners per second.  Keep the initial marker for
             * launch audit compatibility, then sample rarely outside smoke.
             */
            if (batches <= 4L || batches % modelCaptureLogInterval() == 0L) {
                long assets = session.pendingModelInstances.stream()
                        .map(DynamicRenderScene.DynamicModelInstance::asset)
                        .map(asset -> asset.id())
                        .distinct()
                        .count();
                MCVulkanRT.LOGGER.info(
                        "vanilla model RT capture committed: batches={}, batchPrimitives={}, totalPrimitives={}, assets={}, ownerKind={}",
                        batches,
                        session.pendingModelInstances.size(),
                        primitives,
                        assets,
                        session.owner.kind()
                );
            }
        }
    }

    private static long modelCaptureLogInterval() {
        return MinecraftFramePacingPolicy.smokeHighFpsBenchmarkEnabled()
                || RtTakeoverTimeline.edgeLoggingEnabled()
                ? 16_384L
                : 256L;
    }

    private static void recordSmokeStage(boolean profile, SmokeStage stage, long startNanos) {
        if (profile) {
            smokeStageNanos[stage.ordinal()] += System.nanoTime() - startNanos;
        }
    }

    private static void maybeLogSmokeWindow() {
        long now = System.nanoTime();
        if (smokeCaptureWindowStartNanos == 0L) {
            smokeCaptureWindowStartNanos = now;
            return;
        }
        if (!smokeWindowElapsed(smokeCaptureWindowStartNanos, now)) {
            return;
        }
        StringBuilder stages = new StringBuilder(160);
        for (SmokeStage stage : SmokeStage.values()) {
            if (!stages.isEmpty()) {
                stages.append(',');
            }
            stages.append(stage.name().toLowerCase(java.util.Locale.ROOT))
                    .append('=')
                    .append(smokeStageNanos[stage.ordinal()] / 1_000L);
        }
        RtTakeoverTimeline.logSmokeAggregate(
                "vanillaModelCapture",
                "windowMs=" + (now - smokeCaptureWindowStartNanos) / 1_000_000L
                        + ", captureCalls=" + smokeCaptureCalls
                        + ", capturedCubes=" + smokeCapturedCubes
                        + ", committedOwners=" + smokeCommittedOwners
                        + ", committedPrimitives=" + smokeCommittedPrimitives
                        + ", micros={" + stages + "}"
        );
        smokeCaptureWindowStartNanos = now;
        smokeCaptureCalls = 0L;
        smokeCapturedCubes = 0L;
        smokeCommittedOwners = 0L;
        smokeCommittedPrimitives = 0L;
        java.util.Arrays.fill(smokeStageNanos, 0L);
    }

    private static void finalizeSmokeFrame() {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        for (Map.Entry<OwnerIdentity, OwnerTopology> entry : smokeCurrentOwners.entrySet()) {
            OwnerTopology previous = smokePreviousOwners.get(entry.getKey());
            if (previous == null) {
                smokeOwnerAdded++;
                rememberSmokeTopologySample("added", entry.getKey(), entry.getValue());
            } else if (!previous.sameTopology(entry.getValue())) {
                smokeOwnerTopologyChanged++;
                if (previous.modelGeometry() != entry.getValue().modelGeometry()) {
                    smokeOwnerModeChanged++;
                }
                rememberSmokeTopologySample("changed", entry.getKey(), entry.getValue());
            }
            if (previous != null && previous.transformFingerprint() != entry.getValue().transformFingerprint()) {
                smokeOwnerTransformChanged++;
                smokeOwnerTransformChangedPrimitives += entry.getValue().primitiveCount();
                rememberSmokeTopologySample("transform", entry.getKey(), entry.getValue());
            }
        }
        for (Map.Entry<OwnerIdentity, OwnerTopology> entry : smokePreviousOwners.entrySet()) {
            if (!smokeCurrentOwners.containsKey(entry.getKey())) {
                smokeOwnerRemoved++;
                rememberSmokeTopologySample("removed", entry.getKey(), entry.getValue());
            }
        }
        smokePreviousOwners = Map.copyOf(smokeCurrentOwners);
        smokeCurrentOwners.clear();
        maybeLogSmokeOwnerLedger();
    }

    private static void recordSmokeOwnerCommit(
            Owner owner,
            List<DynamicRenderScene.DynamicPrimitive> primitives,
            List<DynamicRenderScene.DynamicModelInstance> modelInstances
    ) {
        OwnerIdentity identity = new OwnerIdentity(owner.kind(), owner.stableId());
        long topologyFingerprint = 0x9E37_79B9_7F4A_7C15L;
        long transformFingerprint = 0xD1B5_4A32_D192_ED03L;
        boolean modelGeometry = false;
        for (DynamicRenderScene.DynamicPrimitive primitive : primitives) {
            modelGeometry |= primitive.meshInstance() != null;
            topologyFingerprint = mix64(topologyFingerprint ^ primitive.id());
            if (primitive.meshInstance() != null) {
                topologyFingerprint = mix64(topologyFingerprint ^ primitive.meshInstance().asset().id());
                DynamicMeshInstance.AffineTransform transform = primitive.meshInstance().transform();
                for (int matrixIndex = 0; matrixIndex < 12; matrixIndex++) {
                    transformFingerprint = mix64(transformFingerprint
                            ^ Float.floatToRawIntBits(transform.value(matrixIndex)));
                }
            }
        }
        for (DynamicRenderScene.DynamicModelInstance instance : modelInstances) {
            modelGeometry = true;
            topologyFingerprint = mix64(topologyFingerprint ^ instance.id());
            topologyFingerprint = mix64(topologyFingerprint ^ instance.asset().id());
            DynamicMeshInstance.AffineTransform transform = instance.transform();
            for (int matrixIndex = 0; matrixIndex < 12; matrixIndex++) {
                transformFingerprint = mix64(transformFingerprint
                        ^ Float.floatToRawIntBits(transform.value(matrixIndex)));
            }
        }
        OwnerTopology topology = new OwnerTopology(
                modelGeometry,
                Math.addExact(primitives.size(), modelInstances.size()),
                topologyFingerprint,
                transformFingerprint
        );
        OwnerTopology previous = smokeCurrentOwners.put(identity, topology);
        if (previous != null) {
            smokeOwnerDuplicateCommit++;
            rememberSmokeTopologySample("duplicate", identity, topology);
        }
        if (modelGeometry) {
            smokeCommittedModelOwners++;
        } else {
            smokeCommittedFallbackOwners++;
        }
    }

    private static void maybeLogSmokeOwnerLedger() {
        long now = System.nanoTime();
        if (smokeOwnerWindowStartNanos == 0L) {
            smokeOwnerWindowStartNanos = now;
            return;
        }
        if (!smokeWindowElapsed(smokeOwnerWindowStartNanos, now)) {
            return;
        }
        RtTakeoverTimeline.logSmokeAggregate(
                "vanillaEntityOwnership",
                "windowMs=" + (now - smokeOwnerWindowStartNanos) / 1_000_000L
                        + ", registered=" + smokeRegisteredOwners
                        + ", opened=" + smokeOpenedOwners
                        + ", modelOwners=" + smokeCommittedModelOwners
                        + ", fallbackOwners=" + smokeCommittedFallbackOwners
                        + ", added=" + smokeOwnerAdded
                        + ", removed=" + smokeOwnerRemoved
                        + ", topologyChanged=" + smokeOwnerTopologyChanged
                        + ", transformChanged=" + smokeOwnerTransformChanged
                        + ", transformChangedPrimitives=" + smokeOwnerTransformChangedPrimitives
                        + ", modeChanged=" + smokeOwnerModeChanged
                        + ", duplicateCommit=" + smokeOwnerDuplicateCommit
                        + ", previousActive=" + smokePreviousOwners.size()
                        + ", samples=" + smokeTopologySamples
        );
        smokeOwnerWindowStartNanos = now;
        smokeRegisteredOwners = 0L;
        smokeOpenedOwners = 0L;
        smokeCommittedModelOwners = 0L;
        smokeCommittedFallbackOwners = 0L;
        smokeOwnerAdded = 0L;
        smokeOwnerRemoved = 0L;
        smokeOwnerTopologyChanged = 0L;
        smokeOwnerTransformChanged = 0L;
        smokeOwnerTransformChangedPrimitives = 0L;
        smokeOwnerModeChanged = 0L;
        smokeOwnerDuplicateCommit = 0L;
        smokeTopologySamples.clear();
    }

    static boolean smokeWindowElapsed(long windowStartNanos, long nowNanos) {
        if (windowStartNanos <= 0L) {
            return false;
        }
        if (nowNanos < windowStartNanos) {
            return false;
        }
        return nowNanos - windowStartNanos >= 1_000_000_000L;
    }

    private static void rememberSmokeTopologySample(
            String event,
            OwnerIdentity identity,
            OwnerTopology topology
    ) {
        if (smokeTopologySamples.size() >= 8) {
            return;
        }
        smokeTopologySamples.add(event
                + ':' + identity.kind()
                + '#' + Long.toUnsignedString(identity.stableId())
                + "/model=" + topology.modelGeometry()
                + "/count=" + topology.primitiveCount()
                + "/topologyFp=0x" + Long.toUnsignedString(topology.topologyFingerprint(), 16)
                + "/transformFp=0x" + Long.toUnsignedString(topology.transformFingerprint(), 16));
    }

    private enum SmokeStage {
        MATERIAL_RESOLVE,
        DEDUP,
        CUBE_CAPTURE,
        PRIMITIVE_BUILD,
        SESSION_CLOSE,
        ID_VALIDATION,
        SINK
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
        private final CameraRenderState camera;
        private final long frameEpoch;
        private final HandDiagnostic handDiagnostic;
        private final boolean legacyTestSink;
        private final List<SeenSubmission> submissions = new ArrayList<>();
        private final List<DynamicRenderScene.DynamicPrimitive> pendingPrimitives = new ArrayList<>();
        private final List<DynamicRenderScene.DynamicModelInstance> pendingModelInstances = new ArrayList<>();
        private final List<DynamicRenderScene.BillboardParticle> pendingParticles = new ArrayList<>();
        private final List<DynamicRenderScene.Beam> pendingBeams = new ArrayList<>();
        private int submittedItemOrdinal;
        private int featureOrdinal;
        private int customGeometryOrdinal;

        private Session(Owner owner, CameraRenderState camera, long frameEpoch, boolean legacyTestSink) {
            this.owner = owner;
            CameraRenderState source = Objects.requireNonNull(camera, "camera");
            this.camera = new CameraRenderState();
            this.camera.pos = new Vec3(source.pos.x, source.pos.y, source.pos.z);
            this.camera.viewRotationMatrix = new Matrix4f(source.viewRotationMatrix);
            this.frameEpoch = frameEpoch;
            this.handDiagnostic = null;
            this.legacyTestSink = legacyTestSink;
        }

        private Session(CameraRenderState camera, long frameEpoch, HandDiagnostic handDiagnostic) {
            this.owner = null;
            CameraRenderState source = Objects.requireNonNull(camera, "camera");
            this.camera = new CameraRenderState();
            this.camera.pos = new Vec3(source.pos.x, source.pos.y, source.pos.z);
            this.camera.viewRotationMatrix = new Matrix4f(source.viewRotationMatrix);
            this.frameEpoch = frameEpoch;
            this.handDiagnostic = Objects.requireNonNull(handDiagnostic, "handDiagnostic");
            this.legacyTestSink = false;
        }

        private static Session handDiagnostic(CameraRenderState camera, long frameEpoch) {
            return new Session(camera, frameEpoch, new HandDiagnostic(camera.yRot, frameEpoch));
        }

        private boolean markSubmission(
                Model<?> model,
                Object state,
                Matrix4f pose,
                VanillaModelRenderStateAdapter.MaterialPass material
        ) {
            SeenSubmission candidate = SeenSubmission.of(model, state, pose, material);
            for (SeenSubmission submission : submissions) {
                if (submission.sameSubmission(candidate)) {
                    return false;
                }
            }
            submissions.add(candidate);
            return true;
        }

        private int submissionCount() {
            return submissions.size();
        }

        private int captureModelIntoPendingPrimitives(
                Model<?> model,
                Object state,
                PoseStack.Pose submitPose,
                VanillaModelRenderStateAdapter.MaterialPass material,
                int modelOrdinal,
                int lightCoords
        ) {
            int primitiveStart = legacyTestSink ? pendingPrimitives.size() : pendingModelInstances.size();
            VanillaModelRenderStateAdapter.captureInto(
                    model,
                    state,
                    submitPose,
                    camera,
                    material,
                    new ModelSubmissionSink(this, material, modelOrdinal, lightCoords)
            );
            return (legacyTestSink ? pendingPrimitives.size() : pendingModelInstances.size()) - primitiveStart;
        }

        private void captureSubmittedItem(
                VanillaItemRenderStateAdapter.SubmittedQuadCapture capture,
                int lightCoords
        ) {
            if (submittedItemOrdinal >= MAX_MODELS_PER_OWNER) {
                throw new IllegalStateException("raw item submissions exceeded per-owner identity capacity");
            }
            long primitiveId = owner.featurePrimitiveId(1, submittedItemOrdinal++);
            pendingModelInstances.add(new DynamicRenderScene.DynamicModelInstance(
                    primitiveId,
                    owner.fallback().kind(),
                    capture.asset(),
                    capture.transform(),
                    capture.faceMaterials(),
                    lightCoords,
                    owner.fallback().debugName() + "-item"
            ));
        }

        private void captureFlame(
                PoseStack poseStack,
                EntityRenderState state,
                float rotationX,
                float rotationY,
                float rotationZ,
                float rotationW
        ) {
            float scale = state.boundingBoxWidth * 1.4F;
            if (!Float.isFinite(scale) || scale <= 0.0F || state.boundingBoxHeight <= 0.0F) {
                return;
            }
            TextureAtlasSprite fire0 = Minecraft.getInstance().getAtlasManager().get(ModelBakery.FIRE_0);
            TextureAtlasSprite fire1 = Minecraft.getInstance().getAtlasManager().get(ModelBakery.FIRE_1);
            Matrix4f transformMatrix = new Matrix4f(poseStack.last().pose())
                    .scale(scale)
                    .rotate(new org.joml.Quaternionf(rotationX, rotationY, rotationZ, rotationW));
            float remainingHeight = state.boundingBoxHeight / scale;
            transformMatrix.translate(0.0F, 0.0F, 0.3F - (int) remainingHeight * 0.02F);
            float halfWidth = 0.5F;
            float yOffset = 0.0F;
            float zOffset = 0.0F;
            int layer = 0;
            int lightCoords = LightCoordsUtil.withBlock(state.lightCoords, 15);
            while (remainingHeight > 0.0F) {
                TextureAtlasSprite sprite = (layer & 1) == 0 ? fire0 : fire1;
                boolean mirrored = (layer / 2 & 1) == 0;
                float u0 = mirrored ? 1.0F : 0.0F;
                float u1 = mirrored ? 0.0F : 1.0F;
                VanillaModelRenderStateAdapter.MaterialPass material = VanillaModelMaterialResolver
                        .resolve(
                                RenderTypes.entityCutoutCull(Sheets.BLOCKS_MAPPER.sheet()),
                                sprite,
                                -1
                        )
                        .orElseThrow(() -> new IllegalStateException("vanilla fire material did not resolve"));
                CapturingVertexConsumer vertices = new CapturingVertexConsumer();
                addFeatureVertex(vertices, -halfWidth, -yOffset, zOffset, 255, 255, 255, 255, u1, 1.0F);
                addFeatureVertex(vertices, halfWidth, -yOffset, zOffset, 255, 255, 255, 255, u0, 1.0F);
                addFeatureVertex(vertices, halfWidth, 1.4F - yOffset, zOffset, 255, 255, 255, 255, u0, 0.0F);
                addFeatureVertex(vertices, -halfWidth, 1.4F - yOffset, zOffset, 255, 255, 255, 255, u1, 0.0F);
                captureCustomGeometry(
                        vertices.toMesh(PrimitiveTopology.QUADS, affine(transformMatrix), material),
                        lightCoords
                );
                remainingHeight -= 0.45F;
                yOffset -= 0.45F;
                halfWidth *= 0.9F;
                zOffset -= 0.03F;
                layer++;
            }
        }

        private void captureLeash(EntityRenderState.LeashState leashState) {
            Objects.requireNonNull(leashState, "leashState");
            if (leashState.start.equals(leashState.end)) {
                return;
            }
            pendingBeams.add(new DynamicRenderScene.Beam(
                    owner.featurePrimitiveId(3, nextFeatureOrdinal()),
                    DynamicRenderScene.BeamKind.GENERIC,
                    leashState.start.x, leashState.start.y, leashState.start.z,
                    leashState.end.x, leashState.end.y, leashState.end.z,
                    0.025F,
                    0xFFB08060,
                    0,
                    owner.fallback().packedLight(),
                    false
            ));
        }

        private void captureGizmoLine(Vec3 start, Vec3 end, int rgba8, float width) {
            if (start.equals(end) || !Float.isFinite(width) || width <= 0.0F) {
                return;
            }
            pendingBeams.add(new DynamicRenderScene.Beam(
                    owner.featurePrimitiveId(6, nextFeatureOrdinal()),
                    DynamicRenderScene.BeamKind.GENERIC,
                    start.x, start.y, start.z, end.x, end.y, end.z,
                    width * 0.5F, rgba8, 0, 0x00F0_00F0, false
            ));
        }

        private void captureGizmoPoint(Vec3 position, int rgba8, float size) {
            if (!Float.isFinite(size) || size <= 0.0F) {
                return;
            }
            pendingParticles.add(new DynamicRenderScene.BillboardParticle(
                    owner.featurePrimitiveId(7, nextFeatureOrdinal()),
                    DynamicRenderScene.ParticleKind.OPAQUE_BILLBOARD,
                    position.x, position.y, position.z, size, rgba8, 0,
                    owner.fallback().packedLight(), 0.0F,
                    0.0F, 0.0F, 0.0F, 1.0F,
                    0.0F, 1.0F, 0.0F, 1.0F, ((rgba8 >>> 24) & 0xFF) / 255.0F
            ));
        }

        private void captureShapeOutline(PoseStack poseStack, VoxelShape shape, int rgba8, float width) {
            Objects.requireNonNull(poseStack, "poseStack");
            Objects.requireNonNull(shape, "shape");
            if (!Float.isFinite(width) || width <= 0.0F) {
                return;
            }
            Matrix4f matrix = poseStack.last().pose();
            for (AABB box : shape.toAabbs()) {
                Vec3[] corners = new Vec3[]{
                        transformPoint(matrix, box.minX, box.minY, box.minZ),
                        transformPoint(matrix, box.maxX, box.minY, box.minZ),
                        transformPoint(matrix, box.maxX, box.maxY, box.minZ),
                        transformPoint(matrix, box.minX, box.maxY, box.minZ),
                        transformPoint(matrix, box.minX, box.minY, box.maxZ),
                        transformPoint(matrix, box.maxX, box.minY, box.maxZ),
                        transformPoint(matrix, box.maxX, box.maxY, box.maxZ),
                        transformPoint(matrix, box.minX, box.maxY, box.maxZ)
                };
                int[][] edges = {{0, 1}, {1, 2}, {2, 3}, {3, 0}, {4, 5}, {5, 6}, {6, 7}, {7, 4}, {0, 4}, {1, 5}, {2, 6}, {3, 7}};
                for (int[] edge : edges) {
                    Vec3 start = corners[edge[0]];
                    Vec3 end = corners[edge[1]];
                    pendingBeams.add(new DynamicRenderScene.Beam(
                            owner.featurePrimitiveId(4, nextFeatureOrdinal()),
                            DynamicRenderScene.BeamKind.GENERIC,
                            start.x, start.y, start.z, end.x, end.y, end.z,
                            width * 0.5F, rgba8, 0, 0x00F0_00F0, false
                    ));
                }
            }
        }

        private void captureCustomGeometry(CapturedCustomMesh mesh) {
            captureCustomGeometry(mesh, owner.fallback().packedLight());
        }

        private void captureCustomGeometry(CapturedCustomMesh mesh, int packedLight) {
            if (mesh == null) {
                return;
            }
            int ordinal = nextCustomGeometryOrdinal();
            DynamicMeshAsset asset = customGeometryAsset(owner, ordinal, mesh.geometry());
            pendingModelInstances.add(new DynamicRenderScene.DynamicModelInstance(
                    owner.featurePrimitiveId(CUSTOM_GEOMETRY_FEATURE_KIND, ordinal),
                    owner.fallback().kind(),
                    asset,
                    mesh.transform(),
                    mesh.faceMaterials(),
                    packedLight,
                    owner.fallback().debugName() + "-custom"
            ));
        }

        private static Vec3 transformPoint(Matrix4f matrix, double x, double y, double z) {
            return new Vec3(
                    matrix.m00() * x + matrix.m10() * y + matrix.m20() * z + matrix.m30(),
                    matrix.m01() * x + matrix.m11() * y + matrix.m21() * z + matrix.m31(),
                    matrix.m02() * x + matrix.m12() * y + matrix.m22() * z + matrix.m32()
            );
        }

        private int nextFeatureOrdinal() {
            if (featureOrdinal >= MAX_FEATURES_PER_OWNER) {
                throw new IllegalStateException("feature submissions exceeded per-owner identity capacity");
            }
            return featureOrdinal++;
        }

        private int nextCustomGeometryOrdinal() {
            if (customGeometryOrdinal >= MAX_FEATURES_PER_OWNER) {
                throw new IllegalStateException("custom geometry submissions exceeded per-owner identity capacity");
            }
            return customGeometryOrdinal++;
        }
    }

    private static final class CapturingVertexConsumer implements VertexConsumer {
        private final ArrayList<Vertex> vertices = new ArrayList<>();

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            vertices.add(new Vertex(x, y, z, 0xFFFF_FFFF, 0.0F, 0.0F));
            return this;
        }

        @Override public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            return setRgba8(red | green << 8 | blue << 16 | alpha << 24);
        }
        @Override public VertexConsumer setColor(int argb) { return setRgba8(argbToRgba8(argb)); }
        @Override public VertexConsumer setUv(float u, float v) { replace(vertices.size() - 1, null, new float[]{u, v}); return this; }
        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
        @Override public VertexConsumer setLineWidth(float width) { return this; }

        private VertexConsumer setRgba8(int rgba8) {
            replace(vertices.size() - 1, rgba8, null);
            return this;
        }

        private void replace(int index, Integer rgba8, float[] uv) {
            if (index < 0) throw new IllegalStateException("vertex attribute submitted before a vertex");
            Vertex previous = vertices.get(index);
            vertices.set(index, new Vertex(previous.x(), previous.y(), previous.z(),
                    rgba8 == null ? previous.rgba8() : rgba8,
                    uv == null ? previous.u() : uv[0], uv == null ? previous.v() : uv[1]));
        }

        private CapturedCustomMesh toMesh(PrimitiveTopology topology) {
            return toMesh(
                    topology,
                    DynamicMeshInstance.AffineTransform.identity(),
                    untexturedMaterial(false)
            );
        }

        private CapturedCustomMesh toMesh(
                PrimitiveTopology topology,
                DynamicMeshInstance.AffineTransform transform,
                VanillaModelRenderStateAdapter.MaterialPass material
        ) {
            if (vertices.size() < topology.primitiveLength || topology == PrimitiveTopology.LINES
                    || topology == PrimitiveTopology.DEBUG_LINES || topology == PrimitiveTopology.DEBUG_LINE_STRIP
                    || topology == PrimitiveTopology.POINTS) return null;
            ArrayList<Integer> indices = new ArrayList<>();
            ArrayList<DynamicMeshAsset.Face> faces = new ArrayList<>();
            ArrayList<DynamicMeshInstance.FaceMaterial> materials = new ArrayList<>();
            if (topology == PrimitiveTopology.QUADS) {
                for (int base = 0; base + 3 < vertices.size(); base += 4) {
                    addQuad(indices, faces, materials, material, base, base + 1, base + 2, base + 3);
                }
            } else {
                for (int index = 2; index < vertices.size(); index += topology == PrimitiveTopology.TRIANGLES ? 3 : 1) {
                    int first = topology == PrimitiveTopology.TRIANGLE_FAN ? 0 : topology == PrimitiveTopology.TRIANGLE_STRIP ? index - 2 : index - 2;
                    int second = topology == PrimitiveTopology.TRIANGLE_FAN ? index - 1 : index - 1;
                    if (topology == PrimitiveTopology.TRIANGLES) { first = index - 2; second = index - 1; }
                    addQuad(indices, faces, materials, material, first, second, index, index);
                }
            }
            if (faces.isEmpty()) return null;
            float[] positions = new float[vertices.size() * 3];
            for (int i = 0; i < vertices.size(); i++) { Vertex v = vertices.get(i); positions[i * 3] = v.x(); positions[i * 3 + 1] = v.y(); positions[i * 3 + 2] = v.z(); }
            int[] packedIndices = indices.stream().mapToInt(Integer::intValue).toArray();
            return new CapturedCustomMesh(new CustomGeometryKey(positions, packedIndices, faces), transform, materials);
        }

        private void addQuad(
                ArrayList<Integer> indices,
                ArrayList<DynamicMeshAsset.Face> faces,
                ArrayList<DynamicMeshInstance.FaceMaterial> materials,
                VanillaModelRenderStateAdapter.MaterialPass material,
                int a,
                int b,
                int c,
                int d
        ) {
            indices.add(a); indices.add(b); indices.add(c); indices.add(a); indices.add(c); indices.add(d);
            faces.add(new DynamicMeshAsset.Face(FaceDirection.POSITIVE_Y.ordinal(), true));
            Vertex vertexA = vertices.get(a);
            Vertex vertexB = vertices.get(b);
            Vertex vertexC = vertices.get(c);
            Vertex vertexD = vertices.get(d);
            materials.add(new DynamicMeshInstance.FaceMaterial(
                    material.textureId(),
                    material.uvTransform().pack(vertexA.u(), vertexA.v()),
                    material.uvTransform().pack(vertexB.u(), vertexB.v()),
                    material.uvTransform().pack(vertexC.u(), vertexC.v()),
                    material.uvTransform().pack(vertexD.u(), vertexD.v()),
                    vertexA.rgba8(),
                    true,
                    material.alphaCutout(),
                    material.blendMode(),
                    material.lightEmission(),
                    material.foilMode(),
                    material.outlineRgba8(),
                    material.outlineOnly(),
                    material.alwaysOnTop(),
                    material.overlayCoords()
            ));
        }
    }

    private record Vertex(float x, float y, float z, int rgba8, float u, float v) { }
    private record CapturedCustomMesh(
            CustomGeometryKey geometry,
            DynamicMeshInstance.AffineTransform transform,
            List<DynamicMeshInstance.FaceMaterial> faceMaterials
    ) {
        private CapturedCustomMesh {
            geometry = Objects.requireNonNull(geometry, "geometry");
            transform = Objects.requireNonNull(transform, "transform");
            faceMaterials = List.copyOf(Objects.requireNonNull(faceMaterials, "faceMaterials"));
        }
    }

    private static DynamicMeshInstance.AffineTransform affine(Matrix4f matrix) {
        return new DynamicMeshInstance.AffineTransform(
                matrix.m00(), matrix.m10(), matrix.m20(), matrix.m30(),
                matrix.m01(), matrix.m11(), matrix.m21(), matrix.m31(),
                matrix.m02(), matrix.m12(), matrix.m22(), matrix.m32()
        );
    }

    private static VanillaModelRenderStateAdapter.MaterialPass untexturedMaterial(boolean translucent) {
        return new VanillaModelRenderStateAdapter.MaterialPass(
                RtTextureCatalog.MISSING_TEXTURE_ID,
                0xFFFF_FFFF,
                false,
                false,
                translucent
                        ? DynamicMeshInstance.BlendMode.TRANSLUCENT
                        : DynamicMeshInstance.BlendMode.OPAQUE,
                0,
                0,
                0,
                false,
                false,
                false,
                DynamicMeshInstance.FaceMaterial.NO_OVERLAY_COORDS,
                VanillaModelRenderStateAdapter.UvTransform.identity()
        );
    }

    private static int argbToRgba8(int argb) {
        return ((argb >>> 16) & 0xFF)
                | (((argb >>> 8) & 0xFF) << 8)
                | ((argb & 0xFF) << 16)
                | (argb & 0xFF00_0000);
    }

    static DynamicMeshAsset customGeometryAsset(
            OwnerKind ownerKind,
            long ownerStableId,
            int ordinal,
            float[] positions,
            int[] indices,
            List<DynamicMeshAsset.Face> faces
    ) {
        return customGeometryAsset(
                new CustomGeometrySlotKey(ownerKind, ownerStableId, ordinal),
                new CustomGeometryKey(positions, indices, faces)
        );
    }

    private static DynamicMeshAsset customGeometryAsset(
            Owner owner,
            int ordinal,
            CustomGeometryKey geometry
    ) {
        return customGeometryAsset(
                new CustomGeometrySlotKey(owner.kind(), owner.stableId(), ordinal),
                geometry
        );
    }

    private static DynamicMeshAsset customGeometryAsset(
            CustomGeometrySlotKey slot,
            CustomGeometryKey geometry
    ) {
        synchronized (LOCK) {
            VersionedCustomAsset current = OWNER_CUSTOM_ASSETS.get(slot);
            if (current != null && current.geometry().equals(geometry)) {
                return current.asset();
            }
            long assetId = current == null
                    ? DynamicMeshAssetIdAllocator.next(DynamicMeshAssetIdAllocator.Domain.PROCEDURAL_MODEL)
                    : current.asset().id();
            long revision = current == null ? 1L : Math.addExact(current.asset().revision(), 1L);
            DynamicMeshAsset asset = geometry.createAsset(assetId, revision);
            OWNER_CUSTOM_ASSETS.put(slot, new VersionedCustomAsset(geometry, asset));
            while (OWNER_CUSTOM_ASSETS.size() > MAX_OWNER_SCOPED_CUSTOM_ASSETS) {
                OWNER_CUSTOM_ASSETS.remove(OWNER_CUSTOM_ASSETS.keySet().iterator().next());
            }
            return asset;
        }
    }

    private static final class CustomGeometryKey {
        private final int[] positionBits;
        private final int[] indices;
        private final List<DynamicMeshAsset.Face> faces;
        private final int hashCode;

        private CustomGeometryKey(float[] positions, int[] indices, List<DynamicMeshAsset.Face> faces) {
            this.positionBits = new int[positions.length];
            for (int index = 0; index < positions.length; index++) {
                this.positionBits[index] = Float.floatToRawIntBits(positions[index]);
            }
            this.indices = java.util.Arrays.copyOf(indices, indices.length);
            this.faces = List.copyOf(faces);
            int hash = java.util.Arrays.hashCode(positionBits);
            hash = 31 * hash + java.util.Arrays.hashCode(this.indices);
            this.hashCode = 31 * hash + this.faces.hashCode();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof CustomGeometryKey that
                    && java.util.Arrays.equals(positionBits, that.positionBits)
                    && java.util.Arrays.equals(indices, that.indices)
                    && faces.equals(that.faces);
        }

        @Override
        public int hashCode() {
            return hashCode;
        }

        private DynamicMeshAsset createAsset(long assetId, long revision) {
            float[] positions = new float[positionBits.length];
            for (int index = 0; index < positionBits.length; index++) {
                positions[index] = Float.intBitsToFloat(positionBits[index]);
            }
            return new DynamicMeshAsset(assetId, revision, positions, indices, faces);
        }
    }

    private record CustomGeometrySlotKey(OwnerKind ownerKind, long ownerStableId, int ordinal) {
        private CustomGeometrySlotKey {
            ownerKind = Objects.requireNonNull(ownerKind, "ownerKind");
            if (ownerStableId < 0L) {
                throw new IllegalArgumentException("custom geometry owner id must not be negative");
            }
            if (ordinal < 0 || ordinal >= MAX_FEATURES_PER_OWNER) {
                throw new IllegalArgumentException("custom geometry ordinal outside encoded range");
            }
        }
    }

    private record VersionedCustomAsset(CustomGeometryKey geometry, DynamicMeshAsset asset) {
        private VersionedCustomAsset {
            geometry = Objects.requireNonNull(geometry, "geometry");
            asset = Objects.requireNonNull(asset, "asset");
        }
    }

    /** Binds one vanilla submitModel call to its stable owner/model namespace. */
    private static final class ModelSubmissionSink implements VanillaModelRenderStateAdapter.CubeSink {
        private final Session session;
        private final VanillaModelRenderStateAdapter.MaterialPass material;
        private final int modelOrdinal;
        private final int lightCoords;
        private int cubeOrdinal;

        private ModelSubmissionSink(
                Session session,
                VanillaModelRenderStateAdapter.MaterialPass material,
                int modelOrdinal,
                int lightCoords
        ) {
            this.session = Objects.requireNonNull(session, "session");
            this.material = Objects.requireNonNull(material, "material");
            this.modelOrdinal = modelOrdinal;
            this.lightCoords = lightCoords;
        }

        @Override
        public void accept(
                DynamicMeshAsset asset,
                DynamicMeshInstance.AffineTransform transform,
                List<DynamicMeshInstance.FaceMaterial> faceMaterials,
                int cubeIndex
        ) {
            if (cubeOrdinal >= MAX_CUBES_PER_MODEL) {
                throw new IllegalStateException("vanilla model cubes exceeded per-model identity capacity");
            }
            int ordinal = cubeOrdinal++;
            long primitiveId = session.owner.modelPrimitiveId(modelOrdinal, ordinal);
            if (session.legacyTestSink) {
                session.pendingPrimitives.add(new DynamicRenderScene.DynamicPrimitive(
                    primitiveId,
                    session.owner.fallback().kind(),
                    DynamicRenderScene.PrimitiveGeometryKind.MODEL,
                    transform.translateX(), transform.translateY(), transform.translateZ(),
                    0.0F, 0.0F, 0.0F,
                    1.0F, 1.0F, 1.0F,
                    lightCoords,
                    material.textureId(),
                    0,
                    true,
                    session.owner.fallback().debugName(),
                    new DynamicMeshInstance(asset, transform, faceMaterials)
                ));
                return;
            }
            session.pendingModelInstances.add(new DynamicRenderScene.DynamicModelInstance(
                    primitiveId,
                    session.owner.fallback().kind(),
                    asset,
                    transform,
                    faceMaterials,
                    lightCoords,
                    session.owner.fallback().debugName()
            ));
        }
    }

    /**
     * Fixed-size, allocation-free first-person hand observation. The yaw value
     * is unwrapped from Minecraft's [-180, 180] representation so a real full
     * camera turn can be distinguished from a normal per-frame pose update.
     */
    private static final class HandDiagnostic {
        private static boolean initialized;
        private static float previousYaw;
        private static double unwrappedYaw;
        private static long completedTurns;
        private static long previousFrameEpoch;
        private static int previousModelSubmissions;
        private static long previousPoseFingerprint;
        private static long previousModelFingerprint;

        private final float yaw;
        private final long frameEpoch;
        private int modelSubmissions;
        private long poseFingerprint = 0x6A09_E667_F3BC_C909L;
        private long modelFingerprint = 0xBB67_AE85_84CA_A73BL;

        private HandDiagnostic(float yaw, long frameEpoch) {
            this.yaw = yaw;
            this.frameEpoch = frameEpoch;
        }

        private void observe(Model<?> model, Object state, Matrix4f pose) {
            modelSubmissions++;
            modelFingerprint = mix64(modelFingerprint ^ System.identityHashCode(model));
            modelFingerprint = mix64(modelFingerprint ^ System.identityHashCode(state));
            poseFingerprint = mix64(poseFingerprint ^ matrixFingerprint(pose));
        }

        private void commit() {
            if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
                return;
            }
            if (!initialized) {
                initialized = true;
                previousYaw = yaw;
                unwrappedYaw = yaw;
                completedTurns = completedTurn(unwrappedYaw);
                remember();
                return;
            }
            float delta = yaw - previousYaw;
            if (delta > 180.0F) {
                delta -= 360.0F;
            } else if (delta < -180.0F) {
                delta += 360.0F;
            }
            unwrappedYaw += delta;
            long turn = completedTurn(unwrappedYaw);
            if (turn != completedTurns) {
                MCVulkanRT.LOGGER.info(
                        "rt first-person hand yaw-turn evidence: turn={}, frameEpoch={}, previousFrameEpoch={}, rawYaw={}=>{}, unwrappedYaw={}, modelSubmissions={}=>{}, poseFingerprint=0x{}=>0x{}, modelFingerprint=0x{}=>0x{}, captureMode=diagnosticOnly, rtHandOwnerSubmitted=false",
                        turn,
                        frameEpoch,
                        previousFrameEpoch,
                        previousYaw,
                        yaw,
                        unwrappedYaw,
                        previousModelSubmissions,
                        modelSubmissions,
                        Long.toUnsignedString(previousPoseFingerprint, 16),
                        Long.toUnsignedString(poseFingerprint, 16),
                        Long.toUnsignedString(previousModelFingerprint, 16),
                        Long.toUnsignedString(modelFingerprint, 16)
                );
                completedTurns = turn;
            }
            previousYaw = yaw;
            remember();
        }

        private void remember() {
            previousFrameEpoch = frameEpoch;
            previousModelSubmissions = modelSubmissions;
            previousPoseFingerprint = poseFingerprint;
            previousModelFingerprint = modelFingerprint;
        }

        private static long completedTurn(double yaw) {
            return (long) Math.floor(yaw / 360.0D);
        }

        private static long matrixFingerprint(Matrix4f matrix) {
            long value = 0x3C6E_F372_FE94_F82BL;
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m00()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m01()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m02()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m03()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m10()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m11()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m12()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m13()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m20()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m21()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m22()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m23()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m30()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m31()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m32()));
            return mix64(value ^ Float.floatToRawIntBits(matrix.m33()));
        }
    }

    /** Exact pose identity without a per-submit int[16] clone. */
    private record SeenSubmission(
            Model<?> model,
            Object state,
            VanillaModelRenderStateAdapter.MaterialPass material,
            int m00, int m01, int m02, int m03,
            int m10, int m11, int m12, int m13,
            int m20, int m21, int m22, int m23,
            int m30, int m31, int m32, int m33
    ) {
        private static SeenSubmission of(
                Model<?> model,
                Object state,
                Matrix4f matrix,
                VanillaModelRenderStateAdapter.MaterialPass material
        ) {
            return new SeenSubmission(
                    Objects.requireNonNull(model, "model"),
                    state,
                    Objects.requireNonNull(material, "material"),
                    Float.floatToRawIntBits(matrix.m00()), Float.floatToRawIntBits(matrix.m01()),
                    Float.floatToRawIntBits(matrix.m02()), Float.floatToRawIntBits(matrix.m03()),
                    Float.floatToRawIntBits(matrix.m10()), Float.floatToRawIntBits(matrix.m11()),
                    Float.floatToRawIntBits(matrix.m12()), Float.floatToRawIntBits(matrix.m13()),
                    Float.floatToRawIntBits(matrix.m20()), Float.floatToRawIntBits(matrix.m21()),
                    Float.floatToRawIntBits(matrix.m22()), Float.floatToRawIntBits(matrix.m23()),
                    Float.floatToRawIntBits(matrix.m30()), Float.floatToRawIntBits(matrix.m31()),
                    Float.floatToRawIntBits(matrix.m32()), Float.floatToRawIntBits(matrix.m33())
            );
        }

        private boolean sameSubmission(SeenSubmission other) {
            return model == other.model && state == other.state && material.equals(other.material)
                    && m00 == other.m00 && m01 == other.m01 && m02 == other.m02 && m03 == other.m03
                    && m10 == other.m10 && m11 == other.m11 && m12 == other.m12 && m13 == other.m13
                    && m20 == other.m20 && m21 == other.m21 && m22 == other.m22 && m23 == other.m23
                    && m30 == other.m30 && m31 == other.m31 && m32 == other.m32 && m33 == other.m33;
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

        private long featurePrimitiveId(int featureKind, int ordinal) {
            if (featureKind < 0 || featureKind > 255 || ordinal < 0 || ordinal >= MAX_FEATURES_PER_OWNER) {
                throw new IllegalArgumentException("feature primitive identity outside encoded range");
            }
            long mixed = mix64(stableId
                    ^ (long) featureKind * 0x9E37_79B9_7F4A_7C15L
                    ^ (long) ordinal * 0xD1B5_4A32_D192_ED03L);
            return 0x0600_0000_0000_0000L | (mixed & 0x00FF_FFFF_FFFF_FFFFL);
        }
    }

    private record OwnerIdentity(OwnerKind kind, long stableId) {
    }

    private record OwnerTopology(
            boolean modelGeometry,
            int primitiveCount,
            long topologyFingerprint,
            long transformFingerprint
    ) {
        private boolean sameTopology(OwnerTopology other) {
            return modelGeometry == other.modelGeometry
                    && primitiveCount == other.primitiveCount
                    && topologyFingerprint == other.topologyFingerprint;
        }
    }

    enum OwnerKind {
        ENTITY,
        BLOCK_ENTITY
    }

    private static long mix64(long value) {
        value ^= value >>> 33;
        value *= 0xFF51_AFD7_ED55_8CCDL;
        value ^= value >>> 33;
        value *= 0xC4CE_B9FE_1A85_EC53L;
        return value ^ value >>> 33;
    }
}

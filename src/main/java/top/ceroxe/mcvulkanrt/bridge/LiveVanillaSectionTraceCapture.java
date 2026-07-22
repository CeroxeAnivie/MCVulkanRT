package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor;
import top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTraceComparator;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTraceNormal;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTraceSemantics;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTriangleMesh;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Bounded, opt-in owner capture inside the real live {@link SectionCompiler}.
 *
 * <p>The compile worker already owns exact block, quad, tint, AO and light
 * facts immediately before they enter transient {@code MeshData}. Capturing at
 * that boundary avoids a second section compilation and lets the later RT
 * worker compare canonical fields by block and face. Disabled workers perform
 * only one ThreadLocal read at each observed compiler call.</p>
 */
public final class LiveVanillaSectionTraceCapture {
    private static final int MAX_QUADS = boundedPositiveIntProperty(
            "mcvulkanrt.oracleTrace.maxQuadsPerSection", 65_536, 262_144
    );
    private static final ThreadLocal<Session> ACTIVE = new ThreadLocal<>();
    private static final ThreadLocal<Completed> COMPLETED = new ThreadLocal<>();
    private static final AtomicLong INCOMPLETE_CAPTURES = new AtomicLong();

    private LiveVanillaSectionTraceCapture() {
    }

    public static void begin(SectionKey key) {
        Objects.requireNonNull(key, "key");
        abort();
        ACTIVE.set(new Session(key));
    }

    public static boolean active() {
        return ACTIVE.get() != null;
    }

    public static void abort() {
        ACTIVE.remove();
        COMPLETED.remove();
    }

    public static void finish(SectionKey key, SectionCompiler.Results results) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(results, "results");
        Session session = ACTIVE.get();
        ACTIVE.remove();
        COMPLETED.remove();
        if (session == null || !session.key.equals(key)) {
            return;
        }
        session.finishFluidQuads();
        SectionRenderTrace raw = VanillaCompiledSectionTraceCapture.capture(key, results.renderedLayers);
        if (session.incompleteReason != null) {
            COMPLETED.set(new Completed(key, results, raw, null, session.incompleteReason));
            return;
        }
        SectionRenderTrace ownerEnriched = session.enrichOwners(raw);
        if (ownerEnriched == null) {
            COMPLETED.set(new Completed(key, results, raw, null, session.incompleteReason));
            return;
        }
        if (session.quads.size() != raw.quads().size()) {
            COMPLETED.set(new Completed(
                    key,
                    results,
                    raw,
                    null,
                    "capturedQuadCount:" + session.quads.size() + '/' + raw.quads().size()
            ));
            return;
        }
        SectionRenderTrace enriched = new SectionRenderTrace(
                SectionRenderTrace.FORMAT_VERSION,
                SectionRenderTrace.Source.VANILLA_COMPILED,
                key,
                -1L,
                session.quads.stream().map(OwnedQuad::raw).toList()
        );
        SectionRenderTraceComparator.Result parity = SectionRenderTraceComparator.compare(
                raw, enriched, SectionRenderTraceComparator.Policy.full()
        );
        if (!parity.matches()) {
            COMPLETED.set(new Completed(
                    key, results, raw, null, "ownerParity:" + parity.firstDifference().field()
            ));
            return;
        }
        if (session.fabricQuadCount > 0) {
            /*
             * The final Fabric consumer is the authoritative pre-builder value.
             * Full parity above proves that no transform or packing rule was
             * lost before MeshData. Runtime comparison remains geometry-only,
             * so preserve MeshData's exact packed attributes and attach owner
             * identity rather than pretending atlas UV is sprite-local UV.
             */
            COMPLETED.set(new Completed(key, results, raw, ownerEnriched, "completeFabric"));
            return;
        }
        SectionRenderTrace canonical = new SectionRenderTrace(
                SectionRenderTrace.FORMAT_VERSION,
                SectionRenderTrace.Source.VANILLA_COMPILED,
                key,
                -1L,
                session.quads.stream().map(OwnedQuad::canonical).toList()
        );
        COMPLETED.set(new Completed(key, results, raw, canonical, "complete"));
    }

    public static SectionRenderTrace consume(
            SectionKey key,
            SectionCompiler.Results results
    ) {
        Completed completed = COMPLETED.get();
        COMPLETED.remove();
        if (completed == null || completed.results != results || !completed.key.equals(key)) {
            return null;
        }
        if (completed.canonical == null) {
            long count = INCOMPLETE_CAPTURES.incrementAndGet();
            if ((count & (count - 1L)) == 0L) {
                MCVulkanRT.LOGGER.warn(
                        "live vanilla section owner capture incomplete: key={}, reason={}, count={}",
                        key,
                        completed.reason,
                        count
                );
            }
            return completed.raw;
        }
        return completed.canonical;
    }

    public static void recordBlock(
            int localX,
            int localY,
            int localZ,
            int voxelTypeId,
            ChunkSectionLayer layer,
            BakedQuad quad,
            QuadInstance instance,
            float offsetX,
            float offsetY,
            float offsetZ
    ) {
        Session session = ACTIVE.get();
        if (session == null || session.incompleteReason != null) {
            return;
        }
        try {
            int[] positions = new int[12];
            int[] atlasUv = new int[8];
            int[] rawColors = new int[4];
            int[] canonicalColors = new int[4];
            int[] lightmaps = new int[4];
            TextureAtlasSprite sprite = quad.materialInfo().sprite();
            int textureId = VanillaMaterialExtractor.registerDynamicTexture(sprite).textureId();
            int lightEmission = quad.materialInfo().lightEmission();
            for (int vertex = 0; vertex < 4; vertex++) {
                var position = quad.position(vertex);
                positions[vertex * 3] = fixed(position.x() + offsetX);
                positions[vertex * 3 + 1] = fixed(position.y() + offsetY);
                positions[vertex * 3 + 2] = fixed(position.z() + offsetZ);
                long packedUv = quad.packedUV(vertex);
                float u = Float.intBitsToFloat((int) (packedUv >>> 32));
                float v = Float.intBitsToFloat((int) packedUv);
                atlasUv[vertex * 2] = uv16(u);
                atlasUv[vertex * 2 + 1] = uv16(v);
                int argb = instance.getColor(vertex);
                canonicalColors[vertex] = argb;
                rawColors[vertex] = argbToAbgr(argb);
                lightmaps[vertex] = instance.getLightCoordsWithEmission(vertex, lightEmission);
            }
            int sourceBlockIndex = SectionVoxelSnapshot.localBlockIndex(localX, localY, localZ);
            int faceDirection = faceDirection(quad.direction().getStepX(), quad.direction().getStepY(),
                    quad.direction().getStepZ());
            int normal = SectionTraceNormal.fromFixedPositions(positions);
            int tintIndex = quad.materialInfo().tintIndex();
            int[] shadeFactors = tintIndex == SectionTriangleMesh.NO_TINT_INDEX
                    ? SectionTraceSemantics.exactShadeFactors(canonicalColors, 0xffff_ffff)
                    : SectionTraceSemantics.unknownValues(4);
            SectionRenderTrace.Quad raw = new SectionRenderTrace.Quad(
                    layer.ordinal(), voxelTypeId, SectionRenderTrace.UNKNOWN, quad.materialInfo().flags(),
                    positions, normal, atlasUv, rawColors, lightmaps, sourceBlockIndex, faceDirection,
                    tintIndex, shadeFactors, SectionRenderTrace.UNKNOWN, 0,
                    SectionRenderTrace.UNKNOWN, SectionRenderTrace.UNKNOWN, SectionRenderTrace.UNKNOWN,
                    SectionTraceSemantics.unknownValues(4)
            );
            SectionRenderTrace.Quad canonical = new SectionRenderTrace.Quad(
                    layer.ordinal(), voxelTypeId, textureId, SectionRenderTrace.UNKNOWN,
                    positions, normal, localSpriteUv16(atlasUv, sprite), canonicalColors, lightmaps,
                    sourceBlockIndex, faceDirection,
                    tintIndex, shadeFactors, SectionRenderTrace.UNKNOWN, 0,
                    SectionRenderTrace.UNKNOWN, SectionRenderTrace.UNKNOWN, SectionRenderTrace.UNKNOWN,
                    SectionTraceSemantics.unknownValues(4)
            );
            session.add(new OwnedQuad(raw, canonical));
        } catch (RuntimeException failure) {
            session.fail("blockCapture:" + failure.getClass().getSimpleName());
        }
    }

    public static void bindBlockOwner(int localX, int localY, int localZ, int voxelTypeId) {
        Session session = ACTIVE.get();
        if (session == null || session.incompleteReason != null) {
            return;
        }
        session.currentSourceBlockIndex = SectionVoxelSnapshot.localBlockIndex(localX, localY, localZ);
        session.currentBlockStateId = voxelTypeId;
        session.blockOwnerBound = true;
    }

    public static void clearBlockOwner() {
        Session session = ACTIVE.get();
        if (session == null) {
            return;
        }
        session.blockOwnerBound = false;
        session.currentSourceBlockIndex = SectionRenderTrace.UNKNOWN;
        session.currentBlockStateId = SectionRenderTrace.UNKNOWN;
    }

    /** Wraps Fabric's post-transform consumer without retaining a mutable quad. */
    public static Consumer<?> wrapFabricConsumer(Consumer<?> delegate) {
        Objects.requireNonNull(delegate, "delegate");
        if (!active()) {
            return delegate;
        }
        return quadView -> {
            recordFabricQuad(quadView);
            acceptUnchecked(delegate, quadView);
        };
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void acceptUnchecked(Consumer delegate, Object value) {
        delegate.accept(value);
    }

    /** Called by the wrapped Fabric consumer at its final post-transform boundary. */
    public static void recordFabricQuad(Object quadView) {
        Session session = ACTIVE.get();
        if (session == null || session.incompleteReason != null) {
            return;
        }
        if (!session.blockOwnerBound) {
            session.fail("fabricOwnerMissing");
            return;
        }
        try {
            FabricQuadAccess access = FABRIC_QUAD_ACCESS.get(quadView.getClass());
            ChunkSectionLayer layer = Objects.requireNonNull(
                    (ChunkSectionLayer) access.chunkLayer.invoke(quadView), "Fabric quad layer"
            );
            net.minecraft.core.Direction lightFace =
                    (net.minecraft.core.Direction) access.lightFace.invoke(quadView);
            int faceDirection = faceDirection(lightFace.getStepX(), lightFace.getStepY(), lightFace.getStepZ());
            int[] positions = new int[12];
            int[] atlasUv = new int[8];
            int[] rawColors = new int[4];
            int[] canonicalColors = new int[4];
            int[] lightmaps = new int[4];
            for (int vertex = 0; vertex < 4; vertex++) {
                positions[vertex * 3] = fixed(invokeFloat(access.x, quadView, vertex));
                positions[vertex * 3 + 1] = fixed(invokeFloat(access.y, quadView, vertex));
                positions[vertex * 3 + 2] = fixed(invokeFloat(access.z, quadView, vertex));
                atlasUv[vertex * 2] = uv16(invokeFloat(access.u, quadView, vertex));
                atlasUv[vertex * 2 + 1] = uv16(invokeFloat(access.v, quadView, vertex));
                int argb = (int) access.color.invoke(quadView, vertex);
                canonicalColors[vertex] = argb;
                rawColors[vertex] = argbToAbgr(argb);
                lightmaps[vertex] = (int) access.lightmap.invoke(quadView, vertex);
            }
            int normal = SectionTraceNormal.fromFixedPositions(positions);
            int tintIndex = access.tintIndex == null
                    ? SectionRenderTrace.UNKNOWN
                    : (int) access.tintIndex.invoke(quadView);
            SectionRenderTrace.Quad raw = new SectionRenderTrace.Quad(
                    layer.ordinal(),
                    session.currentBlockStateId,
                    SectionRenderTrace.UNKNOWN,
                    SectionRenderTrace.UNKNOWN,
                    positions,
                    normal,
                    atlasUv,
                    rawColors,
                    lightmaps,
                    session.currentSourceBlockIndex,
                    faceDirection,
                    tintIndex, SectionTraceSemantics.unknownValues(4), SectionRenderTrace.UNKNOWN, 0,
                    SectionRenderTrace.UNKNOWN, SectionRenderTrace.UNKNOWN, SectionRenderTrace.UNKNOWN,
                    SectionTraceSemantics.unknownValues(4)
            );
            SectionRenderTrace.Quad canonical = new SectionRenderTrace.Quad(
                    layer.ordinal(),
                    session.currentBlockStateId,
                    SectionRenderTrace.UNKNOWN,
                    SectionRenderTrace.UNKNOWN,
                    positions,
                    normal,
                    atlasUv,
                    canonicalColors,
                    lightmaps,
                    session.currentSourceBlockIndex,
                    faceDirection,
                    tintIndex, SectionTraceSemantics.unknownValues(4), SectionRenderTrace.UNKNOWN, 0,
                    SectionRenderTrace.UNKNOWN, SectionRenderTrace.UNKNOWN, SectionRenderTrace.UNKNOWN,
                    SectionTraceSemantics.unknownValues(4)
            );
            session.add(new OwnedQuad(raw, canonical));
            session.fabricQuadCount++;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            session.fail("fabricQuadCapture:" + failure.getClass().getSimpleName());
        }
    }

    private static float invokeFloat(java.lang.reflect.Method method, Object target, int vertex)
            throws ReflectiveOperationException {
        return ((Number) method.invoke(target, vertex)).floatValue();
    }

    static int recordedOwnerCountForTesting() {
        Session session = ACTIVE.get();
        return session == null ? 0 : session.ownerCount;
    }

    static boolean blockOwnerBoundForTesting() {
        Session session = ACTIVE.get();
        return session != null && session.blockOwnerBound;
    }

    public static VertexConsumer wrapFluid(
            VertexConsumer delegate,
            BlockPos position,
            int voxelTypeId,
            ChunkSectionLayer layer,
            FluidModel model,
            int mediumTypeId,
            int mediumAmount,
            int fluidFlowX,
            int fluidFlowZ,
            int tintArgb
    ) {
        Session session = ACTIVE.get();
        if (session == null || session.incompleteReason != null) {
            return delegate;
        }
        int localX = position.getX() & 15;
        int localY = position.getY() & 15;
        int localZ = position.getZ() & 15;
        return new FluidVertexConsumer(
                delegate,
                session,
                SectionVoxelSnapshot.localBlockIndex(localX, localY, localZ),
                voxelTypeId,
                layer,
                model,
                mediumTypeId,
                mediumAmount,
                fluidFlowX,
                fluidFlowZ,
                tintArgb
        );
    }

    private static int faceDirection(int stepX, int stepY, int stepZ) {
        for (FaceDirection direction : FaceDirection.values()) {
            if (direction.stepX() == stepX && direction.stepY() == stepY && direction.stepZ() == stepZ) {
                return direction.ordinal();
            }
        }
        return SectionRenderTrace.UNKNOWN;
    }

    private static int fixed(float value) {
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException("non-finite section vertex");
        }
        return Math.round(value * SectionTriangleMesh.POSITION_SCALE);
    }

    private static int uv16(float value) {
        if (!Float.isFinite(value)) {
            return SectionRenderTrace.UNKNOWN;
        }
        return Math.round(Math.max(0.0F, Math.min(1.0F, value)) * 65535.0F);
    }

    private static int argbToAbgr(int argb) {
        return argb & 0xff00_ff00 | (argb & 0x00ff_0000) >>> 16 | (argb & 0x0000_00ff) << 16;
    }


    private static int[] localSpriteUv16(int[] atlasUv16, TextureAtlasSprite sprite) {
        if (sprite == null) {
            int[] unknown = new int[8];
            java.util.Arrays.fill(unknown, SectionRenderTrace.UNKNOWN);
            return unknown;
        }
        float u0 = sprite.getU0();
        float u1 = sprite.getU1();
        float v0 = sprite.getV0();
        float v1 = sprite.getV1();
        float extentU = u1 - u0;
        float extentV = v1 - v0;
        if (!(extentU > 0.0F) || !(extentV > 0.0F)) {
            throw new IllegalArgumentException("invalid sprite atlas extent");
        }
        int[] local = new int[8];
        for (int vertex = 0; vertex < 4; vertex++) {
            float atlasU = atlasUv16[vertex * 2] / 65535.0F;
            float atlasV = atlasUv16[vertex * 2 + 1] / 65535.0F;
            local[vertex * 2] = uv16((atlasU - u0) / extentU);
            local[vertex * 2 + 1] = uv16((atlasV - v0) / extentV);
        }
        return local;
    }

    private static TextureAtlasSprite resolveFluidSprite(float[] uv, FluidModel model) {
        List<TextureAtlasSprite> candidates = new ArrayList<>(3);
        candidates.add(model.stillMaterial().sprite());
        candidates.add(model.flowingMaterial().sprite());
        if (model.overlayMaterial() != null) {
            candidates.add(model.overlayMaterial().sprite());
        }
        for (TextureAtlasSprite candidate : candidates) {
            boolean contains = true;
            for (int vertex = 0; vertex < 4; vertex++) {
                contains &= uv[vertex * 2] >= candidate.getU0() - 2.0F / 65535.0F
                        && uv[vertex * 2] <= candidate.getU1() + 2.0F / 65535.0F
                        && uv[vertex * 2 + 1] >= candidate.getV0() - 2.0F / 65535.0F
                        && uv[vertex * 2 + 1] <= candidate.getV1() + 2.0F / 65535.0F;
            }
            if (contains) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("fluid quad UV does not belong to its material sprites");
    }

    private static int boundedPositiveIntProperty(String name, int defaultValue, int maximum) {
        try {
            int value = Integer.getInteger(name, defaultValue);
            return value > 0 && value <= maximum ? value : defaultValue;
        } catch (RuntimeException ignored) {
            return defaultValue;
        }
    }

    private record OwnedQuad(SectionRenderTrace.Quad raw, SectionRenderTrace.Quad canonical) {
    }

    private record QuadOwner(SectionRenderTrace.Quad quad) {
        private QuadOwner {
            quad = Objects.requireNonNull(quad, "quad");
        }
    }

    private record FabricQuadAccess(
            java.lang.reflect.Method chunkLayer,
            java.lang.reflect.Method lightFace,
            java.lang.reflect.Method x,
            java.lang.reflect.Method y,
            java.lang.reflect.Method z,
            java.lang.reflect.Method u,
            java.lang.reflect.Method v,
            java.lang.reflect.Method color,
            java.lang.reflect.Method lightmap,
            java.lang.reflect.Method tintIndex
    ) {
        private static FabricQuadAccess create(Class<?> implementationType) {
            for (Class<?> type = implementationType; type != null; type = type.getSuperclass()) {
                for (Class<?> apiType : type.getInterfaces()) {
                    FabricQuadAccess access = findPublicContract(apiType);
                    if (access != null) {
                        return access;
                    }
                }
            }
            throw new IllegalArgumentException("unsupported Fabric quad emitter: " + implementationType.getName());
        }

        private static FabricQuadAccess findPublicContract(Class<?> apiType) {
            if (java.lang.reflect.Modifier.isPublic(apiType.getModifiers())) {
                try {
                    java.lang.reflect.Method layer = apiType.getMethod("chunkLayer");
                    java.lang.reflect.Method face = apiType.getMethod("lightFace");
                    if (layer.getReturnType() == ChunkSectionLayer.class
                            && face.getReturnType() == net.minecraft.core.Direction.class) {
                        return new FabricQuadAccess(
                                layer,
                                face,
                                apiType.getMethod("x", int.class),
                                apiType.getMethod("y", int.class),
                                apiType.getMethod("z", int.class),
                                apiType.getMethod("u", int.class),
                                apiType.getMethod("v", int.class),
                                apiType.getMethod("color", int.class),
                                apiType.getMethod("lightmap", int.class),
                                optionalMethod(apiType, "tintIndex")
                        );
                    }
                } catch (NoSuchMethodException ignored) {
                    // The public parent interfaces below may own the complete quad-view contract.
                }
            }
            for (Class<?> parent : apiType.getInterfaces()) {
                FabricQuadAccess access = findPublicContract(parent);
                if (access != null) {
                    return access;
                }
            }
            return null;
        }

        private static java.lang.reflect.Method optionalMethod(Class<?> type, String name) {
            try {
                return type.getMethod(name);
            } catch (NoSuchMethodException ignored) {
                return null;
            }
        }
    }

    private static final ClassValue<FabricQuadAccess> FABRIC_QUAD_ACCESS = new ClassValue<>() {
        @Override
        protected FabricQuadAccess computeValue(Class<?> type) {
            return FabricQuadAccess.create(type);
        }
    };

    private record Completed(
            SectionKey key,
            SectionCompiler.Results results,
            SectionRenderTrace raw,
            SectionRenderTrace canonical,
            String reason
    ) {
    }

    private static final class Session {
        private final SectionKey key;
        private final List<OwnedQuad> quads = new ArrayList<>(256);
        private final List<FluidVertexConsumer> fluidConsumers = new ArrayList<>();
        private final EnumMap<ChunkSectionLayer, List<QuadOwner>> ownersByLayer =
                new EnumMap<>(ChunkSectionLayer.class);
        private int currentSourceBlockIndex = SectionRenderTrace.UNKNOWN;
        private int currentBlockStateId = SectionRenderTrace.UNKNOWN;
        private boolean blockOwnerBound;
        private int ownerCount;
        private int fabricQuadCount;
        private String incompleteReason;

        private Session(SectionKey key) {
            this.key = key;
        }

        private void add(OwnedQuad quad) {
            if (quads.size() >= MAX_QUADS) {
                fail("quadCapacity");
                return;
            }
            quads.add(quad);
            SectionRenderTrace.Quad canonical = quad.canonical;
            addOwner(new QuadOwner(canonical));
        }

        private void addOwner(QuadOwner owner) {
            if (ownerCount >= MAX_QUADS) {
                fail("quadCapacity");
                return;
            }
            ChunkSectionLayer[] layers = ChunkSectionLayer.values();
            if (owner.quad.layer() < 0 || owner.quad.layer() >= layers.length) {
                fail("ownerLayer");
                return;
            }
            ownersByLayer.computeIfAbsent(layers[owner.quad.layer()], ignored -> new ArrayList<>()).add(owner);
            ownerCount++;
        }

        private SectionRenderTrace enrichOwners(SectionRenderTrace raw) {
            if (incompleteReason != null) {
                return null;
            }
            if (ownerCount != raw.quads().size()) {
                fail("ownerCount:" + ownerCount + '/' + raw.quads().size());
                return null;
            }
            int[] offsets = new int[ChunkSectionLayer.values().length];
            List<SectionRenderTrace.Quad> enriched = new ArrayList<>(raw.quads().size());
            for (SectionRenderTrace.Quad quad : raw.quads()) {
                ChunkSectionLayer layer = ChunkSectionLayer.values()[quad.layer()];
                List<QuadOwner> layerOwners = ownersByLayer.get(layer);
                int offset = offsets[quad.layer()]++;
                if (layerOwners == null || offset >= layerOwners.size()) {
                    fail("ownerOrder:" + layer);
                    return null;
                }
                QuadOwner owner = layerOwners.get(offset);
                SectionRenderTrace.Quad semantic = owner.quad;
                enriched.add(new SectionRenderTrace.Quad(
                        quad.layer(), semantic.voxelTypeId(), quad.textureId(), quad.materialFlags(),
                        quad.positions(), quad.normalOct16(), quad.uv0(), quad.colors(), quad.lightmaps(),
                        semantic.sourceBlockIndex(), semantic.faceDirection(),
                        semantic.tintIndex(), semantic.shadeFactors(), semantic.mediumTypeId(), semantic.mediumAmount(),
                        semantic.fluidFlowX(), semantic.fluidFlowZ(), semantic.fluidOverlay(), semantic.fluidHeights()
                ));
            }
            for (ChunkSectionLayer layer : ChunkSectionLayer.values()) {
                List<QuadOwner> owners = ownersByLayer.get(layer);
                if (owners != null && offsets[layer.ordinal()] != owners.size()) {
                    fail("ownerTail:" + layer);
                    return null;
                }
            }
            return new SectionRenderTrace(
                    SectionRenderTrace.FORMAT_VERSION,
                    SectionRenderTrace.Source.VANILLA_COMPILED,
                    raw.key(),
                    raw.contentRevision(),
                    enriched
            );
        }

        private void track(FluidVertexConsumer consumer) {
            fluidConsumers.add(consumer);
        }

        private void finishFluidQuads() {
            if (incompleteReason != null) {
                return;
            }
            for (FluidVertexConsumer consumer : fluidConsumers) {
                if (consumer.vertexCount != 0) {
                    fail("partialFluidQuad");
                    return;
                }
            }
        }

        private void fail(String reason) {
            if (incompleteReason == null) {
                incompleteReason = reason;
            }
        }
    }

    private static final class FluidVertexConsumer implements VertexConsumer {
        private final VertexConsumer delegate;
        private final Session session;
        private final int sourceBlockIndex;
        private final int voxelTypeId;
        private final ChunkSectionLayer layer;
        private final FluidModel model;
        private final int mediumTypeId;
        private final int mediumAmount;
        private final int fluidFlowX;
        private final int fluidFlowZ;
        private final int tintArgb;
        private final float[] positions = new float[12];
        private final float[] uv = new float[8];
        private final int[] colors = new int[4];
        private final int[] lightmaps = new int[4];
        private int vertexCount;

        private FluidVertexConsumer(
                VertexConsumer delegate,
                Session session,
                int sourceBlockIndex,
                int voxelTypeId,
                ChunkSectionLayer layer,
                FluidModel model,
                int mediumTypeId,
                int mediumAmount,
                int fluidFlowX,
                int fluidFlowZ,
                int tintArgb
        ) {
            this.delegate = Objects.requireNonNull(delegate, "delegate");
            this.session = session;
            this.sourceBlockIndex = sourceBlockIndex;
            this.voxelTypeId = voxelTypeId;
            this.layer = Objects.requireNonNull(layer, "layer");
            this.model = Objects.requireNonNull(model, "model");
            this.mediumTypeId = mediumTypeId;
            this.mediumAmount = mediumAmount;
            this.fluidFlowX = fluidFlowX;
            this.fluidFlowZ = fluidFlowZ;
            this.tintArgb = tintArgb;
            session.track(this);
        }

        @Override
        public void addVertex(
                float x,
                float y,
                float z,
                int color,
                float u,
                float v,
                int overlayCoords,
                int lightCoords,
                float nx,
                float ny,
                float nz
        ) {
            delegate.addVertex(x, y, z, color, u, v, overlayCoords, lightCoords, nx, ny, nz);
            if (session.incompleteReason != null) {
                return;
            }
            int offset = vertexCount * 3;
            positions[offset] = x;
            positions[offset + 1] = y;
            positions[offset + 2] = z;
            uv[vertexCount * 2] = u;
            uv[vertexCount * 2 + 1] = v;
            colors[vertexCount] = color;
            lightmaps[vertexCount] = lightCoords;
            vertexCount++;
            if (vertexCount == 4) {
                emitQuad();
                vertexCount = 0;
            }
        }

        private void emitQuad() {
            try {
                int[] fixedPositions = new int[12];
                int[] atlasUv = new int[8];
                int[] rawColors = new int[4];
                for (int index = 0; index < 12; index++) {
                    fixedPositions[index] = fixed(positions[index]);
                }
                for (int vertex = 0; vertex < 4; vertex++) {
                    atlasUv[vertex * 2] = uv16(uv[vertex * 2]);
                    atlasUv[vertex * 2 + 1] = uv16(uv[vertex * 2 + 1]);
                    rawColors[vertex] = argbToAbgr(colors[vertex]);
                }
                TextureAtlasSprite sprite = resolveFluidSprite(uv, model);
                int textureId = VanillaMaterialExtractor.registerDynamicTexture(sprite).textureId();
                int normal = SectionTraceNormal.fromFixedPositions(fixedPositions);
                int[] heights = SectionTraceSemantics.fluidHeights(fixedPositions, sourceBlockIndex);
                int overlay = model.overlayMaterial() != null
                        && sprite == model.overlayMaterial().sprite() ? 1 : 0;
                int[] shadeFactors = SectionTraceSemantics.exactShadeFactors(colors, tintArgb);
                SectionRenderTrace.Quad raw = new SectionRenderTrace.Quad(
                        layer.ordinal(), voxelTypeId, SectionRenderTrace.UNKNOWN, SectionRenderTrace.UNKNOWN,
                        fixedPositions, normal, atlasUv, rawColors, lightmaps,
                        sourceBlockIndex, SectionRenderTrace.UNKNOWN,
                        SectionRenderTrace.UNKNOWN, shadeFactors, mediumTypeId, mediumAmount,
                        fluidFlowX, fluidFlowZ, overlay, heights
                );
                SectionRenderTrace.Quad canonical = new SectionRenderTrace.Quad(
                        layer.ordinal(), voxelTypeId, textureId, SectionRenderTrace.UNKNOWN,
                        fixedPositions, normal, localSpriteUv16(atlasUv, sprite), colors, lightmaps,
                        sourceBlockIndex, SectionRenderTrace.UNKNOWN,
                        SectionRenderTrace.UNKNOWN, shadeFactors, mediumTypeId, mediumAmount,
                        fluidFlowX, fluidFlowZ, overlay, heights
                );
                session.add(new OwnedQuad(raw, canonical));
            } catch (RuntimeException failure) {
                session.fail("fluidCapture:" + failure.getClass().getSimpleName());
            }
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            session.fail("componentFluidVertexApi");
            return delegate.addVertex(x, y, z);
        }

        @Override public VertexConsumer setColor(int r, int g, int b, int a) { return delegate.setColor(r, g, b, a); }
        @Override public VertexConsumer setColor(int color) { return delegate.setColor(color); }
        @Override public VertexConsumer setUv(float u, float v) { return delegate.setUv(u, v); }
        @Override public VertexConsumer setUv1(int u, int v) { return delegate.setUv1(u, v); }
        @Override public VertexConsumer setUv2(int u, int v) { return delegate.setUv2(u, v); }
        @Override public VertexConsumer setNormal(float x, float y, float z) { return delegate.setNormal(x, y, z); }
        @Override public VertexConsumer setLineWidth(float width) { return delegate.setLineWidth(width); }
    }
}

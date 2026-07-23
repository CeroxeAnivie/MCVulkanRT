package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.PoseStack;
import it.unimi.dsi.fastutil.ints.IntList;
import net.minecraft.client.renderer.entity.state.ItemEntityRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import top.ceroxe.mcvulkanrt.mixin.accessor.ItemStackLayerRenderStateAccessor;
import top.ceroxe.mcvulkanrt.mixin.accessor.ItemStackRenderStateAccessor;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAsset;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAssetIdAllocator;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtBlendMode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Captures vanilla item quads as shared local-space RT geometry and reproduces
 * ItemEntityRenderer's frame-local transforms as TLAS instances.
 */
public final class VanillaItemRenderStateAdapter {
    private static final float ITEM_MIN_HOVER_HEIGHT = 0.0625F;
    private static final float ITEM_BUNDLE_OFFSET_SCALE = 0.15F;
    private static final float FLAT_ITEM_DEPTH_THRESHOLD = 0.0625F;
    private static final int MAX_CACHED_ASSETS = 2048;
    private static final Object CACHE_LOCK = new Object();
    private static final LinkedHashMap<GeometryKey, CachedGeometry> ASSET_CACHE =
            new LinkedHashMap<>(256, 0.75F, true);

    private VanillaItemRenderStateAdapter() {
    }

    public static List<DynamicRenderScene.DynamicPrimitive> primitives(
            long entityId,
            ItemEntityRenderState state
    ) {
        if (entityId < 0L || entityId > 0xFFFF_FFFFL) {
            throw new IllegalArgumentException("entityId must be an unsigned 32-bit value");
        }
        Objects.requireNonNull(state, "state");
        if (state.isInvisible || state.item.isEmpty()) {
            return List.of();
        }

        CapturedItem captured = capture(state.item);
        if (captured == null) {
            return List.of();
        }
        return createDroppedItemInstances(
                entityId,
                state,
                captured.asset(),
                captured.faceMaterials(),
                state.item.getModelBoundingBox()
        );
    }

    static List<DynamicRenderScene.DynamicPrimitive> createDroppedItemInstances(
            long entityId,
            ItemEntityRenderState state,
            DynamicMeshAsset asset,
            List<DynamicMeshInstance.FaceMaterial> faceMaterials,
            AABB modelBounds
    ) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(asset, "asset");
        faceMaterials = List.copyOf(Objects.requireNonNull(faceMaterials, "faceMaterials"));
        Objects.requireNonNull(modelBounds, "modelBounds");
        int amount = Math.max(0, Math.min(5, state.count));
        if (amount == 0) {
            return List.of();
        }

        Matrix4f baseTransform = new Matrix4f().translation(
                finiteFloat(state.x, "item x"),
                finiteFloat(state.y, "item y"),
                finiteFloat(state.z, "item z")
        );
        float minimumOffsetY = -(float) modelBounds.minY + ITEM_MIN_HOVER_HEIGHT;
        float bob = Mth.sin(state.ageInTicks / 10.0F + state.bobOffset) * 0.1F + 0.1F;
        baseTransform.translate(0.0F, bob + minimumOffsetY, 0.0F);
        baseTransform.rotateY(ItemEntity.getSpin(state.ageInTicks, state.bobOffset));

        ArrayList<Matrix4f> transforms = new ArrayList<>(amount);
        RandomSource random = RandomSource.create(state.seed);
        float modelDepth = (float) modelBounds.getZsize();
        if (modelDepth > FLAT_ITEM_DEPTH_THRESHOLD) {
            transforms.add(new Matrix4f(baseTransform));
            for (int copy = 1; copy < amount; copy++) {
                float offsetX = signedOffset(random, ITEM_BUNDLE_OFFSET_SCALE);
                float offsetY = signedOffset(random, ITEM_BUNDLE_OFFSET_SCALE);
                float offsetZ = signedOffset(random, ITEM_BUNDLE_OFFSET_SCALE);
                transforms.add(new Matrix4f(baseTransform).translate(offsetX, offsetY, offsetZ));
            }
        } else {
            float offsetZ = modelDepth * 1.5F;
            Matrix4f stackedTransform = new Matrix4f(baseTransform)
                    .translate(0.0F, 0.0F, -(offsetZ * (amount - 1) / 2.0F));
            transforms.add(new Matrix4f(stackedTransform));
            for (int copy = 1; copy < amount; copy++) {
                stackedTransform.translate(0.0F, 0.0F, offsetZ);
                float offsetX = signedOffset(random, ITEM_BUNDLE_OFFSET_SCALE * 0.5F);
                float offsetY = signedOffset(random, ITEM_BUNDLE_OFFSET_SCALE * 0.5F);
                transforms.add(new Matrix4f(stackedTransform).translate(offsetX, offsetY, 0.0F));
            }
        }

        Bounds bounds = Bounds.from(asset.vertexPositions());
        ArrayList<DynamicRenderScene.DynamicPrimitive> primitives = new ArrayList<>(amount);
        for (int copy = 0; copy < transforms.size(); copy++) {
            DynamicMeshInstance.AffineTransform transform = affine(transforms.get(copy));
            DynamicMeshInstance meshInstance = new DynamicMeshInstance(asset, transform, faceMaterials);
            primitives.add(new DynamicRenderScene.DynamicPrimitive(
                    droppedItemPrimitiveId(entityId, copy),
                    DynamicRenderScene.PrimitiveKind.DROPPED_ITEM,
                    DynamicRenderScene.PrimitiveGeometryKind.MODEL,
                    transform.translateX(),
                    transform.translateY(),
                    transform.translateZ(),
                    0.0F,
                    0.0F,
                    0.0F,
                    bounds.radiusX(),
                    bounds.radiusY(),
                    bounds.radiusZ(),
                    0,
                    0,
                    state.lightCoords,
                    true,
                    "dropped-item-" + copy,
                    meshInstance
            ));
        }
        return List.copyOf(primitives);
    }

    static long droppedItemPrimitiveId(long entityId, int copyIndex) {
        if (entityId < 0L || entityId > 0xFFFF_FFFFL) {
            throw new IllegalArgumentException("entityId must be an unsigned 32-bit value");
        }
        if (copyIndex < 0 || copyIndex >= 256) {
            throw new IllegalArgumentException("item copy index must be in [0, 255]");
        }
        return 0x0200_0000_0000_0000L | (entityId << 8) | copyIndex;
    }

    /**
     * Captures the raw quad submission path used by shelves, block entities,
     * and feature renderers. Geometry stays cacheable in model space while the
     * submit pose remains an RT instance transform.
     */
    static SubmittedQuadCapture captureSubmittedQuads(
            ItemDisplayContext displayContext,
            PoseStack poseStack,
            int[] tintLayers,
            List<BakedQuad> quads,
            ItemStackRenderState.FoilType foilType
    ) {
        Objects.requireNonNull(displayContext, "displayContext");
        Objects.requireNonNull(poseStack, "poseStack");
        List<BakedQuad> capturedQuads = List.copyOf(Objects.requireNonNull(quads, "quads"));
        if (capturedQuads.isEmpty()) {
            return null;
        }
        int[] capturedTints = tintLayers == null ? new int[0] : Arrays.copyOf(tintLayers, tintLayers.length);
        int tintSlots = requiredTintSlots(capturedQuads, capturedTints.length);
        LayerCapture layer = new LayerCapture(
                new Matrix4f(),
                capturedQuads,
                0,
                tintSlots,
                capturedTints,
                (byte) Objects.requireNonNull(foilType, "foilType").ordinal()
        );
        GeometryKey key = GeometryKey.from(displayContext.ordinal(), List.of(layer));
        CachedGeometry geometry;
        synchronized (CACHE_LOCK) {
            geometry = ASSET_CACHE.get(key);
            if (geometry == null) {
                geometry = buildGeometry(List.of(layer));
                ASSET_CACHE.put(key, geometry);
                trimCacheLocked();
            }
        }
        ArrayList<DynamicMeshInstance.FaceMaterial> faceMaterials = new ArrayList<>(geometry.templates().size());
        for (FaceMaterialTemplate template : geometry.templates()) {
            int tint = template.tinted() && template.tintSlot() < capturedTints.length
                    ? argbToRgba8(capturedTints[template.tintSlot()])
                    : 0xFFFF_FFFF;
            faceMaterials.add(new DynamicMeshInstance.FaceMaterial(
                    template.textureId(),
                    template.uv0(),
                    template.uv1(),
                    template.uv2(),
                    template.uv3(),
                    tint,
                    template.tinted(),
                    itemAlphaCutout(template),
                    blendMode(template.translucent()),
                    template.lightEmission(),
                    Byte.toUnsignedInt(layer.foilMode()),
                    0,
                    false,
                    false,
                    DynamicMeshInstance.FaceMaterial.NO_OVERLAY_COORDS
            ));
        }
        return new SubmittedQuadCapture(
                geometry.asset(),
                affine(new Matrix4f(poseStack.last().pose())),
                faceMaterials
        );
    }

    private static CapturedItem capture(ItemStackRenderState state) {
        ItemStackRenderStateAccessor stateAccessor = (ItemStackRenderStateAccessor) state;
        int layerCount = stateAccessor.mcvulkanrt$activeLayerCount();
        ItemStackRenderState.LayerRenderState[] layers = stateAccessor.mcvulkanrt$layers();
        if (layerCount <= 0 || layerCount > layers.length) {
            return null;
        }

        ArrayList<LayerCapture> captures = new ArrayList<>(layerCount);
        int totalTintSlots = 0;
        for (int layerIndex = 0; layerIndex < layerCount; layerIndex++) {
            ItemStackRenderState.LayerRenderState layer = Objects.requireNonNull(layers[layerIndex], "item layer");
            ItemStackLayerRenderStateAccessor accessor = (ItemStackLayerRenderStateAccessor) layer;
            if (accessor.mcvulkanrt$specialRenderer() != null || accessor.mcvulkanrt$quads().isEmpty()) {
                return null;
            }
            PoseStack.Pose pose = new PoseStack.Pose();
            accessor.mcvulkanrt$applyTransform(pose);
            Matrix4f transform = new Matrix4f(pose.pose());
            List<BakedQuad> quads = List.copyOf(accessor.mcvulkanrt$quads());
            IntList tintList = accessor.mcvulkanrt$tintLayers();
            int tintSlots = requiredTintSlots(quads, tintList == null ? 0 : tintList.size());
            captures.add(new LayerCapture(
                    transform,
                    quads,
                    totalTintSlots,
                    tintSlots,
                    tintList == null ? new int[0] : tintList.toIntArray(),
                    (byte) accessor.mcvulkanrt$foilType().ordinal()
            ));
            totalTintSlots = Math.addExact(totalTintSlots, tintSlots);
        }

        GeometryKey key = GeometryKey.from(stateAccessor.mcvulkanrt$displayContext().ordinal(), captures);
        CachedGeometry geometry;
        synchronized (CACHE_LOCK) {
            geometry = ASSET_CACHE.get(key);
            if (geometry == null) {
                geometry = buildGeometry(captures);
                ASSET_CACHE.put(key, geometry);
                trimCacheLocked();
            }
        }

        int[] tints = new int[totalTintSlots];
        Arrays.fill(tints, 0xFFFF_FFFF);
        byte[] foilModes = new byte[layerCount];
        for (int layerIndex = 0; layerIndex < captures.size(); layerIndex++) {
            LayerCapture layer = captures.get(layerIndex);
            foilModes[layerIndex] = layer.foilMode();
            for (int tint = 0; tint < layer.tintValues().length && tint < layer.tintSlots(); tint++) {
                tints[layer.tintBase() + tint] = argbToRgba8(layer.tintValues()[tint]);
            }
        }
        ArrayList<DynamicMeshInstance.FaceMaterial> faceMaterials = new ArrayList<>(geometry.templates().size());
        for (FaceMaterialTemplate template : geometry.templates()) {
            int tint = template.tinted() ? tints[template.tintSlot()] : 0xFFFF_FFFF;
            faceMaterials.add(new DynamicMeshInstance.FaceMaterial(
                    template.textureId(),
                    template.uv0(),
                    template.uv1(),
                    template.uv2(),
                    template.uv3(),
                    tint,
                    template.tinted(),
                    itemAlphaCutout(template),
                    blendMode(template.translucent()),
                    template.lightEmission(),
                    Byte.toUnsignedInt(foilModes[template.materialLayer()]),
                    0,
                    false,
                    false,
                    DynamicMeshInstance.FaceMaterial.NO_OVERLAY_COORDS
            ));
        }
        return new CapturedItem(geometry.asset(), faceMaterials);
    }

    private static CachedGeometry buildGeometry(List<LayerCapture> layers) {
        ArrayList<Float> positions = new ArrayList<>();
        ArrayList<Integer> indices = new ArrayList<>();
        ArrayList<DynamicMeshAsset.Face> faces = new ArrayList<>();
        ArrayList<FaceMaterialTemplate> templates = new ArrayList<>();
        Vector3f transformed = new Vector3f();
        for (int layerIndex = 0; layerIndex < layers.size(); layerIndex++) {
            LayerCapture layer = layers.get(layerIndex);
            for (BakedQuad quad : layer.quads()) {
                int vertexBase = positions.size() / 3;
                float[] quadPositions = VanillaMaterialExtractor.dynamicMeshQuadPositions(quad);
                for (int vertex = 0; vertex < 4; vertex++) {
                    int offset = vertex * 3;
                    transformed.set(
                            quadPositions[offset],
                            quadPositions[offset + 1],
                            quadPositions[offset + 2]
                    ).mulPosition(layer.transform());
                    positions.add(transformed.x());
                    positions.add(transformed.y());
                    positions.add(transformed.z());
                }
                indices.add(vertexBase);
                indices.add(vertexBase + 1);
                indices.add(vertexBase + 2);
                indices.add(vertexBase);
                indices.add(vertexBase + 2);
                indices.add(vertexBase + 3);
                VanillaMaterialExtractor.DynamicMeshFaceData face = VanillaMaterialExtractor.dynamicMeshFaceData(quad);
                int tintSlot = face.tinted() ? layer.tintBase() + quad.materialInfo().tintIndex() : -1;
                faces.add(new DynamicMeshAsset.Face(face.directionOrdinal(), face.shade()));
                templates.add(new FaceMaterialTemplate(
                        face.textureId(),
                        face.uv0(),
                        face.uv1(),
                        face.uv2(),
                        face.uv3(),
                        face.tinted(),
                        tintSlot,
                        layerIndex,
                        face.alphaCutout(),
                        face.translucent(),
                        face.lightEmission()
                ));
            }
        }
        DynamicMeshAsset asset = new DynamicMeshAsset(
                DynamicMeshAssetIdAllocator.next(DynamicMeshAssetIdAllocator.Domain.ITEM),
                1L,
                toFloatArray(positions),
                toIntArray(indices),
                faces
        );
        return new CachedGeometry(asset, templates);
    }

    private static int requiredTintSlots(List<BakedQuad> quads, int suppliedTintSlots) {
        int required = suppliedTintSlots;
        for (BakedQuad quad : quads) {
            if (quad.materialInfo().isTinted()) {
                required = Math.max(required, quad.materialInfo().tintIndex() + 1);
            }
        }
        return required;
    }

    private static RtBlendMode blendMode(boolean translucent) {
        return translucent
                ? RtBlendMode.TRANSLUCENT
                : RtBlendMode.OPAQUE;
    }

    /**
     * Item submissions do not use the chunk-section render layer as their
     * alpha-test authority. Vanilla routes both ITEM_CUTOUT and ITEM_TRANSLUCENT
     * through an ALPHA_CUTOUT shader define, so a transparent item sprite must
     * reject its transparent texels even when its baked quad reports SOLID.
     *
     * <p>Using the texture region, rather than the texture-wide flag, preserves
     * opaque faces that share an atlas texture with a transparent sprite.</p>
     */
    private static boolean itemAlphaCutout(FaceMaterialTemplate template) {
        return itemAlphaCutout(
                template.alphaCutout(),
                VanillaMaterialExtractor.textureRegionHasAlphaCutoutTexels(
                        template.textureId(),
                        template.uv0(),
                        template.uv1(),
                        template.uv2(),
                        template.uv3()
                )
        );
    }

    static boolean itemAlphaCutout(boolean sourceAlphaCutout, boolean regionHasTransparentTexels) {
        return sourceAlphaCutout || regionHasTransparentTexels;
    }

    private static float signedOffset(RandomSource random, float scale) {
        return (random.nextFloat() * 2.0F - 1.0F) * scale;
    }

    private static DynamicMeshInstance.AffineTransform affine(Matrix4f matrix) {
        return new DynamicMeshInstance.AffineTransform(
                matrix.m00(), matrix.m10(), matrix.m20(), matrix.m30(),
                matrix.m01(), matrix.m11(), matrix.m21(), matrix.m31(),
                matrix.m02(), matrix.m12(), matrix.m22(), matrix.m32()
        );
    }

    private static float finiteFloat(double value, String name) {
        if (!Double.isFinite(value) || value < -Float.MAX_VALUE || value > Float.MAX_VALUE) {
            throw new IllegalArgumentException(name + " must be finite float compatible");
        }
        return (float) value;
    }

    private static int argbToRgba8(int argb) {
        int alpha = (argb >>> 24) & 0xFF;
        int red = (argb >>> 16) & 0xFF;
        int green = (argb >>> 8) & 0xFF;
        int blue = argb & 0xFF;
        return red | (green << 8) | (blue << 16) | (alpha << 24);
    }

    private static float[] toFloatArray(List<Float> values) {
        float[] result = new float[values.size()];
        for (int index = 0; index < values.size(); index++) {
            result[index] = values.get(index);
        }
        return result;
    }

    private static int[] toIntArray(List<Integer> values) {
        int[] result = new int[values.size()];
        for (int index = 0; index < values.size(); index++) {
            result[index] = values.get(index);
        }
        return result;
    }

    private static void trimCacheLocked() {
        while (ASSET_CACHE.size() > MAX_CACHED_ASSETS) {
            GeometryKey eldest = ASSET_CACHE.keySet().iterator().next();
            ASSET_CACHE.remove(eldest);
        }
    }

    private record CapturedItem(
            DynamicMeshAsset asset,
            List<DynamicMeshInstance.FaceMaterial> faceMaterials
    ) {
        private CapturedItem {
            asset = Objects.requireNonNull(asset, "asset");
            faceMaterials = List.copyOf(Objects.requireNonNull(faceMaterials, "faceMaterials"));
            if (faceMaterials.size() != asset.faceCount()) {
                throw new IllegalArgumentException("item face materials must match asset faces");
            }
        }
    }

    record SubmittedQuadCapture(
            DynamicMeshAsset asset,
            DynamicMeshInstance.AffineTransform transform,
            List<DynamicMeshInstance.FaceMaterial> faceMaterials
    ) {
        SubmittedQuadCapture {
            asset = Objects.requireNonNull(asset, "asset");
            transform = Objects.requireNonNull(transform, "transform");
            faceMaterials = List.copyOf(Objects.requireNonNull(faceMaterials, "faceMaterials"));
            if (faceMaterials.size() != asset.faceCount()) {
                throw new IllegalArgumentException("submitted item face materials must match asset faces");
            }
        }
    }

    private record CachedGeometry(
            DynamicMeshAsset asset,
            List<FaceMaterialTemplate> templates
    ) {
        private CachedGeometry {
            asset = Objects.requireNonNull(asset, "asset");
            templates = List.copyOf(Objects.requireNonNull(templates, "templates"));
            if (templates.size() != asset.faceCount()) {
                throw new IllegalArgumentException("item material templates must match asset faces");
            }
        }
    }

    private record FaceMaterialTemplate(
            int textureId,
            int uv0,
            int uv1,
            int uv2,
            int uv3,
            boolean tinted,
            int tintSlot,
            int materialLayer,
            boolean alphaCutout,
            boolean translucent,
            int lightEmission
    ) {
        private FaceMaterialTemplate {
            if (textureId < 0 || materialLayer < 0) {
                throw new IllegalArgumentException("item material template references must not be negative");
            }
            if (tinted != (tintSlot >= 0)) {
                throw new IllegalArgumentException("item tint slot presence must match tinted state");
            }
            if (lightEmission < 0 || lightEmission > 15) {
                throw new IllegalArgumentException("item light emission must be in [0, 15]");
            }
        }
    }

    private record LayerCapture(
            Matrix4f transform,
            List<BakedQuad> quads,
            int tintBase,
            int tintSlots,
            int[] tintValues,
            byte foilMode
    ) {
        private LayerCapture {
            transform = new Matrix4f(Objects.requireNonNull(transform, "transform"));
            quads = List.copyOf(Objects.requireNonNull(quads, "quads"));
            tintValues = Arrays.copyOf(Objects.requireNonNull(tintValues, "tintValues"), tintValues.length);
            if (tintBase < 0 || tintSlots < 0) {
                throw new IllegalArgumentException("item tint ranges must not be negative");
            }
        }

        @Override
        public Matrix4f transform() {
            return new Matrix4f(transform);
        }

        @Override
        public int[] tintValues() {
            return Arrays.copyOf(tintValues, tintValues.length);
        }
    }

    private static final class GeometryKey {
        private final int displayContext;
        private final List<LayerGeometryKey> layers;
        private final int hashCode;

        private GeometryKey(int displayContext, List<LayerGeometryKey> layers) {
            this.displayContext = displayContext;
            this.layers = List.copyOf(layers);
            this.hashCode = 31 * displayContext + this.layers.hashCode();
        }

        private static GeometryKey from(int displayContext, List<LayerCapture> captures) {
            ArrayList<LayerGeometryKey> layers = new ArrayList<>(captures.size());
            for (LayerCapture capture : captures) {
                layers.add(new LayerGeometryKey(capture.transform(), capture.quads(), capture.tintSlots()));
            }
            return new GeometryKey(displayContext, layers);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof GeometryKey that
                    && displayContext == that.displayContext
                    && layers.equals(that.layers);
        }

        @Override
        public int hashCode() {
            return hashCode;
        }
    }

    private static final class LayerGeometryKey {
        private final int[] transformBits;
        private final List<BakedQuad> quads;
        private final int tintSlots;
        private final int hashCode;

        private LayerGeometryKey(Matrix4f transform, List<BakedQuad> quads, int tintSlots) {
            this.transformBits = matrixBits(transform);
            this.quads = List.copyOf(quads);
            this.tintSlots = tintSlots;
            int hash = Arrays.hashCode(transformBits);
            hash = 31 * hash + tintSlots;
            for (BakedQuad quad : this.quads) {
                hash = 31 * hash + System.identityHashCode(quad);
            }
            this.hashCode = hash;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof LayerGeometryKey that)
                    || tintSlots != that.tintSlots
                    || !Arrays.equals(transformBits, that.transformBits)
                    || quads.size() != that.quads.size()) {
                return false;
            }
            for (int index = 0; index < quads.size(); index++) {
                if (quads.get(index) != that.quads.get(index)) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public int hashCode() {
            return hashCode;
        }

        private static int[] matrixBits(Matrix4f matrix) {
            int[] bits = new int[16];
            bits[0] = Float.floatToRawIntBits(matrix.m00());
            bits[1] = Float.floatToRawIntBits(matrix.m01());
            bits[2] = Float.floatToRawIntBits(matrix.m02());
            bits[3] = Float.floatToRawIntBits(matrix.m03());
            bits[4] = Float.floatToRawIntBits(matrix.m10());
            bits[5] = Float.floatToRawIntBits(matrix.m11());
            bits[6] = Float.floatToRawIntBits(matrix.m12());
            bits[7] = Float.floatToRawIntBits(matrix.m13());
            bits[8] = Float.floatToRawIntBits(matrix.m20());
            bits[9] = Float.floatToRawIntBits(matrix.m21());
            bits[10] = Float.floatToRawIntBits(matrix.m22());
            bits[11] = Float.floatToRawIntBits(matrix.m23());
            bits[12] = Float.floatToRawIntBits(matrix.m30());
            bits[13] = Float.floatToRawIntBits(matrix.m31());
            bits[14] = Float.floatToRawIntBits(matrix.m32());
            bits[15] = Float.floatToRawIntBits(matrix.m33());
            return bits;
        }
    }

    private record Bounds(float radiusX, float radiusY, float radiusZ) {
        private static Bounds from(float[] positions) {
            float minX = Float.POSITIVE_INFINITY;
            float minY = Float.POSITIVE_INFINITY;
            float minZ = Float.POSITIVE_INFINITY;
            float maxX = Float.NEGATIVE_INFINITY;
            float maxY = Float.NEGATIVE_INFINITY;
            float maxZ = Float.NEGATIVE_INFINITY;
            for (int offset = 0; offset < positions.length; offset += 3) {
                minX = Math.min(minX, positions[offset]);
                minY = Math.min(minY, positions[offset + 1]);
                minZ = Math.min(minZ, positions[offset + 2]);
                maxX = Math.max(maxX, positions[offset]);
                maxY = Math.max(maxY, positions[offset + 1]);
                maxZ = Math.max(maxZ, positions[offset + 2]);
            }
            return new Bounds(
                    Math.max(0.025F, (maxX - minX) * 0.5F),
                    Math.max(0.025F, (maxY - minY) * 0.5F),
                    Math.max(0.025F, (maxZ - minZ) * 0.5F)
            );
        }
    }
}

package top.ceroxe.mcvulkanrt.integration.api;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import top.ceroxe.mcvulkanrt.integration.capture.RtResolvedTexture;
import top.ceroxe.mcvulkanrt.integration.capture.RtVertexLayout;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicInstance;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicMaterial;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicSceneSnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicTexture;
import top.ceroxe.mcvulkanrt.integration.scene.RtPersistentMesh;
import top.ceroxe.mcvulkanrt.integration.scene.RtPersistentSceneSnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneInstance;
import top.ceroxe.rt.renderer.api.AffineTransform;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.SceneInstance;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import top.ceroxe.rt.renderer.api.TextureAsset;

/**
 * Lossless G4 translation from the backend-neutral capture-first scene to RTRendererAPI.
 *
 * <p>Each cache entry is keyed by the source identity and generation fingerprint. Interleaved
 * Minecraft vertex bytes are decoded only when a mesh generation changes; the public API then
 * retains translator-owned immutable direct attribute buffers without another copy.</p>
 */
public final class RtRendererApiSceneTranslator {
    private static final int MAX_MESHES = 16_384;
    private static final int MAX_INSTANCES = 16_384;
    private static final int MAX_MATERIALS = 64;

    private Map<Long, MeshEntry> meshes = Map.of();
    private Map<Long, MaterialEntry> materials = Map.of();
    private Map<Long, InstanceEntry> instances = Map.of();
    private TextureEntry texture;
    private long lastPersistentSceneRevision = -1L;
    private long lastApiRevision = -1L;
    private boolean resetPending;

    /**
     * Starts a new source-world epoch without regressing the Provider revision clock.
     *
     * <p>The next successful transaction carries {@code resetScene()} and the complete new world.
     * Keeping the API revision monotonic is mandatory because the Provider can still have accepted
     * the previous world's last transaction. The reset flag is committed only after translation
     * succeeds, so malformed first input cannot silently consume the world-reset obligation.</p>
     */
    public synchronized void reset() {
        meshes = Map.of();
        materials = Map.of();
        instances = Map.of();
        texture = null;
        lastPersistentSceneRevision = -1L;
        resetPending = lastApiRevision >= 0L;
    }

    public synchronized RtApiSceneTranslation translate(
            RtPersistentSceneSnapshot persistent,
            RtDynamicSceneSnapshot dynamic,
            RtResolvedTexture resolvedTexture
    ) {
        RtApiSceneFailureCode structural = structuralFailure(persistent, dynamic, resolvedTexture);
        if (structural != RtApiSceneFailureCode.NONE) {
            return RtApiSceneTranslation.blocked(structural, structuralDetail(structural));
        }
        if (persistent.sceneRevision() < lastPersistentSceneRevision) {
            return RtApiSceneTranslation.blocked(
                    RtApiSceneFailureCode.SNAPSHOT_REVISION_CONFLICT,
                    "persistent scene revision regressed");
        }

        try {
            Map<Long, MeshEntry> stagedMeshes = new LinkedHashMap<>(meshes);
            Map<Long, MaterialEntry> stagedMaterials = new LinkedHashMap<>(materials);
            Map<Long, InstanceEntry> stagedInstances = new LinkedHashMap<>(instances);
            ApiIdAllocator meshIds = ApiIdAllocator.forMeshes(stagedMeshes);
            ApiIdAllocator instanceIds = ApiIdAllocator.forInstances(stagedInstances);
            long apiRevision = Math.incrementExact(lastApiRevision);
            SceneTransaction.Builder transaction = SceneTransaction.builder(apiRevision);
            boolean emitReset = resetPending;
            if (emitReset) transaction.resetScene();
            int textureUpserts = 0;
            int materialUpserts = 0;
            int meshUpserts = 0;
            int instanceUpserts = 0;
            long decodedVertexBytes = 0L;

            TextureEntry stagedTexture = texture;
            if (stagedTexture == null || !stagedTexture.matches(resolvedTexture)) {
                TextureAsset asset = TextureAsset.wrapImmutableDirect(
                        resolvedTexture.textureId(), resolvedTexture.width(), resolvedTexture.height(),
                        TextureAsset.ColorSpace.SRGB,
                        TextureAsset.AddressMode.CLAMP_TO_EDGE,
                        TextureAsset.AddressMode.CLAMP_TO_EDGE,
                        TextureAsset.Filter.NEAREST,
                        resolvedTexture.mipLevelCount(), resolvedTexture.rgba8());
                stagedTexture = new TextureEntry(
                        resolvedTexture.revision(), resolvedTexture.contentFingerprint(), asset);
                transaction.upsert(asset);
                textureUpserts++;
            }

            LongSet activeMaterials = new LongOpenHashSet();
            for (RtDynamicMaterial source : dynamic.materials().values()) {
                activeMaterials.add(source.materialId());
                MaterialEntry current = stagedMaterials.get(source.materialId());
                long fingerprint = materialFingerprint(source);
                if (current == null || current.revision != source.revision()
                        || current.fingerprint != fingerprint) {
                    MaterialAsset asset = material(source);
                    stagedMaterials.put(source.materialId(),
                            new MaterialEntry(source.revision(), fingerprint, asset));
                    transaction.upsert(asset);
                    materialUpserts++;
                }
            }

            LongSet activeMeshes = new LongOpenHashSet();
            LongSet activeInstances = new LongOpenHashSet();
            for (RtDynamicInstance source : dynamic.instances().values()) {
                activeInstances.add(source.instanceId());
                activeMeshes.add(source.meshIdentity());
                RtPersistentMesh persistentMesh = persistent.meshes().get(source.meshIdentity());
                if (persistentMesh == null || persistentMesh.revision() != source.meshRevision()) {
                    return RtApiSceneTranslation.blocked(
                            RtApiSceneFailureCode.MISSING_DEPENDENCY,
                            "dynamic instance references a missing mesh generation");
                }
                if (!activeMaterials.contains(source.materialId())) {
                    return RtApiSceneTranslation.blocked(
                            RtApiSceneFailureCode.MISSING_DEPENDENCY,
                            "dynamic instance references a missing material generation");
                }
                RtSceneInstance persistentInstance = persistent.instances().get(source.instanceId());
                if (!sameInstanceGeneration(persistentInstance, source)
                        || persistentMesh.material().materialId() != source.materialId()) {
                    return RtApiSceneTranslation.blocked(
                            RtApiSceneFailureCode.MISSING_DEPENDENCY,
                            "G2 and G3 instance/material generations diverge");
                }
                RtDynamicMaterial dynamicMaterial = dynamic.materials().get(source.materialId());
                if (!sameMaterialBinding(persistentMesh, dynamicMaterial)) {
                    return RtApiSceneTranslation.blocked(
                            RtApiSceneFailureCode.MISSING_DEPENDENCY,
                            "G2 mesh material binding diverges from G3");
                }
                MeshEntry meshEntry = stagedMeshes.get(persistentMesh.identity());
                if (meshEntry == null || !meshEntry.matches(persistentMesh)) {
                    MeshAsset asset;
                    try {
                        long apiMeshId = meshEntry == null
                                ? meshIds.allocate(persistentMesh.identity())
                                : meshEntry.asset().id();
                        asset = mesh(persistentMesh, source.materialId(), apiMeshId);
                    } catch (IllegalArgumentException invalidMesh) {
                        return RtApiSceneTranslation.blocked(
                                RtApiSceneFailureCode.INVALID_MESH,
                                "mesh identity=" + persistentMesh.identity()
                                        + " revision=" + persistentMesh.revision()
                                        + " vertices=" + persistentMesh.vertexCount()
                                        + " indices=" + persistentMesh.indexCount()
                                        + " indexElementBytes=" + persistentMesh.indexElementBytes()
                                        + " reason=" + detail(invalidMesh));
                    }
                    meshEntry = new MeshEntry(
                            persistentMesh.revision(), persistentMesh.fingerprint(), asset);
                    stagedMeshes.put(persistentMesh.identity(), meshEntry);
                    transaction.upsert(asset);
                    meshUpserts++;
                    decodedVertexBytes = Math.addExact(
                            decodedVertexBytes, persistentMesh.vertexBytes().remaining());
                }
                long instanceFingerprint = instanceFingerprint(source);
                InstanceEntry instanceEntry = stagedInstances.get(source.instanceId());
                if (instanceEntry == null || instanceEntry.fingerprint != instanceFingerprint) {
                    long apiInstanceId = instanceEntry == null
                            ? instanceIds.allocate(source.instanceId())
                            : instanceEntry.asset().id();
                    long apiMeshId = stagedMeshes.get(persistentMesh.identity()).asset().id();
                    SceneInstance asset = instance(source, apiInstanceId, apiMeshId);
                    stagedInstances.put(source.instanceId(),
                            new InstanceEntry(instanceFingerprint, asset));
                    transaction.upsert(asset);
                    instanceUpserts++;
                }
            }

            removeAbsentInstances(transaction, stagedInstances, activeInstances);
            removeAbsentMeshes(transaction, stagedMeshes, activeMeshes);
            removeAbsentMaterials(transaction, stagedMaterials, activeMaterials);

            if (stagedMeshes.size() > MAX_MESHES || stagedInstances.size() > MAX_INSTANCES
                    || stagedMaterials.size() > MAX_MATERIALS) {
                return RtApiSceneTranslation.blocked(
                        RtApiSceneFailureCode.API_CONTRACT_REJECTION,
                        "translated scene exceeds bounded cache limits");
            }
            SceneTransaction built = transaction.build();
            meshes = Map.copyOf(stagedMeshes);
            materials = Map.copyOf(stagedMaterials);
            instances = Map.copyOf(stagedInstances);
            texture = stagedTexture;
            lastPersistentSceneRevision = persistent.sceneRevision();
            lastApiRevision = apiRevision;
            if (emitReset) resetPending = false;
            return new RtApiSceneTranslation(
                    built, RtApiSceneFailureCode.NONE, "public API transaction validated",
                    textureUpserts, materialUpserts, meshUpserts, instanceUpserts,
                    decodedVertexBytes);
        } catch (ArithmeticException | IllegalArgumentException failure) {
            return RtApiSceneTranslation.blocked(
                    RtApiSceneFailureCode.API_CONTRACT_REJECTION, detail(failure));
        }
    }

    private static RtApiSceneFailureCode structuralFailure(
            RtPersistentSceneSnapshot persistent,
            RtDynamicSceneSnapshot dynamic,
            RtResolvedTexture texture
    ) {
        if (persistent == null || dynamic == null) return RtApiSceneFailureCode.MISSING_SNAPSHOT;
        if (texture == null) return RtApiSceneFailureCode.MISSING_TEXTURE_PAYLOAD;
        if (persistent.frameSequence() != dynamic.sourceFrameSequence()
                || persistent.sourceSceneRevision() != dynamic.topologyRevision()) {
            return RtApiSceneFailureCode.SNAPSHOT_REVISION_CONFLICT;
        }
        RtDynamicTexture dynamicTexture = dynamic.textures().get(texture.textureId());
        if (dynamicTexture == null) return RtApiSceneFailureCode.MISSING_TEXTURE_PAYLOAD;
        if (dynamicTexture.revision() != texture.revision()) {
            return RtApiSceneFailureCode.TEXTURE_REVISION_CONFLICT;
        }
        if (dynamicTexture.contentFingerprint()
                != textureFingerprint(texture.contentFingerprint(), texture.textureId())) {
            return RtApiSceneFailureCode.TEXTURE_CONTENT_CONFLICT;
        }
        return RtApiSceneFailureCode.NONE;
    }

    private static String structuralDetail(RtApiSceneFailureCode code) {
        return switch (code) {
            case MISSING_SNAPSHOT -> "G2 or G3 snapshot is absent";
            case MISSING_TEXTURE_PAYLOAD -> "block atlas payload is absent";
            case TEXTURE_REVISION_CONFLICT -> "block atlas payload revision diverges from G3";
            case TEXTURE_CONTENT_CONFLICT -> "block atlas payload fingerprint diverges from G3";
            case SNAPSHOT_REVISION_CONFLICT -> "G2 and G3 snapshots describe different source frames";
            default -> "invalid G4 source contract";
        };
    }

    private static MaterialAsset material(RtDynamicMaterial source) {
        MaterialAsset.BlendMode blend = switch (source.blendMode()) {
            case 0 -> MaterialAsset.BlendMode.OPAQUE;
            case 1 -> MaterialAsset.BlendMode.MASKED;
            case 2, 3 -> MaterialAsset.BlendMode.TRANSLUCENT;
            default -> throw new IllegalArgumentException("neutral blend mode is unsupported");
        };
        return MaterialAsset.builder(source.materialId())
                .blendMode(blend)
                .baseColorRgba8(source.tintRgba8())
                .baseColorTextureId(source.textureId())
                .alphaCutoff(source.alphaCutoff())
                .roughness(1.0F)
                .metallic(0.0F)
                .shadingModel(MaterialAsset.ShadingModel.LIGHTMAP_MODULATED)
                .build();
    }

    private static MeshAsset mesh(RtPersistentMesh source, long materialId, long apiMeshId) {
        if (source.vertexCount() <= 0 || source.indexCount() <= 0
                || source.indexCount() % 3 != 0
                || (source.indexElementBytes() != 2 && source.indexElementBytes() != 4)) {
            throw new IllegalArgumentException("mesh is not indexed triangle geometry");
        }
        RtVertexLayout layout = source.vertexLayout();
        if (layout.positionOffset() < 0 || layout.uvOffset() < 0) {
            throw new IllegalArgumentException("mesh lacks required position or UV attributes");
        }
        ByteBuffer vertices = source.vertexBytes().order(source.vertexBytes().order());
        FloatBuffer positions = floats(source.vertexCount() * 3);
        FloatBuffer normals = layout.normalOffset() < 0 ? emptyFloats() : floats(source.vertexCount() * 3);
        FloatBuffer textureCoordinates = floats(source.vertexCount() * 2);
        FloatBuffer lightmapCoordinates = layout.lightOffset() < 0
                ? emptyFloats() : floats(source.vertexCount() * 2);
        IntBuffer colors = layout.colorOffset() < 0 ? emptyInts() : ints(source.vertexCount());
        for (int vertex = 0; vertex < source.vertexCount(); vertex++) {
            int base = vertex * source.vertexStride();
            positions.put(vertices.getFloat(base + layout.positionOffset()));
            positions.put(vertices.getFloat(base + layout.positionOffset() + 4));
            positions.put(vertices.getFloat(base + layout.positionOffset() + 8));
            textureCoordinates.put(vertices.getFloat(base + layout.uvOffset()));
            textureCoordinates.put(vertices.getFloat(base + layout.uvOffset() + 4));
            if (layout.normalOffset() >= 0) {
                normals.put(snorm(vertices.get(base + layout.normalOffset())));
                normals.put(snorm(vertices.get(base + layout.normalOffset() + 1)));
                normals.put(snorm(vertices.get(base + layout.normalOffset() + 2)));
            }
            if (layout.lightOffset() >= 0) {
                lightmapCoordinates.put(
                        Short.toUnsignedInt(vertices.getShort(base + layout.lightOffset())) / 256.0F);
                lightmapCoordinates.put(
                        Short.toUnsignedInt(vertices.getShort(base + layout.lightOffset() + 2)) / 256.0F);
            }
            if (layout.colorOffset() >= 0) {
                int offset = base + layout.colorOffset();
                int r = Byte.toUnsignedInt(vertices.get(offset));
                int g = Byte.toUnsignedInt(vertices.get(offset + 1));
                int b = Byte.toUnsignedInt(vertices.get(offset + 2));
                int a = Byte.toUnsignedInt(vertices.get(offset + 3));
                colors.put(r << 24 | g << 16 | b << 8 | a);
            }
        }
        IntBuffer indices = ints(source.indexCount());
        ByteBuffer sourceIndices = source.indexBytes().order(source.indexBytes().order());
        for (int index = 0; index < source.indexCount(); index++) {
            indices.put(source.indexElementBytes() == 2
                    ? Short.toUnsignedInt(sourceIndices.getShort(index * 2))
                    : sourceIndices.getInt(index * 4));
        }
        LongBuffer triangleMaterials = longs(source.indexCount() / 3);
        while (triangleMaterials.hasRemaining()) triangleMaterials.put(materialId);
        return MeshAsset.wrapImmutableDirect(
                apiMeshId, freeze(positions), freeze(normals), emptyFloats(),
                freeze(textureCoordinates), freeze(lightmapCoordinates), freeze(colors),
                freeze(indices), freeze(triangleMaterials));
    }

    private static SceneInstance instance(
            RtDynamicInstance source, long apiInstanceId, long apiMeshId) {
        float[] matrix = source.transform().matrix();
        // RtRenderIr stores JOML's column-major 4x4 array. RTRendererAPI requires row-major 3x4.
        AffineTransform transform = new AffineTransform(new float[]{
                matrix[0], matrix[4], matrix[8], matrix[12],
                matrix[1], matrix[5], matrix[9], matrix[13],
                matrix[2], matrix[6], matrix[10], matrix[14]
        });
        return SceneInstance.builder(apiInstanceId, apiMeshId)
                .transform(transform)
                .mobility(SceneInstance.Mobility.STATIC)
                .surfaceVisibility(source.visible() ? 1.0F : 0.0F)
                .build();
    }

    private static void removeAbsentInstances(
            SceneTransaction.Builder transaction,
            Map<Long, InstanceEntry> staged,
            LongSet active
    ) {
        for (Iterator<Map.Entry<Long, InstanceEntry>> iterator = staged.entrySet().iterator();
                iterator.hasNext();) {
            Map.Entry<Long, InstanceEntry> entry = iterator.next();
            if (!active.contains(entry.getKey().longValue())) {
                transaction.removeInstance(entry.getValue().asset().id());
                iterator.remove();
            }
        }
    }

    private static void removeAbsentMeshes(
            SceneTransaction.Builder transaction,
            Map<Long, MeshEntry> staged,
            LongSet active
    ) {
        for (Iterator<Map.Entry<Long, MeshEntry>> iterator = staged.entrySet().iterator();
                iterator.hasNext();) {
            Map.Entry<Long, MeshEntry> entry = iterator.next();
            if (!active.contains(entry.getKey().longValue())) {
                transaction.removeMesh(entry.getValue().asset().id());
                iterator.remove();
            }
        }
    }

    private static void removeAbsentMaterials(
            SceneTransaction.Builder transaction,
            Map<Long, MaterialEntry> staged,
            LongSet active
    ) {
        for (Iterator<Map.Entry<Long, MaterialEntry>> iterator = staged.entrySet().iterator();
                iterator.hasNext();) {
            Map.Entry<Long, MaterialEntry> entry = iterator.next();
            if (!active.contains(entry.getKey().longValue())) {
                transaction.removeMaterial(entry.getKey().longValue());
                iterator.remove();
            }
        }
    }

    private static long materialFingerprint(RtDynamicMaterial value) {
        long hash = mix(0xCBF2_9CE4_8422_2325L, value.materialId());
        hash = mix(hash, value.revision());
        hash = mix(hash, value.textureId());
        hash = mix(hash, value.blendMode());
        hash = mix(hash, Float.floatToRawIntBits(value.alphaCutoff()));
        return mix(hash, value.tintRgba8());
    }

    private static long instanceFingerprint(RtDynamicInstance value) {
        long hash = mix(0xCBF2_9CE4_8422_2325L, value.instanceId());
        hash = mix(hash, value.instanceRevision());
        hash = mix(hash, value.meshIdentity());
        hash = mix(hash, value.meshRevision());
        hash = mix(hash, value.materialId());
        hash = mix(hash, value.materialRevision());
        hash = mix(hash, value.visible() ? 1L : 0L);
        return mix(hash, value.transform().fingerprint());
    }

    private static boolean sameInstanceGeneration(
            RtSceneInstance persistent, RtDynamicInstance dynamic
    ) {
        return persistent != null
                && persistent.instanceId() == dynamic.instanceId()
                && persistent.meshIdentity() == dynamic.meshIdentity()
                && persistent.meshRevision() == dynamic.meshRevision()
                && persistent.layerId() == dynamic.layerId()
                && persistent.rasterSemantic() == dynamic.rasterSemantic()
                && persistent.visible() == dynamic.visible()
                && persistent.transform().sameBits(dynamic.transform());
    }

    private static boolean sameMaterialBinding(
            RtPersistentMesh persistent, RtDynamicMaterial dynamic
    ) {
        if (dynamic == null) return false;
        var binding = persistent.material();
        return binding.materialId() == dynamic.materialId()
                && binding.textureId() == dynamic.textureId()
                && binding.blendMode() == dynamic.blendMode()
                && Float.floatToRawIntBits(binding.alphaCutoff())
                == Float.floatToRawIntBits(dynamic.alphaCutoff());
    }

    private static long textureFingerprint(long sourceFingerprint, long textureId) {
        return (sourceFingerprint ^ textureId) * 0x1000_0000_01B3L;
    }

    private static float snorm(byte value) {
        return Math.max(-1.0F, value / 127.0F);
    }

    private static FloatBuffer floats(int count) {
        return ByteBuffer.allocateDirect(Math.multiplyExact(count, Float.BYTES))
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
    }

    private static IntBuffer ints(int count) {
        return ByteBuffer.allocateDirect(Math.multiplyExact(count, Integer.BYTES))
                .order(ByteOrder.nativeOrder()).asIntBuffer();
    }

    private static LongBuffer longs(int count) {
        return ByteBuffer.allocateDirect(Math.multiplyExact(count, Long.BYTES))
                .order(ByteOrder.nativeOrder()).asLongBuffer();
    }

    private static FloatBuffer emptyFloats() {
        return floats(0).asReadOnlyBuffer();
    }

    private static IntBuffer emptyInts() {
        return ints(0).asReadOnlyBuffer();
    }

    private static FloatBuffer freeze(FloatBuffer buffer) {
        return buffer.flip().asReadOnlyBuffer();
    }

    private static IntBuffer freeze(IntBuffer buffer) {
        return buffer.flip().asReadOnlyBuffer();
    }

    private static LongBuffer freeze(LongBuffer buffer) {
        return buffer.flip().asReadOnlyBuffer();
    }

    private static long mix(long hash, long value) {
        return (hash ^ value) * 0x1000_0000_01B3L;
    }

    private static String detail(Exception failure) {
        return failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
    }

    private record MeshEntry(long revision, long fingerprint, MeshAsset asset) {
        boolean matches(RtPersistentMesh source) {
            return revision == source.revision() && fingerprint == source.fingerprint();
        }
    }

    private record MaterialEntry(long revision, long fingerprint, MaterialAsset asset) {
    }

    private record InstanceEntry(long fingerprint, SceneInstance asset) {
    }

    private record TextureEntry(long revision, long fingerprint, TextureAsset asset) {
        boolean matches(RtResolvedTexture source) {
            return revision == source.revision() && fingerprint == source.contentFingerprint();
        }
    }

    /** One transaction-local primitive occupancy ledger; discarded atomically on any failure. */
    private static final class ApiIdAllocator {
        private final LongOpenHashSet used;

        private ApiIdAllocator(int expectedSize) {
            used = new LongOpenHashSet(Math.max(2, expectedSize));
        }

        static ApiIdAllocator forMeshes(Map<Long, MeshEntry> entries) {
            ApiIdAllocator allocator = new ApiIdAllocator(entries.size());
            for (MeshEntry entry : entries.values()) allocator.used.add(entry.asset().id());
            return allocator;
        }

        static ApiIdAllocator forInstances(Map<Long, InstanceEntry> entries) {
            ApiIdAllocator allocator = new ApiIdAllocator(entries.size());
            for (InstanceEntry entry : entries.values()) allocator.used.add(entry.asset().id());
            return allocator;
        }

        long allocate(long sourceId) {
            long candidate = sourceId & Long.MAX_VALUE;
            if (candidate == 0L) candidate = 1L;
            while (!used.add(candidate)) {
                candidate = candidate == Long.MAX_VALUE ? 0L : candidate + 1L;
            }
            return candidate;
        }
    }
}

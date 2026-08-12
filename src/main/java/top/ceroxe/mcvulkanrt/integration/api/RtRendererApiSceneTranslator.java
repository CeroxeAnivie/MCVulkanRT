package top.ceroxe.mcvulkanrt.integration.api;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import top.ceroxe.mcvulkanrt.integration.asset.RtRgba8;
import top.ceroxe.mcvulkanrt.integration.capture.RtMaterialBinding;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrSection;
import top.ceroxe.mcvulkanrt.integration.capture.RtResolvedTexture;
import top.ceroxe.mcvulkanrt.integration.capture.RtVertexLayout;
import top.ceroxe.rt.renderer.api.AffineTransform;
import top.ceroxe.rt.renderer.api.FramePrimitiveBatch;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.SceneInstance;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import top.ceroxe.rt.renderer.api.TextureAsset;

/** Compiles one direct terrain + final-draw closure into an atomic API delta. */
public final class RtRendererApiSceneTranslator {
    private static final int MAX_TERRAIN_ASSETS = 16_384;
    private static final long TERRAIN_MESH_NAMESPACE = 3L << 58;
    private static final long TERRAIN_INSTANCE_NAMESPACE = 4L << 58;

    private final RtPreparedSceneTransactionState prepared = new RtPreparedSceneTransactionState();
    private Map<Long, TerrainEntry> terrain = Map.of();
    private Map<Long, MaterialEntry> materials = Map.of();
    private TextureEntry texture;
    private LongOpenHashSet terrainMeshIds = new LongOpenHashSet();
    private LongOpenHashSet terrainInstanceIds = new LongOpenHashSet();
    private LongOpenHashSet terrainMaterialIds = new LongOpenHashSet();
    private long terrainSceneRevision = -1L;
    private long nextTerrainOrdinal = 1L;
    private long nextRevision;
    private boolean resetPending;
    private long fullTranslations;
    private long preparedOnlyTranslations;
    private long fullTerrainMeshUpserts;
    private long fullTerrainInstanceUpserts;

    public synchronized void reset() {
        terrain = Map.of();
        materials = Map.of();
        texture = null;
        terrainMeshIds.clear();
        terrainInstanceIds.clear();
        terrainMaterialIds.clear();
        terrainSceneRevision = -1L;
        prepared.reset();
        nextTerrainOrdinal = 1L;
        resetPending = nextRevision != 0L;
        fullTranslations = 0L;
        preparedOnlyTranslations = 0L;
        fullTerrainMeshUpserts = 0L;
        fullTerrainInstanceUpserts = 0L;
    }

    public synchronized RtApiSceneTranslation translate(RtCaptureFrameBundle bundle) {
        if (bundle == null || !bundle.complete()) {
            return RtApiSceneTranslation.blocked(
                    RtApiSceneFailureCode.MISSING_SNAPSHOT, "capture-first closure is incomplete");
        }
        try {
            if (canTranslatePreparedOnly(bundle)) {
                RtApiSceneTranslation result = translatePreparedOnly(bundle);
                if (result.passed()) preparedOnlyTranslations = increment(preparedOnlyTranslations);
                return result;
            }
            Map<Long, TerrainEntry> stagedTerrain = new LinkedHashMap<>(terrain);
            Map<Long, MaterialEntry> stagedMaterials = new LinkedHashMap<>(materials);
            int sectionCount = bundle.terrain().sections().size();
            LongOpenHashSet activeSections = new LongOpenHashSet(sectionCount);
            LongOpenHashSet activeMaterials = new LongOpenHashSet(Math.min(sectionCount, 16));
            LongOpenHashSet stagedTerrainMeshIds = new LongOpenHashSet(sectionCount);
            LongOpenHashSet stagedTerrainInstanceIds = new LongOpenHashSet(sectionCount);
            long stagedNextTerrainOrdinal = nextTerrainOrdinal;
            SceneTransaction.Builder transaction =
                    SceneTransaction.builder(Math.incrementExact(nextRevision));
            if (resetPending) transaction.resetScene();

            int textureUpserts = 0;
            int materialUpserts = 0;
            int meshUpserts = 0;
            int instanceUpserts = 0;
            long decodedVertexBytes = 0L;

            RtResolvedTexture resolved = bundle.terrainTexture();
            TextureEntry stagedTexture = texture;
            if (stagedTexture == null || !stagedTexture.matches(resolved)) {
                TextureAsset asset = TextureAsset.wrapImmutableDirect(
                        resolved.textureId(), resolved.width(), resolved.height(),
                        TextureAsset.ColorSpace.SRGB,
                        TextureAsset.AddressMode.CLAMP_TO_EDGE,
                        TextureAsset.AddressMode.CLAMP_TO_EDGE,
                        TextureAsset.Filter.NEAREST,
                        resolved.mipLevelCount(), resolved.rgba8());
                stagedTexture = new TextureEntry(
                        resolved.revision(), resolved.contentFingerprint(), asset);
                transaction.upsert(asset);
                textureUpserts++;
            }

            for (RtRenderIrSection section : bundle.terrain().sections()) {
                activeSections.add(section.sectionKey());
                RtMaterialBinding binding = section.material();
                activeMaterials.add(binding.materialId());
                MaterialEntry materialEntry = stagedMaterials.get(binding.materialId());
                long materialFingerprint = materialFingerprint(binding);
                if (materialEntry == null || materialEntry.fingerprint != materialFingerprint) {
                    MaterialAsset asset = material(binding);
                    stagedMaterials.put(binding.materialId(),
                            new MaterialEntry(materialFingerprint, asset));
                    transaction.upsert(asset);
                    materialUpserts++;
                }

                TerrainEntry entry = stagedTerrain.get(section.sectionKey());
                long fingerprint = section.contentFingerprint() ^ section.transform().fingerprint();
                if (entry == null) {
                    if (stagedNextTerrainOrdinal > MAX_TERRAIN_ASSETS) {
                        throw new IllegalArgumentException("terrain asset ID capacity exhausted");
                    }
                    long meshId = TERRAIN_MESH_NAMESPACE | stagedNextTerrainOrdinal;
                    long instanceId = TERRAIN_INSTANCE_NAMESPACE | stagedNextTerrainOrdinal;
                    stagedNextTerrainOrdinal++;
                    MeshAsset mesh = mesh(section, meshId);
                    SceneInstance instance = instance(section, instanceId, meshId);
                    entry = new TerrainEntry(fingerprint, mesh, instance);
                    stagedTerrain.put(section.sectionKey(), entry);
                    transaction.upsert(mesh);
                    transaction.upsert(instance);
                    meshUpserts++;
                    instanceUpserts++;
                    decodedVertexBytes = Math.addExact(decodedVertexBytes,
                            section.vertexBytes().remaining());
                } else if (entry.fingerprint != fingerprint) {
                    MeshAsset mesh = mesh(section, entry.mesh.id());
                    SceneInstance instance = instance(section, entry.instance.id(), mesh.id());
                    entry = new TerrainEntry(fingerprint, mesh, instance);
                    stagedTerrain.put(section.sectionKey(), entry);
                    transaction.upsert(mesh);
                    transaction.upsert(instance);
                    meshUpserts++;
                    instanceUpserts++;
                    decodedVertexBytes = Math.addExact(decodedVertexBytes,
                            section.vertexBytes().remaining());
                }
                stagedTerrainMeshIds.add(entry.mesh.id());
                stagedTerrainInstanceIds.add(entry.instance.id());
            }

            for (Iterator<Map.Entry<Long, TerrainEntry>> iterator = stagedTerrain.entrySet().iterator();
                    iterator.hasNext();) {
                Map.Entry<Long, TerrainEntry> entry = iterator.next();
                if (activeSections.contains(entry.getKey().longValue())) continue;
                transaction.removeInstance(entry.getValue().instance.id());
                transaction.removeMesh(entry.getValue().mesh.id());
                iterator.remove();
            }
            for (Iterator<Map.Entry<Long, MaterialEntry>> iterator = stagedMaterials.entrySet().iterator();
                    iterator.hasNext();) {
                Map.Entry<Long, MaterialEntry> entry = iterator.next();
                if (activeMaterials.contains(entry.getKey().longValue())) continue;
                transaction.removeMaterial(entry.getValue().asset.id());
                iterator.remove();
            }

            RtPreparedSceneTransactionState.Plan preparedPlan =
                    prepared.plan(bundle.prepared(), resolved.textureId());
            int terrainMeshUpsertsForDiagnostics = meshUpserts;
            int terrainInstanceUpsertsForDiagnostics = instanceUpserts;
            preparedPlan.requireDisjointFrom(
                    stagedTerrainMeshIds, stagedTerrainInstanceIds, activeMaterials);
            preparedPlan.appendTo(transaction);
            textureUpserts += preparedPlan.textureUpserts();
            materialUpserts += preparedPlan.materialUpserts();
            meshUpserts += preparedPlan.meshUpserts();
            instanceUpserts += preparedPlan.instanceUpserts();

            boolean persistentChanges = resetPending || textureUpserts != 0 || materialUpserts != 0
                    || meshUpserts != 0 || preparedPlan.hasPersistentRemovals();
            SceneTransaction built = persistentChanges
                    ? transaction.build() : SceneTransaction.empty(nextRevision);
            terrain = Map.copyOf(stagedTerrain);
            materials = Map.copyOf(stagedMaterials);
            texture = stagedTexture;
            terrainMeshIds = stagedTerrainMeshIds;
            terrainInstanceIds = stagedTerrainInstanceIds;
            terrainMaterialIds = activeMaterials;
            terrainSceneRevision = bundle.terrain().sceneRevision();
            nextTerrainOrdinal = stagedNextTerrainOrdinal;
            fullTranslations = increment(fullTranslations);
            fullTerrainMeshUpserts = Math.addExact(
                    fullTerrainMeshUpserts, terrainMeshUpsertsForDiagnostics);
            fullTerrainInstanceUpserts = Math.addExact(
                    fullTerrainInstanceUpserts, terrainInstanceUpsertsForDiagnostics);
            prepared.commit(preparedPlan);
            nextRevision = built.revision();
            resetPending = false;
            return new RtApiSceneTranslation(
                    built, RtApiSceneFailureCode.NONE, "direct capture-first translation",
                    textureUpserts, materialUpserts, meshUpserts, instanceUpserts,
                    decodedVertexBytes, preparedPlan.primitiveBatch());
        } catch (ArithmeticException | IllegalArgumentException failure) {
            return RtApiSceneTranslation.blocked(
                    RtApiSceneFailureCode.API_CONTRACT_REJECTION, detail(failure));
        }
    }

    /**
     * Dynamic final draws are independent of persistent terrain. Keeping this path separate is
     * essential: copying the terrain maps and rebuilding their occupancy sets for every entity or
     * particle update turns a tiny prepared delta into an O(world sections) allocation spike.
     */
    private RtApiSceneTranslation translatePreparedOnly(RtCaptureFrameBundle bundle) {
        RtPreparedSceneTransactionState.Plan plan =
                prepared.plan(bundle.prepared(), texture.asset.id());
        plan.requireDisjointFrom(terrainMeshIds, terrainInstanceIds, terrainMaterialIds);
        boolean persistentChanges = plan.hasPersistentChanges() || plan.hasPersistentRemovals();
        SceneTransaction.Builder transaction = SceneTransaction.builder(
                persistentChanges ? Math.incrementExact(nextRevision) : nextRevision);
        plan.appendTo(transaction);
        SceneTransaction built = transaction.build();
        prepared.commit(plan);
        if (persistentChanges) nextRevision = built.revision();
        return new RtApiSceneTranslation(
                built, RtApiSceneFailureCode.NONE, "direct prepared-only translation",
                plan.textureUpserts(), plan.materialUpserts(), plan.meshUpserts(),
                plan.instanceUpserts(), 0L, plan.primitiveBatch());
    }

    private boolean canTranslatePreparedOnly(RtCaptureFrameBundle bundle) {
        return !resetPending && texture != null
                && terrainSceneRevision == bundle.terrain().sceneRevision()
                && texture.matches(bundle.terrainTexture());
    }

    public synchronized Diagnostics diagnostics() {
        return new Diagnostics(fullTranslations, preparedOnlyTranslations,
                fullTerrainMeshUpserts, fullTerrainInstanceUpserts);
    }

    private static MaterialAsset material(RtMaterialBinding binding) {
        MaterialAsset.BlendMode blend = switch (binding.blendMode()) {
            case 0 -> MaterialAsset.BlendMode.OPAQUE;
            case 1 -> MaterialAsset.BlendMode.MASKED;
            case 2, 3 -> MaterialAsset.BlendMode.TRANSLUCENT;
            default -> throw new IllegalArgumentException("unsupported terrain blend mode");
        };
        return MaterialAsset.builder(binding.materialId())
                .blendMode(blend)
                .baseColorRgba8(RtRgba8.fromComponents(255, 255, 255, 255))
                .baseColorTextureId(binding.textureId())
                .alphaCutoff(binding.alphaCutoff())
                .roughness(1.0F)
                .metallic(0.0F)
                .shadingModel(MaterialAsset.ShadingModel.LIGHTMAP_MODULATED)
                .build();
    }

    private static MeshAsset mesh(RtRenderIrSection section, long meshId) {
        RtVertexLayout layout = section.vertexLayout();
        if (layout.positionOffset() < 0 || layout.uvOffset() < 0 || section.indexCount() % 3 != 0) {
            throw new IllegalArgumentException("terrain draw lacks indexed triangle position/UV data");
        }
        ByteBuffer vertices = section.vertexBytes();
        int vertexCount = section.vertexCount();
        float[] positions = new float[vertexCount * 3];
        float[] uvs = new float[vertexCount * 2];
        float[] normals = layout.normalOffset() < 0 ? null : new float[vertexCount * 3];
        float[] lightmap = layout.lightOffset() < 0 ? null : new float[vertexCount * 2];
        int[] colors = layout.colorOffset() < 0 ? null : new int[vertexCount];
        for (int vertex = 0; vertex < vertexCount; vertex++) {
            int base = vertex * section.vertexStride();
            int p = vertex * 3;
            positions[p] = vertices.getFloat(base + layout.positionOffset());
            positions[p + 1] = vertices.getFloat(base + layout.positionOffset() + 4);
            positions[p + 2] = vertices.getFloat(base + layout.positionOffset() + 8);
            int uv = vertex * 2;
            uvs[uv] = vertices.getFloat(base + layout.uvOffset());
            uvs[uv + 1] = vertices.getFloat(base + layout.uvOffset() + 4);
            if (normals != null) {
                normals[p] = snorm(vertices.get(base + layout.normalOffset()));
                normals[p + 1] = snorm(vertices.get(base + layout.normalOffset() + 1));
                normals[p + 2] = snorm(vertices.get(base + layout.normalOffset() + 2));
            }
            if (lightmap != null) {
                lightmap[uv] = Short.toUnsignedInt(vertices.getShort(base + layout.lightOffset())) / 256.0F;
                lightmap[uv + 1] = Short.toUnsignedInt(vertices.getShort(base + layout.lightOffset() + 2)) / 256.0F;
            }
            if (colors != null) {
                int c = base + layout.colorOffset();
                colors[vertex] = RtRgba8.fromComponents(
                        Byte.toUnsignedInt(vertices.get(c)), Byte.toUnsignedInt(vertices.get(c + 1)),
                        Byte.toUnsignedInt(vertices.get(c + 2)), Byte.toUnsignedInt(vertices.get(c + 3)));
            }
        }
        ByteBuffer sourceIndices = section.indexBytes();
        int[] indices = new int[section.indexCount()];
        for (int index = 0; index < indices.length; index++) {
            indices[index] = section.indexElementBytes() == 2
                    ? Short.toUnsignedInt(sourceIndices.getShort(index * 2))
                    : sourceIndices.getInt(index * 4);
        }
        long[] triangleMaterials = new long[indices.length / 3];
        Arrays.fill(triangleMaterials, section.material().materialId());
        MeshAsset.Builder builder = MeshAsset.builder(meshId, positions, indices, triangleMaterials)
                .textureCoordinates(uvs);
        if (normals != null) builder.normals(normals);
        if (lightmap != null) builder.lightmapCoordinates(lightmap);
        if (colors != null) builder.vertexColorsRgba8(colors);
        return builder.build();
    }

    private static SceneInstance instance(RtRenderIrSection section, long instanceId, long meshId) {
        float[] matrix = section.transform().matrix();
        AffineTransform transform = new AffineTransform(new float[]{
                matrix[0], matrix[4], matrix[8], matrix[12],
                matrix[1], matrix[5], matrix[9], matrix[13],
                matrix[2], matrix[6], matrix[10], matrix[14]});
        return SceneInstance.builder(instanceId, meshId)
                .transform(transform)
                .mobility(SceneInstance.Mobility.STATIC)
                .build();
    }

    private static long materialFingerprint(RtMaterialBinding binding) {
        long hash = binding.materialId();
        hash = 31L * hash + binding.textureId();
        hash = 31L * hash + binding.blendMode();
        return 31L * hash + Float.floatToRawIntBits(binding.alphaCutoff());
    }

    private static float snorm(byte value) { return Math.max(-1.0F, value / 127.0F); }
    private static String detail(Throwable failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
    }

    private static long increment(long value) {
        return value == Long.MAX_VALUE ? 1L : value + 1L;
    }

    private record TerrainEntry(long fingerprint, MeshAsset mesh, SceneInstance instance) { }
    private record MaterialEntry(long fingerprint, MaterialAsset asset) { }
    private record TextureEntry(long revision, long fingerprint, TextureAsset asset) {
        boolean matches(RtResolvedTexture value) {
            return revision == value.revision() && fingerprint == value.contentFingerprint();
        }
    }

    public record Diagnostics(long fullTranslations, long preparedOnlyTranslations,
                              long fullTerrainMeshUpserts, long fullTerrainInstanceUpserts) { }
}

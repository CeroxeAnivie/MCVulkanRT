package top.ceroxe.mcvulkanrt.integration.capture;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import top.ceroxe.mcvulkanrt.integration.asset.RtRgba8;
import top.ceroxe.mcvulkanrt.integration.asset.RtStableAssetIdLedger;
import top.ceroxe.rt.renderer.api.AffineTransform;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.SceneInstance;
import top.ceroxe.rt.renderer.api.TextureAsset;

/** Single-worker compiler from detached final vertices to a latest-wins-safe scene closure. */
final class RtPreparedGeometryCompiler implements AutoCloseable {
    private static final int MAX_DRAWS = 4_096;
    private static final long FNV_OFFSET = 0xcbf2_9ce4_8422_2325L;
    private static final long FNV_PRIME = 0x1000_0000_01b3L;

    private final RtPreparedGeometryMaterialCompiler materialCompiler =
            new RtPreparedGeometryMaterialCompiler();
    private long[] activeFingerprints = new long[MAX_DRAWS];
    private long[] stagedFingerprints = new long[MAX_DRAWS];
    private MeshAsset[] activeMeshes = new MeshAsset[MAX_DRAWS];
    private MeshAsset[] stagedMeshes = new MeshAsset[MAX_DRAWS];
    private SceneInstance[] activeInstances = new SceneInstance[MAX_DRAWS];
    private SceneInstance[] stagedInstances = new SceneInstance[MAX_DRAWS];
    private long activeResourceGeneration;
    private long sceneRevision;
    private int activeDrawCount;
    /*
     * Vanilla's staged vertices are camera-relative.  Keeping a fixed world anchor lets the
     * persistent mesh remain identical while the camera moves; adding the live camera directly
     * to every vertex made ordinary mouse motion look like a full scene rebuild.
     */
    private double anchorCameraX;
    private double anchorCameraY;
    private double anchorCameraZ;

    Result compile(RtPreparedGeometryFrame frame, long levelEpoch) {
        if (frame.draws().size() > MAX_DRAWS) {
            return Result.blocked("prepared draw count exceeds the compiler bound");
        }
        boolean resourceGenerationChanged = activeResourceGeneration != frame.resourceGeneration();
        if (resourceGenerationChanged) {
            if (activeResourceGeneration != 0L
                    && frame.resourceGeneration() < activeResourceGeneration) {
                return Result.blocked("prepared resource generation regressed");
            }
        }
        if (sceneRevision == 0L || resourceGenerationChanged) {
            anchorCameraX = frame.cameraX();
            anchorCameraY = frame.cameraY();
            anchorCameraZ = frame.cameraZ();
        }

        ArrayList<ResolvedDraw> resolved = new ArrayList<>(frame.draws().size());
        ArrayList<TextureAsset> textures = new ArrayList<>();
        ArrayList<MaterialAsset> materials = new ArrayList<>();
        LongOpenHashSet frameTextures = new LongOpenHashSet();
        LongOpenHashSet frameMaterials = new LongOpenHashSet();
        boolean materialChanged = false;
        int skipped = frame.skippedNonTriangleDraws();

        for (RtPreparedGeometryDraw draw : frame.draws()) {
            RtPreparedGeometryMaterialCompiler.Result material =
                    materialCompiler.resolve(draw.material());
            if (material.status() == RtPreparedGeometryMaterialCompiler.Status.PENDING) {
                return Result.pending(
                        frame.draws().size(), skipped, frame.retainedBytes(), material.detail()
                );
            }
            if (material.status() == RtPreparedGeometryMaterialCompiler.Status.BLOCKED) {
                return Result.blocked(material.detail());
            }
            if (material.status() == RtPreparedGeometryMaterialCompiler.Status.SKIPPED) {
                skipped++;
                continue;
            }
            if (material.emitTexture() && material.texture() != null) {
                if (frameTextures.add(material.texture().id())) {
                    textures.add(material.texture());
                }
            }
            if (frameMaterials.add(material.material().id())) {
                materials.add(material.material());
            }
            materialChanged |= material.changed();
            resolved.add(new ResolvedDraw(draw, material.material().id()));
        }

        Arrays.fill(stagedFingerprints, 0L);
        Arrays.fill(stagedMeshes, null);
        Arrays.fill(stagedInstances, null);
        boolean meshChanged = activeDrawCount != resolved.size();
        boolean instanceChanged = false;
        for (int slot = 0; slot < resolved.size(); slot++) {
            ResolvedDraw draw = resolved.get(slot);
            long fingerprint = fingerprint(draw, frame);
            stagedFingerprints[slot] = fingerprint;
            long meshId = RtStableAssetIdLedger.preparedMesh(slot + 1);
            if (slot >= activeDrawCount || activeFingerprints[slot] != fingerprint) {
                Placement placement = placement(draw.draw, frame);
                stagedMeshes[slot] = meshWithAnchor(meshId, draw, frame, placement);
                meshChanged = true;
            } else {
                stagedMeshes[slot] = activeMeshes[slot];
            }
            Placement placement = placement(draw.draw, frame);
            SceneInstance nextInstance = SceneInstance.builder(
                    RtStableAssetIdLedger.preparedInstance(slot + 1), meshId
            ).transform(placement.transform()).mobility(SceneInstance.Mobility.DYNAMIC).build();
            boolean nextInstanceChanged = slot >= activeDrawCount
                    || !nextInstance.equals(activeInstances[slot]);
            if (slot >= activeDrawCount || resourceGenerationChanged || nextInstanceChanged) {
                stagedInstances[slot] = SceneInstance.builder(
                        RtStableAssetIdLedger.preparedInstance(slot + 1), meshId
                ).transform(placement.transform()).mobility(SceneInstance.Mobility.DYNAMIC).build();
            } else {
                stagedInstances[slot] = activeInstances[slot];
            }
            if (nextInstanceChanged) instanceChanged = true;
        }

        boolean persistentChanged = sceneRevision == 0L || resourceGenerationChanged
                || materialChanged || meshChanged;
        boolean changed = persistentChanged || instanceChanged;
        if (!changed) {
            return Result.unchanged(resolved.size(), skipped, frame.retainedBytes());
        }

        long[] previousFingerprints = activeFingerprints;
        activeFingerprints = stagedFingerprints;
        stagedFingerprints = previousFingerprints;
        MeshAsset[] previousMeshes = activeMeshes;
        activeMeshes = stagedMeshes;
        stagedMeshes = previousMeshes;
        SceneInstance[] previousInstances = activeInstances;
        activeInstances = stagedInstances;
        stagedInstances = previousInstances;
        activeDrawCount = resolved.size();
        activeResourceGeneration = frame.resourceGeneration();

        if (persistentChanged) sceneRevision = Math.incrementExact(sceneRevision);
        RtPreparedSceneSnapshot snapshot = new RtPreparedSceneSnapshot(
                sceneRevision, frame.frameSequence(), levelEpoch, frame.resourceGeneration(),
                textures.toArray(TextureAsset[]::new),
                materials.toArray(MaterialAsset[]::new),
                Arrays.copyOf(activeMeshes, activeDrawCount),
                Arrays.copyOf(activeInstances, activeDrawCount)
        );
        return Result.ready(snapshot, resolved.size(), skipped, frame.retainedBytes());
    }

    void reset() {
        Arrays.fill(activeFingerprints, 0L);
        Arrays.fill(stagedFingerprints, 0L);
        Arrays.fill(activeMeshes, null);
        Arrays.fill(stagedMeshes, null);
        Arrays.fill(activeInstances, null);
        Arrays.fill(stagedInstances, null);
        activeResourceGeneration = 0L;
        sceneRevision = 0L;
        activeDrawCount = 0;
        anchorCameraX = 0.0D;
        anchorCameraY = 0.0D;
        anchorCameraZ = 0.0D;
        materialCompiler.reset();
    }

    static MeshAsset mesh(
            long meshId,
            RtPreparedGeometryDraw draw,
            long materialId,
            RtPreparedGeometryFrame frame
    ) {
        return mesh(meshId, new ResolvedDraw(draw, materialId), frame);
    }

    private static MeshAsset mesh(
            long meshId,
            ResolvedDraw resolved,
            RtPreparedGeometryFrame frame
    ) {
        return mesh(meshId, resolved, frame, new Placement(0.0D, 0.0D, 0.0D,
                AffineTransform.identity()), false, 0.0D, 0.0D, 0.0D);
    }

    private MeshAsset meshWithAnchor(
            long meshId,
            ResolvedDraw resolved,
            RtPreparedGeometryFrame frame,
            Placement placement
    ) {
        return mesh(meshId, resolved, frame, placement, true,
                anchorCameraX, anchorCameraY, anchorCameraZ);
    }

    private static MeshAsset mesh(
            long meshId,
            ResolvedDraw resolved,
            RtPreparedGeometryFrame frame,
            Placement placement,
            boolean normalize,
            double anchorX,
            double anchorY,
            double anchorZ
    ) {
        RtPreparedGeometryDraw draw = resolved.draw;
        RtVertexLayout layout = draw.layout();
        byte[] bytes = draw.ownedVertexBytes();
        ByteBuffer vertices = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder());
        int vertexCount = draw.vertexCount();
        float[] positions = new float[vertexCount * 3];
        float[] uvs = layout.uvOffset() < 0 ? null : new float[vertexCount * 2];
        float[] normals = layout.normalOffset() < 0 ? null : new float[vertexCount * 3];
        float[] lightmap = layout.lightOffset() < 0 ? null : new float[vertexCount * 2];
        int[] colors = layout.colorOffset() < 0 ? null : new int[vertexCount];
        float[] textureTransform = draw.ownedTextureTransform();
        for (int vertex = 0; vertex < vertexCount; vertex++) {
            int base = vertex * layout.stride();
            int position = vertex * 3;
            float rawX = vertices.getFloat(base + layout.positionOffset());
            float rawY = vertices.getFloat(base + layout.positionOffset() + 4);
            float rawZ = vertices.getFloat(base + layout.positionOffset() + 8);
            if (normalize) {
                // Camera-relative final vertices are converted to a stable local mesh. The first
                // vertex is the instance origin; camera/world coordinates never enter mesh bytes.
                int origin = layout.positionOffset();
                float originX = vertices.getFloat(origin);
                float originY = vertices.getFloat(origin + 4);
                float originZ = vertices.getFloat(origin + 8);
                positions[position] = rawX - originX;
                positions[position + 1] = rawY - originY;
                positions[position + 2] = rawZ - originZ;
            } else {
                positions[position] = world(rawX, frame.cameraX(), anchorX);
                positions[position + 1] = world(rawY, frame.cameraY(), anchorY);
                positions[position + 2] = world(rawZ, frame.cameraZ(), anchorZ);
            }
            if (uvs != null) {
                long uvBits = transformedUvBits(
                        vertices.getFloat(base + layout.uvOffset()),
                        vertices.getFloat(base + layout.uvOffset() + 4),
                        textureTransform
                );
                int offset = vertex * 2;
                uvs[offset] = Float.intBitsToFloat((int) (uvBits >>> 32));
                uvs[offset + 1] = Float.intBitsToFloat((int) uvBits);
            }
            if (normals != null) {
                int normal = vertex * 3;
                normals[normal] = snorm(vertices.get(base + layout.normalOffset()));
                normals[normal + 1] = snorm(vertices.get(base + layout.normalOffset() + 1));
                normals[normal + 2] = snorm(vertices.get(base + layout.normalOffset() + 2));
            }
            if (lightmap != null) {
                int light = vertex * 2;
                lightmap[light] = Short.toUnsignedInt(
                        vertices.getShort(base + layout.lightOffset())) / 256.0F;
                lightmap[light + 1] = Short.toUnsignedInt(
                        vertices.getShort(base + layout.lightOffset() + 2)) / 256.0F;
            }
            if (colors != null) {
                int color = base + layout.colorOffset();
                colors[vertex] = RtRgba8.fromComponents(
                        Byte.toUnsignedInt(vertices.get(color)),
                        Byte.toUnsignedInt(vertices.get(color + 1)),
                        Byte.toUnsignedInt(vertices.get(color + 2)),
                        Byte.toUnsignedInt(vertices.get(color + 3))
                );
            }
        }
        int[] indices = draw.ownedTriangleIndices().clone();
        long[] triangleMaterials = new long[indices.length / 3];
        Arrays.fill(triangleMaterials, resolved.materialId);
        MeshAsset.Builder builder = MeshAsset.builder(meshId, positions, indices, triangleMaterials);
        if (uvs != null) builder.textureCoordinates(uvs);
        if (normals != null) builder.normals(normals);
        if (lightmap != null) builder.lightmapCoordinates(lightmap);
        if (colors != null) builder.vertexColorsRgba8(colors);
        return builder.build();
    }

    private long fingerprint(ResolvedDraw resolved, RtPreparedGeometryFrame frame) {
        RtPreparedGeometryDraw draw = resolved.draw;
        RtVertexLayout layout = draw.layout();
        ByteBuffer vertices = ByteBuffer.wrap(draw.ownedVertexBytes()).order(ByteOrder.nativeOrder());
        float[] transform = draw.ownedTextureTransform();
        Placement placement = placement(draw, frame);
        long hash = mix(FNV_OFFSET, resolved.materialId);
        hash = mix(hash, draw.vertexCount());
        for (int vertex = 0; vertex < draw.vertexCount(); vertex++) {
            int base = vertex * layout.stride();
            int origin = layout.positionOffset();
            float originX = vertices.getFloat(origin);
            float originY = vertices.getFloat(origin + 4);
            float originZ = vertices.getFloat(origin + 8);
            hash = mix(hash, Float.floatToRawIntBits(
                    vertices.getFloat(base + layout.positionOffset()) - originX));
            hash = mix(hash, Float.floatToRawIntBits(
                    vertices.getFloat(base + layout.positionOffset() + 4) - originY));
            hash = mix(hash, Float.floatToRawIntBits(
                    vertices.getFloat(base + layout.positionOffset() + 8) - originZ));
            if (layout.uvOffset() >= 0) {
                long uvBits = transformedUvBits(
                        vertices.getFloat(base + layout.uvOffset()),
                        vertices.getFloat(base + layout.uvOffset() + 4), transform
                );
                hash = mix(hash, (int) (uvBits >>> 32));
                hash = mix(hash, (int) uvBits);
            }
            if (layout.colorOffset() >= 0) {
                hash = mix(hash, vertices.getInt(base + layout.colorOffset()));
            }
            if (layout.lightOffset() >= 0) {
                hash = mix(hash, vertices.getInt(base + layout.lightOffset()));
            }
            if (layout.normalOffset() >= 0) {
                hash = mix(hash, vertices.getInt(base + layout.normalOffset()));
            }
        }
        for (int index : draw.ownedTriangleIndices()) hash = mix(hash, index);
        return hash == 0L ? 1L : hash;
    }

    private AffineTransform anchorTransform() {
        return new AffineTransform(new float[]{
                1.0F, 0.0F, 0.0F, finiteFloat(anchorCameraX),
                0.0F, 1.0F, 0.0F, finiteFloat(anchorCameraY),
                0.0F, 0.0F, 1.0F, finiteFloat(anchorCameraZ)
        });
    }

    private Placement placement(RtPreparedGeometryDraw draw, RtPreparedGeometryFrame frame) {
        RtVertexLayout layout = draw.layout();
        ByteBuffer vertices = ByteBuffer.wrap(draw.ownedVertexBytes()).order(ByteOrder.nativeOrder());
        int base = layout.positionOffset();
        double x = anchored(vertices.getFloat(base), frame.cameraX(), anchorCameraX);
        double y = anchored(vertices.getFloat(base + 4), frame.cameraY(), anchorCameraY);
        double z = anchored(vertices.getFloat(base + 8), frame.cameraZ(), anchorCameraZ);
        return new Placement(x, y, z, new AffineTransform(new float[]{
                1.0F, 0.0F, 0.0F, finiteFloat(anchorCameraX + x),
                0.0F, 1.0F, 0.0F, finiteFloat(anchorCameraY + y),
                0.0F, 0.0F, 1.0F, finiteFloat(anchorCameraZ + z)
        }));
    }

    private static float world(float cameraRelative, double camera, double anchor) {
        return anchored(cameraRelative, camera, anchor);
    }

    private static float anchored(float cameraRelative, double camera, double anchor) {
        double value = cameraRelative + camera - anchor;
        if (!Double.isFinite(value) || value < -Float.MAX_VALUE || value > Float.MAX_VALUE) {
            throw new IllegalArgumentException("prepared world position is not finite");
        }
        return (float) value;
    }

    private static float finiteFloat(double value) {
        if (!Double.isFinite(value) || value < -Float.MAX_VALUE || value > Float.MAX_VALUE) {
            throw new IllegalArgumentException("prepared camera anchor is not representable");
        }
        return (float) value;
    }

    private static long transformedUvBits(float u, float v, float[] transform) {
        if (transform == null) return packFloats(u, v);
        float w = transform[3] * u + transform[7] * v + transform[15];
        if (!Float.isFinite(w) || w == 0.0F) {
            throw new IllegalArgumentException("prepared texture transform produced invalid W");
        }
        float inverseW = 1.0F / w;
        float transformedU = (transform[0] * u + transform[4] * v + transform[12]) * inverseW;
        float transformedV = (transform[1] * u + transform[5] * v + transform[13]) * inverseW;
        if (!Float.isFinite(transformedU) || !Float.isFinite(transformedV)) {
            throw new IllegalArgumentException("prepared texture transform is not finite");
        }
        return packFloats(transformedU, transformedV);
    }

    private static long packFloats(float first, float second) {
        return (long) Float.floatToRawIntBits(first) << 32
                | Integer.toUnsignedLong(Float.floatToRawIntBits(second));
    }

    private static float snorm(byte value) {
        return Math.max(-1.0F, value / 127.0F);
    }

    private static long mix(long hash, long value) {
        return (hash ^ value) * FNV_PRIME;
    }

    private record Placement(double x, double y, double z, AffineTransform transform) { }

    @Override
    public void close() {
        materialCompiler.close();
        Arrays.fill(activeFingerprints, 0L);
        Arrays.fill(stagedFingerprints, 0L);
        Arrays.fill(activeMeshes, null);
        Arrays.fill(stagedMeshes, null);
        Arrays.fill(activeInstances, null);
        Arrays.fill(stagedInstances, null);
        activeDrawCount = 0;
    }

    record Result(
            Status status,
            RtPreparedSceneSnapshot snapshot,
            int draws,
            int skipped,
            long capturedBytes,
            String detail
    ) {
        static Result ready(RtPreparedSceneSnapshot snapshot, int draws, int skipped, long bytes) {
            return new Result(Status.READY, snapshot, draws, skipped, bytes, "ready");
        }

        static Result unchanged(int draws, int skipped, long bytes) {
            return new Result(Status.UNCHANGED, null, draws, skipped, bytes, "unchanged");
        }

        static Result pending(int draws, int skipped, long bytes, String detail) {
            return new Result(Status.PENDING, null, draws, skipped, bytes, detail);
        }

        static Result blocked(String detail) {
            return new Result(Status.BLOCKED, null, 0, 0, 0L, detail);
        }
    }

    enum Status { READY, UNCHANGED, PENDING, BLOCKED }
    private record ResolvedDraw(RtPreparedGeometryDraw draw, long materialId) { }
}

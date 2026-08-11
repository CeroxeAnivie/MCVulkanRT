package top.ceroxe.mcvulkanrt.integration.transientstate;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.IntFunction;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.BlockPos;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSpriteDefinition;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;
import top.ceroxe.mcvulkanrt.integration.asset.RtStableAssetIdLedger;
import top.ceroxe.rt.renderer.api.AffineTransform;
import top.ceroxe.rt.renderer.api.FramePrimitiveBatch;
import top.ceroxe.rt.renderer.api.InstanceRenderState;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.PrimitiveInstance;
import top.ceroxe.rt.renderer.api.SurfaceOverlayState;
import top.ceroxe.rt.renderer.api.TextureAsset;

/**
 * Two-generation G12 owner for frame-replaced primitives and their persistent BLAS dependencies.
 *
 * <p>Only the accepted and currently prepared mesh sets are retained. A content hash narrows
 * lookup, but exact buffer comparison remains authoritative, so a collision cannot alias visual
 * data. Provider backpressure retains one immutable Prepared value without advancing history.</p>
 */
final class RtTransientFramePrimitiveCompiler {
    static final long BREAKING_BIT = 1L << RtTransientKind.BLOCK_BREAKING.ordinal();
    static final long SHADOW_BIT = 1L << RtTransientKind.ENTITY_SHADOW.ordinal();
    static final long MOVING_BLOCK_BIT = 1L << RtTransientKind.MOVING_BLOCK.ordinal();
    static final long KIND_MASK = BREAKING_BIT | SHADOW_BIT | MOVING_BLOCK_BIT;

    private static final long MAXIMUM_ACTIVE_MESH_BYTES = 256L << 20;
    private static final int MAXIMUM_ACTIVE_MESHES = 8_192;
    private static final int SHADOW_MESH_ORDINAL = 256;
    private static final int SHADOW_MATERIAL_ORDINAL = 256;
    private static final int BREAKING_MATERIAL_BASE_ORDINAL = 272;
    private static final int MOVING_MATERIAL_BASE_ORDINAL = 512;
    private static final int DYNAMIC_MESH_BASE_ORDINAL = 4_096;
    private static final float SURFACE_EQUAL_TOLERANCE = 0.01F;
    private static final ChunkSectionLayer[] CHUNK_SECTION_LAYERS = ChunkSectionLayer.values();

    private final RtShadowFramePrimitiveBuilder shadowBuilder =
            new RtShadowFramePrimitiveBuilder();
    private final RtMovingBlockFrameMeshBuilder movingBuilder =
            new RtMovingBlockFrameMeshBuilder();
    private final RtBreakingFrameMeshBuilder breakingBuilder =
            new RtBreakingFrameMeshBuilder();
    private final MaterialAsset[] breakingMaterials = new MaterialAsset[10];
    private final long[] breakingTextureIds = new long[breakingMaterials.length];
    private Map<Long, MaterialAsset> movingMaterials = Map.of();
    private Map<BreakingIdentity, MeshEntry> activeBreakingMeshes = Map.of();
    private Map<MovingIdentity, MeshEntry> activeMovingMeshes = Map.of();
    private Map<MovingIdentity, AffineTransform> submittedMovingHistory = Map.of();
    private final Long2ObjectOpenHashMap<HistoryUpdate> offeredHistory =
            new Long2ObjectOpenHashMap<>();
    private List<MeshEntry> activeMeshes = List.of();
    private Prepared prepared;
    private RtFramePrimitivePublication activePublication;
    private HistoryUpdate activeHistory = HistoryUpdate.EMPTY;
    private RtFramePrimitivePublication acceptedPublication;
    private HistoryUpdate acceptedHistory = HistoryUpdate.EMPTY;
    private long resourceGeneration;
    private long nextPublicationId = 1L;
    private int nextMeshOrdinal = DYNAMIC_MESH_BASE_ORDINAL;
    private long[] movingMaterialIds = new long[16];
    private boolean shadowMeshAccepted;
    private MaterialAsset cachedShadowMaterial;
    private long shadowTextureId;

    Prepared prepare(
            RtTransientFrameOwner owner,
            RtTransientGateSnapshot frame,
            RtAssetResourceGeneration resources,
            IntFunction<RtActorSpriteDefinition> spriteSource,
            long frameKindMask
    ) {
        if (prepared != null) throw new IllegalStateException("frame primitive batch already prepared");
        if ((frameKindMask & ~KIND_MASK) != 0L || resources.generation() != frame.resourceGeneration()) {
            throw new IllegalArgumentException("frame primitive preparation identity is invalid");
        }
        if (resourceGeneration != 0L && resourceGeneration != resources.generation()) {
            throw new IllegalStateException("frame primitive generation advanced before accepted reset");
        }
        if (nextPublicationId == Long.MAX_VALUE) {
            throw new IllegalStateException("frame primitive publication identity exhausted");
        }
        resourceGeneration = resources.generation();

        ArrayList<TextureAsset> textures = new ArrayList<>();
        ArrayList<MaterialAsset> materials = new ArrayList<>();
        ArrayList<MeshAsset> newMeshes = new ArrayList<>();
        ArrayList<PrimitiveInstance> primitives = new ArrayList<>();
        ArrayList<MeshEntry> nextMeshes = new ArrayList<>();
        IdentityHashMap<MeshEntry, Boolean> nextMeshSet = new IdentityHashMap<>();
        HashMap<Long, ArrayList<MeshEntry>> lookup = index(activeMeshes);
        HashMap<BreakingIdentity, MeshEntry> nextBreakingMeshes = new HashMap<>();
        HashMap<MovingIdentity, MeshEntry> nextMovingMeshes = new HashMap<>();
        HashMap<MovingIdentity, AffineTransform> nextHistory = new HashMap<>();
        HashMap<Long, MaterialAsset> stagedMovingMaterials = new HashMap<>();
        int[] stagedNextMeshOrdinal = {nextMeshOrdinal};

        boolean stagesShadowMesh = false;
        if ((frameKindMask & SHADOW_BIT) != 0L) {
            TextureAsset shadowTexture = requireTexture(resources.entityShadowTexture(), "shadow");
            MaterialAsset shadowMaterial = shadowMaterial(shadowTexture);
            textures.add(shadowTexture);
            materials.add(shadowMaterial);
            long shadowMeshId = RtStableAssetIdLedger.transientMesh(SHADOW_MESH_ORDINAL);
            if (!shadowMeshAccepted) {
                newMeshes.add(shadowBuilder.mesh(shadowMeshId, shadowMaterial.id()));
                stagesShadowMesh = true;
            }
            RtShadowPayloadBuffer shadows = owner.shadowBuffer();
            for (int index = 0; index < shadows.size(); index++) {
                PrimitiveInstance primitive = shadowBuilder.primitive(
                        shadows, index, shadowMeshId,
                        owner.frameCameraX(), owner.frameCameraY(), owner.frameCameraZ()
                );
                if (primitive != null) primitives.add(primitive);
            }
        }

        if ((frameKindMask & BREAKING_BIT) != 0L) {
            RtBlockBreakingPayloadBuffer breaking = owner.blockBreakingBuffer();
            for (int index = 0; index < breaking.size(); index++) {
                int progress = breaking.progress(index);
                TextureAsset texture = requireTexture(resources.breakingTexture(progress), "breaking");
                MaterialAsset material = breakingMaterial(progress, texture);
                textures.add(texture);
                materials.add(material);
                BreakingIdentity identity = new BreakingIdentity(
                        breaking.blockStateId(index), breaking.modelSeed(index), material.id()
                );
                MeshEntry mesh = nextBreakingMeshes.get(identity);
                if (mesh == null) mesh = activeBreakingMeshes.get(identity);
                if (mesh == null) {
                    RtFramePrimitiveGeometry geometry = breakingBuilder.build(
                            resources, identity.blockStateId, identity.modelSeed, identity.materialId
                    );
                    mesh = resolveMesh(
                            geometry, lookup, nextMeshes, nextMeshSet, newMeshes,
                            stagedNextMeshOrdinal
                    );
                } else {
                    retain(mesh, nextMeshes, nextMeshSet);
                }
                nextBreakingMeshes.put(identity, mesh);
                long packed = breaking.blockPosition(index);
                float x = BlockPos.getX(packed) + breaking.offset(index, 0);
                float y = BlockPos.getY(packed) + breaking.offset(index, 1);
                float z = BlockPos.getZ(packed) + breaking.offset(index, 2);
                primitives.add(PrimitiveInstance.builder(mesh.mesh.id())
                        .transform(RtFramePrimitiveTransforms.translation(x, y, z))
                        .castsShadow(false)
                        .renderState(InstanceRenderState.builder()
                                .surfaceMask(0)
                                .overlayReceiverMask(-1)
                                .build())
                        .build());
            }
        }

        if ((frameKindMask & MOVING_BLOCK_BIT) != 0L) {
            RtMovingBlockPayloadBuffer moving = owner.movingBlockBuffer();
            for (int block = 0; block < moving.size(); block++) {
                MovingIdentity identity = MovingIdentity.from(moving, block);
                if (nextMovingMeshes.containsKey(identity)) {
                    throw new IllegalArgumentException("duplicate moving-block motion identity");
                }
                int firstQuad = moving.firstQuad(block);
                int quadCount = moving.quadCount(block);
                ensureMovingMaterialCapacity(quadCount);
                long[] materialIds = movingMaterialIds;
                for (int localQuad = 0; localQuad < quadCount; localQuad++) {
                    int quad = firstQuad + localQuad;
                    int spriteId = moving.spriteId(quad);
                    RtActorSpriteDefinition sprite = Objects.requireNonNull(
                            spriteSource.apply(spriteId), "moving-block sprite"
                    );
                    if (sprite.resourceGeneration() != resourceGeneration) {
                        throw new IllegalArgumentException("moving-block sprite generation is stale");
                    }
                    TextureAsset texture = requireTexture(
                            resources.textureByLogicalKey(sprite.logicalTextureKey()), "moving-block"
                    );
                    MaterialAsset material = movingMaterial(
                            spriteId, moving.layer(quad), texture, stagedMovingMaterials
                    );
                    textures.add(texture);
                    materials.add(material);
                    materialIds[localQuad] = material.id();
                }
                MeshEntry mesh = activeMovingMeshes.get(identity);
                if (mesh != null
                        && movingBuilder.contentEquals(moving, block, materialIds, mesh.mesh)) {
                    retain(mesh, nextMeshes, nextMeshSet);
                } else {
                    RtFramePrimitiveGeometry geometry = movingBuilder.build(moving, block, materialIds);
                    mesh = resolveMesh(
                            geometry, lookup, nextMeshes, nextMeshSet, newMeshes,
                            stagedNextMeshOrdinal
                    );
                }
                nextMovingMeshes.put(identity, mesh);
                AffineTransform current = RtFramePrimitiveTransforms.movingBlock(
                        moving, block,
                        owner.frameCameraX(), owner.frameCameraY(), owner.frameCameraZ()
                );
                AffineTransform previous = submittedMovingHistory.getOrDefault(identity, current);
                primitives.add(PrimitiveInstance.builder(mesh.mesh.id())
                        .transform(current)
                        .previousTransform(previous)
                        .castsShadow(true)
                        .build());
                nextHistory.put(identity, current);
            }
        }

        long retainedBytes = 0L;
        for (MeshEntry mesh : nextMeshes) retainedBytes = Math.addExact(retainedBytes, mesh.bytes);
        if (nextMeshes.size() > MAXIMUM_ACTIVE_MESHES
                || retainedBytes > MAXIMUM_ACTIVE_MESH_BYTES) {
            throw new IllegalArgumentException("frame primitive mesh residency bound exceeded");
        }
        ArrayList<Long> removals = new ArrayList<>();
        for (MeshEntry mesh : activeMeshes) {
            if (!nextMeshSet.containsKey(mesh)) removals.add(mesh.mesh.id());
        }
        FramePrimitiveBatch batch = primitives.isEmpty()
                ? FramePrimitiveBatch.empty() : FramePrimitiveBatch.of(primitives);
        Map<Long, MaterialAsset> nextMovingMaterials = movingMaterials;
        if (!stagedMovingMaterials.isEmpty()) {
            HashMap<Long, MaterialAsset> merged = new HashMap<>(movingMaterials);
            merged.putAll(stagedMovingMaterials);
            nextMovingMaterials = Map.copyOf(merged);
        }
        RtFramePrimitivePublication publication = new RtFramePrimitivePublication(
                nextPublicationId, frame.environmentRevision(), resourceGeneration, batch
        );
        prepared = new Prepared(
                frame.environmentRevision(), frame.environmentLevelEpoch(), resourceGeneration,
                frameKindMask, batch, List.copyOf(textures), List.copyOf(materials),
                List.copyOf(newMeshes), removals.stream().mapToLong(Long::longValue).toArray(),
                List.copyOf(nextMeshes), stagesShadowMesh,
                Map.copyOf(nextBreakingMeshes), Map.copyOf(nextMovingMeshes),
                new HistoryUpdate(Map.copyOf(nextHistory)), nextMovingMaterials,
                stagedNextMeshOrdinal[0], publication
        );
        return prepared;
    }

    void acceptPrepared(long environmentRevision) {
        if (prepared == null || prepared.environmentRevision != environmentRevision) {
            throw new IllegalStateException("frame primitive prepared acceptance diverged");
        }
        Prepared accepted = prepared;
        activeMeshes = accepted.nextMeshes;
        activeBreakingMeshes = accepted.nextBreakingMeshes;
        activeMovingMeshes = accepted.nextMovingMeshes;
        if (accepted.stagesShadowMesh) shadowMeshAccepted = true;
        movingMaterials = accepted.nextMovingMaterials;
        nextMeshOrdinal = accepted.nextMeshOrdinal;
        activePublication = accepted.publication;
        activeHistory = accepted.history;
        nextPublicationId++;
        prepared = null;
    }

    /** Commits and pins one exact prepared publication without exposing a half-accepted state. */
    void acceptPreparedAndPin(long environmentRevision) {
        if (!canAcceptPreparedAndPin(environmentRevision)) {
            throw new IllegalStateException("frame primitive prepared pin diverged");
        }
        acceptPrepared(environmentRevision);
        acceptedPublication = activePublication;
        acceptedHistory = activeHistory;
    }

    boolean canAcceptPrepared(long environmentRevision) {
        return prepared != null && prepared.environmentRevision == environmentRevision;
    }

    boolean canAcceptPreparedAndPin(long environmentRevision) {
        return canAcceptPrepared(environmentRevision)
                && prepared.publication != null
                && prepared.publication.environmentRevision() == environmentRevision;
    }

    void discardPrepared() {
        prepared = null;
    }

    void acceptWithoutScene(long environmentRevision) {
        acceptPrepared(environmentRevision);
    }

    RtFramePrimitivePublication publication(long environmentRevision) {
        RtFramePrimitivePublication publication = acceptedPublication != null
                && acceptedPublication.environmentRevision() == environmentRevision
                ? acceptedPublication : activePublication;
        if (publication == null || publication.environmentRevision() != environmentRevision) {
            return null;
        }
        HistoryUpdate history = publication == acceptedPublication ? acceptedHistory : activeHistory;
        offeredHistory.putIfAbsent(publication.publicationId(), history);
        return publication;
    }

    boolean pinAcceptedPublication(long environmentRevision) {
        if (activePublication == null
                || activePublication.environmentRevision() != environmentRevision) return false;
        acceptedPublication = activePublication;
        acceptedHistory = activeHistory;
        return true;
    }

    void submitted(long publicationId) {
        HistoryUpdate history = offeredHistory.remove(publicationId);
        if (history == null) return;
        submittedMovingHistory = history.transforms;
    }

    void discarded(long publicationId) {
        offeredHistory.remove(publicationId);
    }

    RtFramePrimitiveCompilerSnapshot snapshot() {
        long activeMeshBytes = 0L;
        for (MeshEntry mesh : activeMeshes) {
            activeMeshBytes = Math.addExact(activeMeshBytes, mesh.bytes);
        }
        return new RtFramePrimitiveCompilerSnapshot(
                resourceGeneration, activeMeshes.size(), activeMeshBytes,
                MAXIMUM_ACTIVE_MESHES, MAXIMUM_ACTIVE_MESH_BYTES,
                movingMaterials.size(), submittedMovingHistory.size(), offeredHistory.size(),
                prepared != null, activePublication == null ? 0L : activePublication.publicationId(),
                nextPublicationId, shadowMeshAccepted
        );
    }

    void reset(long generation) {
        resourceGeneration = generation;
        activeMeshes = List.of();
        activeBreakingMeshes = Map.of();
        activeMovingMeshes = Map.of();
        prepared = null;
        activePublication = null;
        activeHistory = HistoryUpdate.EMPTY;
        acceptedPublication = null;
        acceptedHistory = HistoryUpdate.EMPTY;
        offeredHistory.clear();
        submittedMovingHistory = Map.of();
        movingMaterials = Map.of();
        cachedShadowMaterial = null;
        shadowTextureId = 0L;
        Arrays.fill(breakingMaterials, null);
        Arrays.fill(breakingTextureIds, 0L);
        shadowMeshAccepted = false;
        nextMeshOrdinal = DYNAMIC_MESH_BASE_ORDINAL;
    }

    private MeshEntry resolveMesh(
            RtFramePrimitiveGeometry geometry,
            HashMap<Long, ArrayList<MeshEntry>> lookup,
            ArrayList<MeshEntry> nextMeshes,
            IdentityHashMap<MeshEntry, Boolean> nextMeshSet,
            ArrayList<MeshAsset> newMeshes,
            int[] stagedNextMeshOrdinal
    ) {
        ArrayList<MeshEntry> bucket = lookup.get(geometry.fingerprint);
        if (bucket != null) {
            for (MeshEntry candidate : bucket) {
                if (geometry.contentEquals(candidate.mesh)) {
                    if (nextMeshSet.put(candidate, Boolean.TRUE) == null) nextMeshes.add(candidate);
                    return candidate;
                }
            }
        }
        if (stagedNextMeshOrdinal[0] >= 1 << 20) {
            throw new IllegalStateException("frame primitive mesh identity space exhausted");
        }
        MeshAsset mesh = geometry.build(RtStableAssetIdLedger.transientMesh(
                stagedNextMeshOrdinal[0]++
        ));
        MeshEntry entry = new MeshEntry(mesh, geometry.fingerprint, geometry.retainedBytes);
        lookup.computeIfAbsent(geometry.fingerprint, ignored -> new ArrayList<>()).add(entry);
        nextMeshSet.put(entry, Boolean.TRUE);
        nextMeshes.add(entry);
        newMeshes.add(mesh);
        return entry;
    }

    private static void retain(
            MeshEntry mesh,
            ArrayList<MeshEntry> nextMeshes,
            IdentityHashMap<MeshEntry, Boolean> nextMeshSet
    ) {
        if (nextMeshSet.put(mesh, Boolean.TRUE) == null) nextMeshes.add(mesh);
    }

    private static HashMap<Long, ArrayList<MeshEntry>> index(List<MeshEntry> meshes) {
        HashMap<Long, ArrayList<MeshEntry>> result = new HashMap<>();
        for (MeshEntry mesh : meshes) {
            result.computeIfAbsent(mesh.fingerprint, ignored -> new ArrayList<>()).add(mesh);
        }
        return result;
    }

    private void ensureMovingMaterialCapacity(int required) {
        if (required <= movingMaterialIds.length) return;
        int capacity = movingMaterialIds.length;
        while (capacity < required) capacity = Math.multiplyExact(capacity, 2);
        movingMaterialIds = Arrays.copyOf(movingMaterialIds, capacity);
    }

    private static TextureAsset requireTexture(TextureAsset texture, String kind) {
        if (texture == null) throw new IllegalArgumentException(kind + " texture is unavailable");
        return texture;
    }

    private MaterialAsset shadowMaterial(TextureAsset texture) {
        if (cachedShadowMaterial != null) {
            if (shadowTextureId != texture.id()) {
                throw new IllegalStateException("shadow texture changed inside a resource generation");
            }
            return cachedShadowMaterial;
        }
        shadowTextureId = texture.id();
        cachedShadowMaterial = MaterialAsset.builder(
                        RtStableAssetIdLedger.transientMaterial(SHADOW_MATERIAL_ORDINAL)
                )
                .baseColorTexture(texture)
                .blendMode(MaterialAsset.BlendMode.TRANSLUCENT)
                .doubleSided(true)
                .shadingModel(MaterialAsset.ShadingModel.UNLIT)
                .surfaceOverlay(SurfaceOverlayState.depthEqual(SURFACE_EQUAL_TOLERANCE))
                .build();
        return cachedShadowMaterial;
    }

    private MaterialAsset breakingMaterial(int progress, TextureAsset texture) {
        if (progress < 0 || progress >= breakingMaterials.length) {
            throw new IllegalArgumentException("breaking progress is outside the vanilla range");
        }
        MaterialAsset cached = breakingMaterials[progress];
        if (cached != null) {
            if (breakingTextureIds[progress] != texture.id()) {
                throw new IllegalStateException(
                        "breaking texture changed inside a resource generation");
            }
            return cached;
        }
        MaterialAsset material = MaterialAsset.builder(RtStableAssetIdLedger.transientMaterial(
                        BREAKING_MATERIAL_BASE_ORDINAL + progress
                ))
                .baseColorTexture(texture)
                .blendMode(MaterialAsset.BlendMode.TRANSLUCENT)
                .doubleSided(true)
                .shadingModel(MaterialAsset.ShadingModel.UNLIT)
                .surfaceOverlay(SurfaceOverlayState.depthBias(
                        SURFACE_EQUAL_TOLERANCE,
                        SurfaceOverlayState.CompositionMode.MULTIPLY
                ))
                .build();
        breakingTextureIds[progress] = texture.id();
        breakingMaterials[progress] = material;
        return material;
    }

    private MaterialAsset movingMaterial(
            int spriteId,
            int layerOrdinal,
            TextureAsset texture,
            HashMap<Long, MaterialAsset> staged
    ) {
        if (layerOrdinal < 0 || layerOrdinal >= CHUNK_SECTION_LAYERS.length) {
            throw new IllegalArgumentException("moving-block layer is invalid");
        }
        long key = Integer.toUnsignedLong(spriteId) << 2 | layerOrdinal;
        MaterialAsset existing = movingMaterials.get(key);
        if (existing != null) return existing;
        existing = staged.get(key);
        if (existing != null) return existing;
        int ordinal = Math.addExact(
                MOVING_MATERIAL_BASE_ORDINAL,
                Math.addExact(movingMaterials.size(), staged.size())
        );
        MaterialAsset.Builder builder = MaterialAsset.builder(
                        RtStableAssetIdLedger.transientMaterial(ordinal)
                )
                .baseColorTexture(texture)
                .shadingModel(MaterialAsset.ShadingModel.LIGHTMAP_MODULATED);
        switch (CHUNK_SECTION_LAYERS[layerOrdinal]) {
            case SOLID -> builder.blendMode(MaterialAsset.BlendMode.OPAQUE);
            case CUTOUT -> builder.blendMode(MaterialAsset.BlendMode.MASKED).alphaCutoff(0.5F);
            case TRANSLUCENT -> builder.blendMode(MaterialAsset.BlendMode.TRANSLUCENT);
        }
        MaterialAsset material = builder.build();
        staged.put(key, material);
        return material;
    }

    record Prepared(
            long environmentRevision,
            long environmentLevelEpoch,
            long resourceGeneration,
            long mappedKindMask,
            FramePrimitiveBatch batch,
            List<TextureAsset> textures,
            List<MaterialAsset> materials,
            List<MeshAsset> newMeshes,
            long[] removedMeshIds,
            List<MeshEntry> nextMeshes,
            boolean stagesShadowMesh,
            Map<BreakingIdentity, MeshEntry> nextBreakingMeshes,
            Map<MovingIdentity, MeshEntry> nextMovingMeshes,
            HistoryUpdate history,
            Map<Long, MaterialAsset> nextMovingMaterials,
            int nextMeshOrdinal,
            RtFramePrimitivePublication publication
    ) {
        void appendTo(
                RtTransientSceneAssetAccumulator assets,
                LongOpenHashSet acceptedTextures,
                LongOpenHashSet acceptedMaterials
        ) {
            for (TextureAsset texture : textures) assets.addTexture(texture, acceptedTextures);
            for (MaterialAsset material : materials) assets.addMaterial(material, acceptedMaterials);
            for (MeshAsset mesh : newMeshes) assets.addMesh(mesh);
            for (long meshId : removedMeshIds) assets.removeMesh(meshId);
        }
    }

    private record MeshEntry(MeshAsset mesh, long fingerprint, long bytes) {
    }

    /** Exact frozen-model inputs; valid only inside one accepted resource generation. */
    private record BreakingIdentity(int blockStateId, long modelSeed, long materialId) {
    }

    private record MovingIdentity(
            RtMovingBlockOwnerKind ownerKind,
            long ownerKey,
            long ownerPartKey,
            long seedPosition,
            int blockStateId
    ) {
        static MovingIdentity from(RtMovingBlockPayloadBuffer source, int index) {
            RtMovingBlockOwnerKind kind = source.ownerKind(index);
            // Entity identity remains stable while a falling block crosses block boundaries.
            // A piston block entity can submit both head and base, so its part position is also
            // required to disambiguate two primitives owned by the same block entity.
            long partKey = kind == RtMovingBlockOwnerKind.BLOCK_ENTITY
                    ? source.blockPosition(index) : 0L;
            return new MovingIdentity(
                    kind, source.ownerKey(index), partKey,
                    source.seedPosition(index), source.blockStateId(index)
            );
        }
    }

    private record HistoryUpdate(Map<MovingIdentity, AffineTransform> transforms) {
        private static final HistoryUpdate EMPTY = new HistoryUpdate(Map.of());
    }
}

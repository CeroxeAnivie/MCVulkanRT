package top.ceroxe.mcvulkanrt.integration.transientstate;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.IntFunction;
import java.util.function.Supplier;
import top.ceroxe.mcvulkanrt.integration.actor.MinecraftActorSpriteCapture;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSpriteDefinition;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceCatalog;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;
import top.ceroxe.mcvulkanrt.integration.asset.RtStableAssetIdLedger;
import top.ceroxe.rt.renderer.api.AffineTransform;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.SceneInstance;
import top.ceroxe.rt.renderer.api.TextureAsset;

/**
 * G12 frame-replaced transient compiler.
 *
 * <p>The compiler never publishes a partial frame. Every kind present in the exact G11 frame must
 * map successfully before one immutable delta is exposed to the scene assembler. Provider
 * backpressure retains that delta verbatim until acceptance; newer frames remain fail-closed.</p>
 */
public final class RtTransientSceneCompiler implements AutoCloseable {
    private static final long PARTICLE_KIND_BIT = 1L << RtTransientKind.PARTICLE_QUAD.ordinal();
    private static final long FIRE_KIND_BIT = 1L << RtTransientKind.ENTITY_FIRE.ordinal();
    private static final long WEATHER_KIND_BIT = 1L << RtTransientKind.WEATHER_COLUMN.ordinal();
    private static final long WORLD_BORDER_KIND_BIT =
            1L << RtTransientKind.WORLD_BORDER.ordinal();
    private static final long LEASH_KIND_BIT = 1L << RtTransientKind.ENTITY_LEASH.ordinal();
    private static final long TRANSACTION_MAPPED_KIND_MASK =
            PARTICLE_KIND_BIT | FIRE_KIND_BIT | WEATHER_KIND_BIT | WORLD_BORDER_KIND_BIT
                    | LEASH_KIND_BIT;
    private static final long CURRENTLY_MAPPED_KIND_MASK = TRANSACTION_MAPPED_KIND_MASK
            | RtTransientFramePrimitiveCompiler.KIND_MASK;
    private static final long PARTICLE_MESH_ID = RtStableAssetIdLedger.transientMesh(1);
    private static final long PARTICLE_INSTANCE_ID = RtStableAssetIdLedger.transientInstance(1);
    private static final long FIRE_MESH_ID = RtStableAssetIdLedger.transientMesh(2);
    private static final long FIRE_INSTANCE_ID = RtStableAssetIdLedger.transientInstance(2);
    private static final long WEATHER_MESH_ID = RtStableAssetIdLedger.transientMesh(3);
    private static final long WEATHER_INSTANCE_ID = RtStableAssetIdLedger.transientInstance(3);
    private static final long WORLD_BORDER_MESH_ID = RtStableAssetIdLedger.transientMesh(4);
    private static final long WORLD_BORDER_INSTANCE_ID = RtStableAssetIdLedger.transientInstance(4);
    private static final long LEASH_MESH_ID = RtStableAssetIdLedger.transientMesh(5);
    private static final long LEASH_INSTANCE_ID = RtStableAssetIdLedger.transientInstance(5);
    private static final long FIRE0_MATERIAL_KEY = Long.MIN_VALUE;
    private static final long FIRE1_MATERIAL_KEY = Long.MIN_VALUE + 1L;
    private static final long RAIN_MATERIAL_KEY = Long.MIN_VALUE + 2L;
    private static final long SNOW_MATERIAL_KEY = Long.MIN_VALUE + 3L;
    private static final long WORLD_BORDER_MATERIAL_KEY = Long.MIN_VALUE + 4L;
    private static final long LEASH_MATERIAL_KEY = Long.MIN_VALUE + 5L;
    private static final String FIRE0_TEXTURE_KEY =
            "minecraft:textures/atlas/blocks.png\0minecraft:block/fire_0";
    private static final String FIRE1_TEXTURE_KEY =
            "minecraft:textures/atlas/blocks.png\0minecraft:block/fire_1";
    private static final String RAIN_TEXTURE_KEY = "minecraft:textures/environment/rain.png";
    private static final String SNOW_TEXTURE_KEY = "minecraft:textures/environment/snow.png";
    private static final String WORLD_BORDER_TEXTURE_KEY = "minecraft:textures/misc/forcefield.png";

    private final Supplier<RtAssetResourceGeneration> resourceSource;
    private final IntFunction<RtActorSpriteDefinition> spriteSource;
    private final RtTransientParticleMeshBuilder particleMeshBuilder =
            new RtTransientParticleMeshBuilder();
    private final RtTransientFireMeshBuilder fireMeshBuilder = new RtTransientFireMeshBuilder();
    private final RtTransientWeatherMeshBuilder weatherMeshBuilder =
            new RtTransientWeatherMeshBuilder();
    private final RtTransientWorldBorderMeshBuilder worldBorderMeshBuilder =
            new RtTransientWorldBorderMeshBuilder();
    private final RtTransientLeashMeshBuilder leashMeshBuilder =
            new RtTransientLeashMeshBuilder();
    private final RtTransientSceneAssetAccumulator assets =
            new RtTransientSceneAssetAccumulator();
    private final RtTransientHostPreparation hostPreparation =
            new RtTransientHostPreparation();
    private final RtTransientFramePrimitiveCompiler framePrimitiveCompiler =
            new RtTransientFramePrimitiveCompiler();
    private Long2ObjectOpenHashMap<MaterialAsset> materials =
            new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<MaterialAsset> stagedMaterials =
            new Long2ObjectOpenHashMap<>();
    private Long2ObjectOpenHashMap<MaterialAsset> preparedMaterialState;
    private final LongOpenHashSet acceptedTextureIds = new LongOpenHashSet();
    private final LongOpenHashSet acceptedMaterialIds = new LongOpenHashSet();

    private long resourceGeneration;
    /** Last immutable delta which crossed the local acceptance boundary. */
    private RtTransientSceneDelta lastAcceptedDelta;
    private long[] particleMaterialIds = new long[16];
    private RtTransientSceneDelta prepared;
    private long blockerKindMask;
    private long lastEnvironmentRevision;
    private long lastEnvironmentLevelEpoch;
    private long framesOffered;
    private long framesReady;
    private long framesNoChanges;
    private long framesPendingTexture;
    private long framesBlocked;
    private long meshUpserts;
    private long instanceUpserts;
    private long meshRemovals;
    private long instanceRemovals;
    private long acceptedBatches;
    private boolean activeParticleMesh;
    private boolean activeFireMesh;
    private boolean activeWeatherMesh;
    private boolean activeWorldBorderMesh;
    private boolean activeLeashMesh;
    private boolean closed;
    private RtTransientSceneCompilerStatus lastStatus =
            RtTransientSceneCompilerStatus.NO_CHANGES;

    public RtTransientSceneCompiler() {
        this(RtAssetResourceCatalog::current, MinecraftActorSpriteCapture::definition);
    }

    RtTransientSceneCompiler(
            Supplier<RtAssetResourceGeneration> resourceSource,
            IntFunction<RtActorSpriteDefinition> spriteSource
    ) {
        this.resourceSource = Objects.requireNonNull(resourceSource, "resourceSource");
        this.spriteSource = Objects.requireNonNull(spriteSource, "spriteSource");
    }

    public boolean publish(RtTransientFrameOwner owner, RtTransientGateSnapshot frame) {
        hostPreparation.beginFrameObservation();
        if (closed) return finish(RtTransientSceneCompilerStatus.CLOSED, frame, 0L, false);
        framesOffered++;
        if (prepared != null) {
            return finish(
                    RtTransientSceneCompilerStatus.PENDING_ACCEPTANCE,
                    frame, frame.payloadKindMask(), false
            );
        }
        if (!validFrame(frame)) {
            framesBlocked++;
            return finish(
                    RtTransientSceneCompilerStatus.INVALID_FRAME,
                    frame, frame.payloadKindMask(), false
            );
        }
        long inputMask = frame.payloadKindMask();
        long transactionMask = inputMask & TRANSACTION_MAPPED_KIND_MASK;
        long framePrimitiveMask = inputMask & RtTransientFramePrimitiveCompiler.KIND_MASK;
        long unsupported = inputMask & RtTransientKind.replacementKindMask()
                & ~CURRENTLY_MAPPED_KIND_MASK;
        if (unsupported != 0L) {
            framesBlocked++;
            return finish(RtTransientSceneCompilerStatus.BLOCKED_FEATURE, frame, unsupported, false);
        }
        if (!activateGeneration(frame.resourceGeneration())) {
            framesBlocked++;
            return finish(
                    RtTransientSceneCompilerStatus.STALE_GENERATION,
                    frame, inputMask, false
            );
        }
        RtAssetResourceGeneration resources;
        try {
            resources = resourceSource.get();
        } catch (RuntimeException sourceFailure) {
            framesBlocked++;
            return finish(RtTransientSceneCompilerStatus.INVALID_FRAME, frame, inputMask, false);
        }
        if (framePrimitiveMask == 0L && (resources == null || !resources.available()
                || resources.generation() != resourceGeneration)) {
            framesBlocked++;
            return finish(
                    RtTransientSceneCompilerStatus.STALE_GENERATION,
                    frame, inputMask, false
            );
        }
        if (framePrimitiveMask != 0L) {
            RtTransientHostPreparationResult result = hostPreparation.prepare(
                    owner, frame, resources, spriteSource, framePrimitiveMask
            );
            if (result != RtTransientHostPreparationResult.READY) {
                framesBlocked++;
                if (result == RtTransientHostPreparationResult.BLOCKED_TEXTURE) {
                    framesPendingTexture++;
                    return finish(RtTransientSceneCompilerStatus.BLOCKED_TEXTURE,
                            frame, hostPreparation.failureKindMask(), false);
                }
                return finish(
                        result == RtTransientHostPreparationResult.STALE_GENERATION
                                ? RtTransientSceneCompilerStatus.STALE_GENERATION
                                : RtTransientSceneCompilerStatus.INVALID_FRAME,
                        frame, hostPreparation.failureKindMask(), false
                );
            }
        }
        final RtTransientFramePrimitiveCompiler.Prepared framePrimitives;
        try {
            framePrimitives = framePrimitiveCompiler.prepare(
                    owner, frame, resources, spriteSource, framePrimitiveMask
            );
        } catch (RuntimeException invalid) {
            framesBlocked++;
            if (invalid.getMessage() != null && invalid.getMessage().contains("texture")) {
                framesPendingTexture++;
                return finish(RtTransientSceneCompilerStatus.BLOCKED_TEXTURE,
                        frame, framePrimitiveMask, false);
            }
            return finish(RtTransientSceneCompilerStatus.INVALID_FRAME,
                    frame, framePrimitiveMask, false);
        }
        if (transactionMask == 0L) return publishEmpty(frame, framePrimitives);
        return publishMapped(owner, frame, transactionMask, resources, framePrimitives);
    }

    public RtTransientSceneDelta preparedDelta() {
        return prepared;
    }

    /**
     * Returns the last complete delta known to this compiler. A blocked or not-yet-published
     * frame returns null; callers must never infer a valid revision from an absent delta.
     */
    public RtTransientSceneDelta currentDelta() {
        return lastAcceptedDelta;
    }

    public RtTransientSceneCompilerStatus lastStatus() {
        return lastStatus;
    }

    public long blockerKindMask() {
        return blockerKindMask;
    }

    public RtFramePrimitivePublication framePrimitivePublication(long environmentRevision) {
        return framePrimitiveCompiler.publication(environmentRevision);
    }

    public boolean pinAcceptedFramePrimitivePublication(long environmentRevision) {
        return framePrimitiveCompiler.pinAcceptedPublication(environmentRevision);
    }

    public void framePrimitiveSubmitted(long publicationId) {
        framePrimitiveCompiler.submitted(publicationId);
    }

    public void framePrimitiveDiscarded(long publicationId) {
        framePrimitiveCompiler.discarded(publicationId);
    }

    /**
     * Compile-time transaction coverage. Keeping this beside the actual admission mask prevents
     * diagnostics from drifting away from the code which rejects unsupported frame kinds.
     */
    static long mappedKindMask() {
        return CURRENTLY_MAPPED_KIND_MASK;
    }

    public RtTransientSceneCompilerSnapshot snapshot() {
        return new RtTransientSceneCompilerSnapshot(
                lastStatus, resourceGeneration, lastEnvironmentRevision,
                lastEnvironmentLevelEpoch, blockerKindMask,
                framesOffered, framesReady, framesNoChanges, framesPendingTexture,
                framesBlocked, meshUpserts, instanceUpserts, meshRemovals,
                instanceRemovals, acceptedBatches, prepared != null,
                activeParticleMesh, activeFireMesh, activeWeatherMesh,
                activeWorldBorderMesh, activeLeashMesh, hostPreparation.snapshot(),
                framePrimitiveCompiler.snapshot(), closed
        );
    }

    public boolean canAcceptPrepared(long environmentRevision) {
        return !closed && prepared != null
                && preparedMaterialState != null
                && prepared.environmentRevision() == environmentRevision
                && framePrimitiveCompiler.canAcceptPrepared(environmentRevision);
    }

    public boolean canAcceptPreparedAndPinFramePrimitivePublication(long environmentRevision) {
        return !closed && prepared != null
                && preparedMaterialState != null
                && prepared.environmentRevision() == environmentRevision
                && framePrimitiveCompiler.canAcceptPreparedAndPin(environmentRevision);
    }

    public boolean acceptPrepared(long environmentRevision) {
        return acceptPrepared(environmentRevision, false);
    }

    /** Accepts the persistent delta and its exact frame primitive publication as one unit. */
    public boolean acceptPreparedAndPinFramePrimitivePublication(long environmentRevision) {
        return acceptPrepared(environmentRevision, true);
    }

    private boolean acceptPrepared(long environmentRevision, boolean pinFramePrimitive) {
        boolean acceptable = pinFramePrimitive
                ? canAcceptPreparedAndPinFramePrimitivePublication(environmentRevision)
                : canAcceptPrepared(environmentRevision);
        if (!acceptable) return false;
        RtTransientSceneDelta accepted = prepared;
        // Frame-primitive acceptance is prebuilt and assignment-only. Commit it before updating
        // the auxiliary dedup ledgers so no validation/publication exception can leave half state.
        if (pinFramePrimitive) {
            framePrimitiveCompiler.acceptPreparedAndPin(environmentRevision);
        } else {
            framePrimitiveCompiler.acceptPrepared(environmentRevision);
        }
        materials = preparedMaterialState;
        preparedMaterialState = null;
        for (int index = 0; index < accepted.textureCount(); index++) {
            acceptedTextureIds.add(accepted.texture(index).id());
        }
        for (int index = 0; index < accepted.materialCount(); index++) {
            acceptedMaterialIds.add(accepted.material(index).id());
        }
        for (int index = 0; index < accepted.meshCount(); index++) {
            long id = accepted.mesh(index).id();
            if (id == PARTICLE_MESH_ID) activeParticleMesh = true;
            if (id == FIRE_MESH_ID) activeFireMesh = true;
            if (id == WEATHER_MESH_ID) activeWeatherMesh = true;
            if (id == WORLD_BORDER_MESH_ID) activeWorldBorderMesh = true;
            if (id == LEASH_MESH_ID) activeLeashMesh = true;
        }
        for (int index = 0; index < accepted.removedMeshCount(); index++) {
            long id = accepted.removedMeshId(index);
            if (id == PARTICLE_MESH_ID) activeParticleMesh = false;
            if (id == FIRE_MESH_ID) activeFireMesh = false;
            if (id == WEATHER_MESH_ID) activeWeatherMesh = false;
            if (id == WORLD_BORDER_MESH_ID) activeWorldBorderMesh = false;
            if (id == LEASH_MESH_ID) activeLeashMesh = false;
        }
        prepared = null;
        lastAcceptedDelta = accepted;
        assets.clearStaging();
        acceptedBatches++;
        blockerKindMask = 0L;
        return true;
    }

    public boolean canResetAfterAcceptedSceneReset(long generation) {
        return !closed && generation >= 0L;
    }

    public boolean resetAfterAcceptedSceneReset(long generation) {
        if (!canResetAfterAcceptedSceneReset(generation)) return false;
        prepared = null;
        lastAcceptedDelta = null;
        assets.clearStaging();
        acceptedTextureIds.clear();
        acceptedMaterialIds.clear();
        materials.clear();
        stagedMaterials.clear();
        preparedMaterialState = null;
        resourceGeneration = generation;
        activeParticleMesh = false;
        activeFireMesh = false;
        activeWeatherMesh = false;
        activeWorldBorderMesh = false;
        activeLeashMesh = false;
        framePrimitiveCompiler.reset(generation);
        blockerKindMask = 0L;
        lastStatus = RtTransientSceneCompilerStatus.NO_CHANGES;
        return true;
    }

    public void discardPreparedAndClose() {
        prepared = null;
        lastAcceptedDelta = null;
        framePrimitiveCompiler.discardPrepared();
        assets.clearStaging();
        close();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        prepared = null;
        framePrimitiveCompiler.reset(0L);
        assets.clearStaging();
        materials.clear();
        stagedMaterials.clear();
        preparedMaterialState = null;
    }

    private boolean publishEmpty(
            RtTransientGateSnapshot frame,
            RtTransientFramePrimitiveCompiler.Prepared framePrimitives
    ) {
        assets.begin();
        framePrimitives.appendTo(assets, acceptedTextureIds, acceptedMaterialIds);
        if (!activeParticleMesh && !activeFireMesh && !activeWeatherMesh
                && !activeWorldBorderMesh && !activeLeashMesh
                && assets.meshCount() == 0 && assets.removedMeshCount() == 0) {
            framePrimitiveCompiler.acceptWithoutScene(frame.environmentRevision());
            assets.clearStaging();
            framesNoChanges++;
            return finish(RtTransientSceneCompilerStatus.NO_CHANGES, frame, 0L, true);
        }
        if (activeParticleMesh) {
            assets.removeMesh(PARTICLE_MESH_ID);
            assets.removeInstance(PARTICLE_INSTANCE_ID);
        }
        if (activeFireMesh) {
            assets.removeMesh(FIRE_MESH_ID);
            assets.removeInstance(FIRE_INSTANCE_ID);
        }
        if (activeWeatherMesh) {
            assets.removeMesh(WEATHER_MESH_ID);
            assets.removeInstance(WEATHER_INSTANCE_ID);
        }
        if (activeWorldBorderMesh) {
            assets.removeMesh(WORLD_BORDER_MESH_ID);
            assets.removeInstance(WORLD_BORDER_INSTANCE_ID);
        }
        if (activeLeashMesh) {
            assets.removeMesh(LEASH_MESH_ID);
            assets.removeInstance(LEASH_INSTANCE_ID);
        }
        preparedMaterialState = materials;
        prepared = assets.build(
                frame.environmentRevision(), frame.environmentLevelEpoch(), resourceGeneration,
                framePrimitives.mappedKindMask()
        );
        recordPreparedMetrics();
        framesReady++;
        return finish(RtTransientSceneCompilerStatus.READY, frame, 0L, true);
    }

    private boolean publishMapped(
            RtTransientFrameOwner owner,
            RtTransientGateSnapshot frame,
            long transactionMask,
            RtAssetResourceGeneration resources,
            RtTransientFramePrimitiveCompiler.Prepared framePrimitives
    ) {
        stagedMaterials.clear();
        RtParticleQuadBuffer particles = owner.particleBuffer();
        int particleCount = particles.size();
        int fireCount = owner.fireBuffer().size();
        int weatherCount = owner.weatherBuffer().size();
        int leashCount = owner.leashBuffer().size();
        RtWorldBorderSnapshot worldBorder = owner.worldBorderSnapshot();
        boolean hasParticles = (transactionMask & PARTICLE_KIND_BIT) != 0L;
        boolean hasFire = (transactionMask & FIRE_KIND_BIT) != 0L;
        boolean hasWeather = (transactionMask & WEATHER_KIND_BIT) != 0L;
        boolean hasWorldBorder = (transactionMask & WORLD_BORDER_KIND_BIT) != 0L;
        boolean hasLeash = (transactionMask & LEASH_KIND_BIT) != 0L;
        if (hasParticles && (particleCount <= 0
                || frame.currentCount(RtTransientKind.PARTICLE_QUAD) != particleCount)) {
            framesBlocked++;
            return finish(
                    RtTransientSceneCompilerStatus.INVALID_FRAME,
                frame, PARTICLE_KIND_BIT, false
            );
        }
        if (hasFire && (fireCount <= 0
                || frame.currentCount(RtTransientKind.ENTITY_FIRE) != fireCount)) {
            framesBlocked++;
            return finish(
                    RtTransientSceneCompilerStatus.INVALID_FRAME,
                    frame, FIRE_KIND_BIT, false
            );
        }
        if (hasWeather && (weatherCount <= 0
                || frame.currentCount(RtTransientKind.WEATHER_COLUMN) != weatherCount)) {
            framesBlocked++;
            return finish(
                    RtTransientSceneCompilerStatus.INVALID_FRAME,
                    frame, WEATHER_KIND_BIT, false
            );
        }
        if (hasWorldBorder && (worldBorder == null
                || frame.currentCount(RtTransientKind.WORLD_BORDER) != 1L)) {
            framesBlocked++;
            return finish(
                    RtTransientSceneCompilerStatus.INVALID_FRAME,
                    frame, WORLD_BORDER_KIND_BIT, false
            );
        }
        if (hasLeash && (leashCount <= 0
                || frame.currentCount(RtTransientKind.ENTITY_LEASH) != leashCount)) {
            framesBlocked++;
            return finish(
                    RtTransientSceneCompilerStatus.INVALID_FRAME,
                    frame, LEASH_KIND_BIT, false
            );
        }
        assets.begin();
        framePrimitives.appendTo(assets, acceptedTextureIds, acceptedMaterialIds);
        if (hasParticles) {
            ensureParticleMaterialCapacity(particleCount);
            long[] materialIds = particleMaterialIds;
            for (int particle = 0; particle < particleCount; particle++) {
                int spriteId = particles.spriteId(particle);
                RtActorSpriteDefinition sprite = spriteSource.apply(spriteId);
                if (sprite == null || sprite.resourceGeneration() != resourceGeneration) {
                    framesBlocked++;
                    return finish(RtTransientSceneCompilerStatus.STALE_GENERATION,
                            frame, PARTICLE_KIND_BIT, false);
                }
                boolean translucent = particles.translucent(particle);
                TextureAsset texture = resources.textureByLogicalKey(sprite.logicalTextureKey());
                if (texture == null) {
                    framesBlocked++;
                    return finish(RtTransientSceneCompilerStatus.BLOCKED_TEXTURE,
                            frame, PARTICLE_KIND_BIT, false);
                }
                long key = Integer.toUnsignedLong(spriteId) << 1 | (translucent ? 1L : 0L);
                MaterialAsset material = particleMaterial(key, texture, translucent);
                materialIds[particle] = material.id();
                assets.addTexture(texture, acceptedTextureIds);
                assets.addMaterial(material, acceptedMaterialIds);
            }
            try {
                assets.addMesh(particleMeshBuilder.build(particles, PARTICLE_MESH_ID, materialIds));
            } catch (RuntimeException invalid) {
                framesBlocked++;
                return finish(RtTransientSceneCompilerStatus.INVALID_FRAME,
                        frame, PARTICLE_KIND_BIT, false);
            }
            assets.addInstance(SceneInstance.builder(PARTICLE_INSTANCE_ID, PARTICLE_MESH_ID)
                    .transform(AffineTransform.identity()).mobility(SceneInstance.Mobility.DYNAMIC)
                    .castsShadow(false).build());
        } else if (activeParticleMesh) {
            assets.removeMesh(PARTICLE_MESH_ID);
            assets.removeInstance(PARTICLE_INSTANCE_ID);
        }
        if (hasFire) {
            TextureAsset fire0 = resources.textureByLogicalKey(FIRE0_TEXTURE_KEY);
            TextureAsset fire1 = resources.textureByLogicalKey(FIRE1_TEXTURE_KEY);
            if (fire0 == null || fire1 == null) {
                framesBlocked++;
                return finish(RtTransientSceneCompilerStatus.BLOCKED_TEXTURE,
                        frame, FIRE_KIND_BIT, false);
            }
            MaterialAsset material0 = fireMaterial(FIRE0_MATERIAL_KEY, fire0);
            MaterialAsset material1 = fireMaterial(FIRE1_MATERIAL_KEY, fire1);
            assets.addTexture(fire0, acceptedTextureIds);
            assets.addTexture(fire1, acceptedTextureIds);
            assets.addMaterial(material0, acceptedMaterialIds);
            assets.addMaterial(material1, acceptedMaterialIds);
            try {
                assets.addMesh(fireMeshBuilder.build(
                        owner.fireBuffer(), FIRE_MESH_ID, material0.id(), material1.id()
                ));
            } catch (RuntimeException invalid) {
                framesBlocked++;
                return finish(RtTransientSceneCompilerStatus.INVALID_FRAME,
                        frame, FIRE_KIND_BIT, false);
            }
            assets.addInstance(SceneInstance.builder(FIRE_INSTANCE_ID, FIRE_MESH_ID)
                    .transform(AffineTransform.identity()).mobility(SceneInstance.Mobility.DYNAMIC)
                    .castsShadow(false).build());
        } else if (activeFireMesh) {
            assets.removeMesh(FIRE_MESH_ID);
            assets.removeInstance(FIRE_INSTANCE_ID);
        }
        if (hasWeather) {
            TextureAsset rain = resources.textureByLogicalKey(RAIN_TEXTURE_KEY);
            TextureAsset snow = resources.textureByLogicalKey(SNOW_TEXTURE_KEY);
            if (rain == null || snow == null) {
                framesBlocked++;
                return finish(RtTransientSceneCompilerStatus.BLOCKED_TEXTURE,
                        frame, WEATHER_KIND_BIT, false);
            }
            MaterialAsset rainMaterial = weatherMaterial(RAIN_MATERIAL_KEY, rain);
            MaterialAsset snowMaterial = weatherMaterial(SNOW_MATERIAL_KEY, snow);
            MeshAsset weatherMesh;
            try {
                weatherMesh = weatherMeshBuilder.build(
                        owner.weatherBuffer(), owner.frameCameraX(), owner.frameCameraZ(),
                        WEATHER_MESH_ID, rainMaterial.id(), snowMaterial.id()
                );
            } catch (RuntimeException invalid) {
                framesBlocked++;
                return finish(RtTransientSceneCompilerStatus.INVALID_FRAME,
                        frame, WEATHER_KIND_BIT, false);
            }
            if (weatherMesh != null) {
                assets.addTexture(rain, acceptedTextureIds);
                assets.addTexture(snow, acceptedTextureIds);
                assets.addMaterial(rainMaterial, acceptedMaterialIds);
                assets.addMaterial(snowMaterial, acceptedMaterialIds);
                assets.addMesh(weatherMesh);
                assets.addInstance(SceneInstance.builder(WEATHER_INSTANCE_ID, WEATHER_MESH_ID)
                        .transform(AffineTransform.identity())
                        .mobility(SceneInstance.Mobility.DYNAMIC)
                        .castsShadow(false)
                        .build());
            } else if (activeWeatherMesh) {
                assets.removeMesh(WEATHER_MESH_ID);
                assets.removeInstance(WEATHER_INSTANCE_ID);
            }
        } else if (activeWeatherMesh) {
            assets.removeMesh(WEATHER_MESH_ID);
            assets.removeInstance(WEATHER_INSTANCE_ID);
        }
        if (hasWorldBorder) {
            TextureAsset texture = resources.textureByLogicalKey(WORLD_BORDER_TEXTURE_KEY);
            if (texture == null) {
                framesBlocked++;
                return finish(RtTransientSceneCompilerStatus.BLOCKED_TEXTURE,
                        frame, WORLD_BORDER_KIND_BIT, false);
            }
            MaterialAsset material = worldBorderMaterial(texture);
            MeshAsset mesh;
            try {
                mesh = worldBorderMeshBuilder.build(
                        worldBorder, owner.frameCameraX(), owner.frameCameraY(),
                        owner.frameCameraZ(), WORLD_BORDER_MESH_ID, material.id()
                );
            } catch (RuntimeException invalid) {
                framesBlocked++;
                return finish(RtTransientSceneCompilerStatus.INVALID_FRAME,
                        frame, WORLD_BORDER_KIND_BIT, false);
            }
            if (mesh != null) {
                assets.addTexture(texture, acceptedTextureIds);
                assets.addMaterial(material, acceptedMaterialIds);
                assets.addMesh(mesh);
                assets.addInstance(SceneInstance.builder(
                                WORLD_BORDER_INSTANCE_ID, WORLD_BORDER_MESH_ID
                        )
                        .transform(AffineTransform.identity())
                        .mobility(SceneInstance.Mobility.DYNAMIC)
                        .castsShadow(false)
                        .build());
            } else if (activeWorldBorderMesh) {
                assets.removeMesh(WORLD_BORDER_MESH_ID);
                assets.removeInstance(WORLD_BORDER_INSTANCE_ID);
            }
        } else if (activeWorldBorderMesh) {
            assets.removeMesh(WORLD_BORDER_MESH_ID);
            assets.removeInstance(WORLD_BORDER_INSTANCE_ID);
        }
        if (hasLeash) {
            MaterialAsset material = leashMaterial();
            MeshAsset mesh;
            try {
                mesh = leashMeshBuilder.build(
                        owner.leashBuffer(), LEASH_MESH_ID, material.id()
                );
            } catch (RuntimeException invalid) {
                framesBlocked++;
                return finish(RtTransientSceneCompilerStatus.INVALID_FRAME,
                        frame, LEASH_KIND_BIT, false);
            }
            assets.addMaterial(material, acceptedMaterialIds);
            assets.addMesh(mesh);
            assets.addInstance(SceneInstance.builder(LEASH_INSTANCE_ID, LEASH_MESH_ID)
                    .transform(AffineTransform.identity())
                    .mobility(SceneInstance.Mobility.DYNAMIC)
                    .castsShadow(false)
                    .build());
        } else if (activeLeashMesh) {
            assets.removeMesh(LEASH_MESH_ID);
            assets.removeInstance(LEASH_INSTANCE_ID);
        }
        RtTransientSceneDelta delta = assets.build(
                frame.environmentRevision(), frame.environmentLevelEpoch(), resourceGeneration,
                transactionMask | framePrimitives.mappedKindMask()
        );
        if (!delta.hasChanges()) {
            framePrimitiveCompiler.acceptWithoutScene(frame.environmentRevision());
            stagedMaterials.clear();
            assets.clearStaging();
            framesNoChanges++;
            return finish(RtTransientSceneCompilerStatus.NO_CHANGES, frame, 0L, true);
        }
        preparedMaterialState = materialStateAfterPreparation();
        stagedMaterials.clear();
        prepared = delta;
        recordPreparedMetrics();
        framesReady++;
        return finish(RtTransientSceneCompilerStatus.READY, frame, 0L, true);
    }

    private MaterialAsset fireMaterial(long key, TextureAsset texture) {
        MaterialAsset material = cachedMaterial(key);
        if (material != null) return material;
        material = MaterialAsset.builder(nextMaterialId())
                .baseColorTexture(texture).baseColorRgba8(0xffff_ffff)
                .alphaCutoff(0.1F).doubleSided(false)
                .shadingModel(MaterialAsset.ShadingModel.LIGHTMAP_MODULATED)
                .blendMode(MaterialAsset.BlendMode.MASKED).build();
        stagedMaterials.put(key, material);
        return material;
    }

    private MaterialAsset weatherMaterial(long key, TextureAsset texture) {
        MaterialAsset material = cachedMaterial(key);
        if (material != null) return material;
        material = MaterialAsset.builder(nextMaterialId())
                .baseColorTexture(texture)
                .baseColorRgba8(0xffff_ffff)
                .doubleSided(true)
                .shadingModel(MaterialAsset.ShadingModel.LIGHTMAP_MODULATED)
                .blendMode(MaterialAsset.BlendMode.TRANSLUCENT)
                .build();
        stagedMaterials.put(key, material);
        return material;
    }

    private MaterialAsset worldBorderMaterial(TextureAsset texture) {
        MaterialAsset material = cachedMaterial(WORLD_BORDER_MATERIAL_KEY);
        if (material != null) return material;
        material = MaterialAsset.builder(nextMaterialId())
                .baseColorTexture(texture)
                .baseColorRgba8(0xffff_ffff)
                .doubleSided(true)
                // The world-border forcefield is self-lit in vanilla; 0.5.2 exposes that intent
                // directly, avoiding accidental dependence on frame lightmap contents.
                .shadingModel(MaterialAsset.ShadingModel.UNLIT)
                .blendMode(MaterialAsset.BlendMode.TRANSLUCENT)
                .build();
        stagedMaterials.put(WORLD_BORDER_MATERIAL_KEY, material);
        return material;
    }

    private MaterialAsset leashMaterial() {
        MaterialAsset material = cachedMaterial(LEASH_MATERIAL_KEY);
        if (material != null) return material;
        material = MaterialAsset.builder(nextMaterialId())
                .baseColorRgba8(0xffff_ffff)
                .doubleSided(true)
                .shadingModel(MaterialAsset.ShadingModel.LIGHTMAP_MODULATED)
                .blendMode(MaterialAsset.BlendMode.OPAQUE)
                .build();
        stagedMaterials.put(LEASH_MATERIAL_KEY, material);
        return material;
    }

    private MaterialAsset particleMaterial(long key, TextureAsset texture, boolean translucent) {
        MaterialAsset material = cachedMaterial(key);
        if (material != null) return material;
        material = MaterialAsset.builder(nextMaterialId())
                .baseColorTexture(texture)
                .baseColorRgba8(0xffff_ffff)
                .doubleSided(true)
                .shadingModel(MaterialAsset.ShadingModel.LIGHTMAP_MODULATED)
                .blendMode(translucent
                        ? MaterialAsset.BlendMode.TRANSLUCENT : MaterialAsset.BlendMode.OPAQUE)
                .build();
        stagedMaterials.put(key, material);
        return material;
    }

    private MaterialAsset cachedMaterial(long key) {
        MaterialAsset material = materials.get(key);
        return material != null ? material : stagedMaterials.get(key);
    }

    private long nextMaterialId() {
        int ordinal = Math.addExact(Math.addExact(materials.size(), stagedMaterials.size()), 1);
        return RtStableAssetIdLedger.transientMaterial(ordinal);
    }

    private Long2ObjectOpenHashMap<MaterialAsset> materialStateAfterPreparation() {
        if (stagedMaterials.isEmpty()) return materials;
        Long2ObjectOpenHashMap<MaterialAsset> next = new Long2ObjectOpenHashMap<>(materials);
        next.putAll(stagedMaterials);
        return next;
    }

    /** Records only complete immutable deltas; failed feature mapping never inflates evidence. */
    private void recordPreparedMetrics() {
        meshUpserts = addSaturated(meshUpserts, prepared.meshCount());
        instanceUpserts = addSaturated(instanceUpserts, prepared.instanceCount());
        meshRemovals = addSaturated(meshRemovals, prepared.removedMeshCount());
        instanceRemovals = addSaturated(instanceRemovals, prepared.removedInstanceCount());
    }

    private static long addSaturated(long current, int amount) {
        return amount > Long.MAX_VALUE - current ? Long.MAX_VALUE : current + amount;
    }

    private void ensureParticleMaterialCapacity(int required) {
        if (required <= particleMaterialIds.length) return;
        int capacity = particleMaterialIds.length;
        while (capacity < required) capacity = Math.multiplyExact(capacity, 2);
        particleMaterialIds = Arrays.copyOf(particleMaterialIds, capacity);
    }

    private boolean activateGeneration(long generation) {
        if (generation <= 0L || generation < resourceGeneration) return false;
        if (resourceGeneration == 0L) {
            resourceGeneration = generation;
            return true;
        }
        // Reusing generation-scoped IDs before the accepted reset would create an ABA reference.
        return generation == resourceGeneration;
    }

    private boolean validFrame(RtTransientGateSnapshot frame) {
        return frame != null && !frame.gateFailed() && !frame.frameOpen()
                && frame.framesPublished() > 0L && frame.environmentRevision() > 0L
                && frame.environmentLevelEpoch() > 0L && frame.resourceGeneration() > 0L
                && frame.levelEpoch() == frame.environmentLevelEpoch();
    }

    private boolean finish(
            RtTransientSceneCompilerStatus status,
            RtTransientGateSnapshot frame,
            long blockedKinds,
            boolean ready
    ) {
        lastStatus = status;
        if (!ready && status != RtTransientSceneCompilerStatus.PENDING_ACCEPTANCE) {
            framePrimitiveCompiler.discardPrepared();
            stagedMaterials.clear();
            preparedMaterialState = null;
            assets.clearStaging();
        }
        blockerKindMask = blockedKinds;
        if (frame != null) {
            lastEnvironmentRevision = frame.environmentRevision();
            lastEnvironmentLevelEpoch = frame.environmentLevelEpoch();
        }
        return ready;
    }
}

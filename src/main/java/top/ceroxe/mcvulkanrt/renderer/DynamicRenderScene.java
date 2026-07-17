package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;
import java.util.Objects;

/**
 * Immutable non-terrain render state captured at the vanilla render boundary.
 *
 * <p>Chunk sections are only one input stream. Vanilla entities, dropped items,
 * particles, beams, celestial quads, and scene lighting follow separate
 * lifetimes in Minecraft and in UE-style renderers. This value object is the
 * renderer-owned handoff point for those streams: no Minecraft object, mutable
 * collection, PoseStack, BufferSource, or GL/Vulkan handle may cross this
 * boundary.</p>
 */
public record DynamicRenderScene(
        long revision,
        List<DynamicPrimitive> primitives,
        List<BillboardParticle> particles,
        List<Beam> beams,
        List<CelestialBody> celestialBodies,
        List<SceneLight> lights,
        List<WeatherColumn> weatherColumns,
        EnvironmentState environmentState,
        VanillaLightmapState lightmapState,
        List<DynamicModelInstance> modelInstances,
        List<BlockDecal> blockDecals
) {
    public static final int MAX_GPU_CELESTIAL_BODIES = 8;
    public static final int MAX_GPU_PRIMITIVES = 64;
    public static final int MAX_TLAS_MODEL_PRIMITIVES = 16_384;
    public static final int MAX_GPU_PARTICLES = 256;
    public static final int MAX_GPU_BEAMS = 32;
    public static final int MAX_GPU_LIGHTS = 64;
    public static final int MAX_GPU_WEATHER_COLUMNS = 256;
    public static final int MAX_GPU_BLOCK_DECALS = 64;

    private static final DynamicRenderScene EMPTY = new DynamicRenderScene(
            0L,
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            EnvironmentState.unknown(),
            VanillaLightmapState.unknown(),
            List.of(),
            List.of()
    );

    public DynamicRenderScene {
        if (revision < 0L) {
            throw new IllegalArgumentException("revision must not be negative");
        }
        primitives = List.copyOf(primitives == null ? List.of() : primitives);
        particles = List.copyOf(particles == null ? List.of() : particles);
        beams = List.copyOf(beams == null ? List.of() : beams);
        celestialBodies = List.copyOf(celestialBodies == null ? List.of() : celestialBodies);
        lights = List.copyOf(lights == null ? List.of() : lights);
        weatherColumns = List.copyOf(weatherColumns == null ? List.of() : weatherColumns);
        environmentState = environmentState == null ? EnvironmentState.unknown() : environmentState;
        lightmapState = lightmapState == null ? VanillaLightmapState.unknown() : lightmapState;
        modelInstances = List.copyOf(modelInstances == null ? List.of() : modelInstances);
        blockDecals = List.copyOf(blockDecals == null ? List.of() : blockDecals);
        if (revision == 0L && totalElements(
                primitives,
                particles,
                beams,
                celestialBodies,
                lights,
                weatherColumns,
                environmentState,
                modelInstances,
                blockDecals
        ) > 0) {
            throw new IllegalArgumentException("non-empty dynamic scene requires a positive revision");
        }
    }

    public DynamicRenderScene(
            long revision,
            List<DynamicPrimitive> primitives,
            List<BillboardParticle> particles,
            List<Beam> beams,
            List<CelestialBody> celestialBodies,
            List<SceneLight> lights,
            List<WeatherColumn> weatherColumns,
            EnvironmentState environmentState,
            VanillaLightmapState lightmapState,
            List<DynamicModelInstance> modelInstances
    ) {
        this(
                revision,
                primitives,
                particles,
                beams,
                celestialBodies,
                lights,
                weatherColumns,
                environmentState,
                lightmapState,
                modelInstances,
                List.of()
        );
    }

    /**
     * Source-compatible constructor for non-model dynamic scene producers.
     * Model capture uses the dedicated stream below so it never has to build a
     * generic DynamicPrimitive plus a nested DynamicMeshInstance per cube.
     */
    public DynamicRenderScene(
            long revision,
            List<DynamicPrimitive> primitives,
            List<BillboardParticle> particles,
            List<Beam> beams,
            List<CelestialBody> celestialBodies,
            List<SceneLight> lights,
            List<WeatherColumn> weatherColumns,
            EnvironmentState environmentState,
            VanillaLightmapState lightmapState
    ) {
        this(
                revision,
                primitives,
                particles,
                beams,
                celestialBodies,
                lights,
                weatherColumns,
                environmentState,
                lightmapState,
                List.of(),
                List.of()
        );
    }

    public DynamicRenderScene(
            long revision,
            List<DynamicPrimitive> primitives,
            List<BillboardParticle> particles,
            List<Beam> beams,
            List<CelestialBody> celestialBodies,
            List<SceneLight> lights
    ) {
        this(
                revision,
                primitives,
                particles,
                beams,
                celestialBodies,
                lights,
                List.of(),
                EnvironmentState.unknown(),
                VanillaLightmapState.unknown(),
                List.of(),
                List.of()
        );
    }

    public DynamicRenderScene(
            long revision,
            List<DynamicPrimitive> primitives,
            List<BillboardParticle> particles,
            List<Beam> beams,
            List<CelestialBody> celestialBodies,
            List<SceneLight> lights,
            VanillaLightmapState lightmapState
    ) {
        this(
                revision,
                primitives,
                particles,
                beams,
                celestialBodies,
                lights,
                List.of(),
                EnvironmentState.unknown(),
                lightmapState,
                List.of(),
                List.of()
        );
    }

    public DynamicRenderScene(
            long revision,
            List<DynamicPrimitive> primitives,
            List<BillboardParticle> particles,
            List<Beam> beams,
            List<CelestialBody> celestialBodies,
            List<SceneLight> lights,
            List<WeatherColumn> weatherColumns,
            EnvironmentState environmentState
    ) {
        this(
                revision,
                primitives,
                particles,
                beams,
                celestialBodies,
                lights,
                weatherColumns,
                environmentState,
                VanillaLightmapState.unknown(),
                List.of(),
                List.of()
        );
    }

    public static DynamicRenderScene empty() {
        return EMPTY;
    }

    public boolean hasRenderContent() {
        return totalElements() > 0;
    }

    public boolean hasTlasGeometryContent() {
        for (DynamicPrimitive primitive : primitives) {
            if (primitive.usesTlasGeometry()) {
                return true;
            }
        }
        return !modelInstances.isEmpty();
    }

    public boolean hasSceneUpdate() {
        return revision > 0L || hasRenderContent() || lightmapState.known();
    }

    public boolean hasSameRenderPayload(DynamicRenderScene other) {
        if (other == null) {
            return false;
        }
        return primitives.equals(other.primitives)
                && particles.equals(other.particles)
                && beams.equals(other.beams)
                && celestialBodies.equals(other.celestialBodies)
                && lights.equals(other.lights)
                && weatherColumns.equals(other.weatherColumns)
                && environmentRenderPayloadEquals(environmentState, other.environmentState)
                && lightmapRenderPayloadEquals(lightmapState, other.lightmapState)
                && modelInstances.equals(other.modelInstances)
                && blockDecals.equals(other.blockDecals);
    }

    public int totalElements() {
        return totalElements(
                primitives,
                particles,
                beams,
                celestialBodies,
                lights,
                weatherColumns,
                environmentState,
                modelInstances,
                blockDecals
        );
    }

    public String asLogFragment() {
        return "dynamicScene{revision=" + revision
                + ", primitives=" + primitives.size()
                + ", tlasGeometryPrimitives=" + tlasGeometryPrimitiveCount()
                + ", modelInstances=" + modelInstances.size()
                + ", particles=" + particles.size()
                + ", beams=" + beams.size()
                + ", celestialBodies=" + celestialBodies.size()
                + ", lights=" + lights.size()
                + ", weatherColumns=" + weatherColumns.size()
                + ", blockDecals=" + blockDecals.size()
                + ", environment=" + environmentState.asLogFragment()
                + ", totalElements=" + totalElements()
                + ", " + lightmapState.asLogFragment()
                + "}";
    }

    private int tlasGeometryPrimitiveCount() {
        int count = 0;
        for (DynamicPrimitive primitive : primitives) {
            if (primitive.usesTlasGeometry()) {
                count++;
            }
        }
        return count;
    }

    public DynamicRenderScene withLightmapState(VanillaLightmapState nextLightmapState) {
        VanillaLightmapState effectiveLightmapState =
                nextLightmapState == null ? VanillaLightmapState.unknown() : nextLightmapState;
        if (lightmapState.equals(effectiveLightmapState)) {
            return this;
        }
        return new DynamicRenderScene(
                revision,
                primitives,
                particles,
                beams,
                celestialBodies,
                lights,
                weatherColumns,
                environmentState,
                effectiveLightmapState,
                modelInstances,
                blockDecals
        );
    }

    DynamicRenderScene withRevision(long nextRevision) {
        if (revision == nextRevision) {
            return this;
        }
        return new DynamicRenderScene(
                nextRevision,
                primitives,
                particles,
                beams,
                celestialBodies,
                lights,
                weatherColumns,
                environmentState,
                lightmapState,
                modelInstances,
                blockDecals
        );
    }

    private static int totalElements(
            List<?> primitives,
            List<?> particles,
            List<?> beams,
            List<?> celestialBodies,
            List<?> lights,
            List<?> weatherColumns,
            EnvironmentState environmentState,
            List<?> modelInstances,
            List<?> blockDecals
    ) {
        return primitives.size()
                + particles.size()
                + beams.size()
                + celestialBodies.size()
                + lights.size()
                + weatherColumns.size()
                + modelInstances.size()
                + blockDecals.size()
                + (environmentState != null && environmentState.hasRenderContent() ? 1 : 0);
    }

    private static boolean environmentRenderPayloadEquals(
            EnvironmentState left,
            EnvironmentState right
    ) {
        if (left == right) {
            return true;
        }
        if (left == null || right == null) {
            return false;
        }
        /*
         * This predicate is the CPU-side contract for persistent dynamic-scene
         * uploads. Environment clock and fog alpha are frame constants, not
         * scene ownership: placing them in the dynamic SSBO would advance the
         * descriptor/TLAS generation on every rendered frame even when no
         * primitive, material, or transform changed.
         */
        return left.fogKnown() == right.fogKnown()
                && Float.compare(left.fogRed(), right.fogRed()) == 0
                && Float.compare(left.fogGreen(), right.fogGreen()) == 0
                && Float.compare(left.fogBlue(), right.fogBlue()) == 0
                && Float.compare(left.environmentalStart(), right.environmentalStart()) == 0
                && Float.compare(left.environmentalEnd(), right.environmentalEnd()) == 0
                && Float.compare(left.renderDistanceStart(), right.renderDistanceStart()) == 0
                && Float.compare(left.renderDistanceEnd(), right.renderDistanceEnd()) == 0
                && Float.compare(left.skyEnd(), right.skyEnd()) == 0
                && Float.compare(left.cloudEnd(), right.cloudEnd()) == 0
                && left.cloudKnown() == right.cloudKnown()
                && left.cloudRgba8() == right.cloudRgba8()
                && Float.compare(left.cloudHeight(), right.cloudHeight()) == 0
                && left.cloudRange() == right.cloudRange()
                && left.cloudStatus() == right.cloudStatus()
                && left.skyVisible() == right.skyVisible();
    }

    private static boolean lightmapRenderPayloadEquals(
            VanillaLightmapState left,
            VanillaLightmapState right
    ) {
        if (left == right) {
            return true;
        }
        if (left == null || right == null) {
            return false;
        }
        return left.known() == right.known()
                && Float.compare(left.skyFactor(), right.skyFactor()) == 0
                && Float.compare(left.blockFactor(), right.blockFactor()) == 0
                && Float.compare(left.nightVisionFactor(), right.nightVisionFactor()) == 0
                && Float.compare(left.darknessScale(), right.darknessScale()) == 0
                && Float.compare(left.bossOverlayWorldDarkeningFactor(), right.bossOverlayWorldDarkeningFactor()) == 0
                && Float.compare(left.brightnessFactor(), right.brightnessFactor()) == 0
                && Float.compare(left.blockLightTintRed(), right.blockLightTintRed()) == 0
                && Float.compare(left.blockLightTintGreen(), right.blockLightTintGreen()) == 0
                && Float.compare(left.blockLightTintBlue(), right.blockLightTintBlue()) == 0
                && Float.compare(left.skyLightColorRed(), right.skyLightColorRed()) == 0
                && Float.compare(left.skyLightColorGreen(), right.skyLightColorGreen()) == 0
                && Float.compare(left.skyLightColorBlue(), right.skyLightColorBlue()) == 0
                && Float.compare(left.ambientColorRed(), right.ambientColorRed()) == 0
                && Float.compare(left.ambientColorGreen(), right.ambientColorGreen()) == 0
                && Float.compare(left.ambientColorBlue(), right.ambientColorBlue()) == 0
                && Float.compare(left.nightVisionColorRed(), right.nightVisionColorRed()) == 0
                && Float.compare(left.nightVisionColorGreen(), right.nightVisionColorGreen()) == 0
                && Float.compare(left.nightVisionColorBlue(), right.nightVisionColorBlue()) == 0;
    }

    public enum PrimitiveKind {
        ENTITY,
        DROPPED_ITEM,
        BLOCK_ENTITY,
        HAND_OR_TOOL
    }

    public enum PrimitiveGeometryKind {
        MODEL,
        BILLBOARD,
        CROSS_PLANE,
        IMPOSTOR
    }

    public enum ParticleKind {
        OPAQUE_BILLBOARD,
        CUTOUT_BILLBOARD,
        TRANSLUCENT_BILLBOARD,
        ADDITIVE_BILLBOARD
    }

    public enum WeatherKind {
        RAIN,
        SNOW
    }

    public enum BeamKind {
        BEACON,
        END_CRYSTAL,
        DRAGON,
        GENERIC
    }

    public enum CelestialKind {
        SUN,
        MOON,
        STARS,
        SKY_DISC
    }

    public enum LightKind {
        SUN,
        MOON,
        SKY,
        BLOCK_EMISSION,
        ENTITY_EMISSION,
        BEAM_EMISSION
    }

    public record DynamicPrimitive(
            long id,
            PrimitiveKind kind,
            PrimitiveGeometryKind geometryKind,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            float roll,
            float radiusX,
            float radiusY,
            float radiusZ,
            int materialKey,
            int textureKey,
            int packedLight,
            boolean castsShadow,
            String debugName,
            DynamicMeshInstance meshInstance
    ) {
        public DynamicPrimitive {
            requireNonNegative(id, "id");
            requireFinite(x, "x");
            requireFinite(y, "y");
            requireFinite(z, "z");
            requireFinite(yaw, "yaw");
            requireFinite(pitch, "pitch");
            requireFinite(roll, "roll");
            requirePositive(radiusX, "radiusX");
            requirePositive(radiusY, "radiusY");
            requirePositive(radiusZ, "radiusZ");
            kind = kind == null ? PrimitiveKind.ENTITY : kind;
            geometryKind = geometryKind == null ? PrimitiveGeometryKind.MODEL : geometryKind;
            debugName = sanitizeDebugName(debugName);
            if (meshInstance != null && geometryKind != PrimitiveGeometryKind.MODEL) {
                throw new IllegalArgumentException("dynamic mesh instances must use MODEL geometry");
            }
        }

        public DynamicPrimitive(
                long id,
                PrimitiveKind kind,
                PrimitiveGeometryKind geometryKind,
                double x,
                double y,
                double z,
                float yaw,
                float pitch,
                float roll,
                float radiusX,
                float radiusY,
                float radiusZ,
                int materialKey,
                int textureKey,
                int packedLight,
                boolean castsShadow,
                String debugName
        ) {
            this(
                    id,
                    kind,
                    geometryKind,
                    x,
                    y,
                    z,
                    yaw,
                    pitch,
                    roll,
                    radiusX,
                    radiusY,
                    radiusZ,
                    materialKey,
                    textureKey,
                    packedLight,
                    castsShadow,
                    debugName,
                    null
            );
        }

        public DynamicPrimitive(
                long id,
                PrimitiveKind kind,
                PrimitiveGeometryKind geometryKind,
                double x,
                double y,
                double z,
                float yaw,
                float pitch,
                float roll,
                float radius,
                int materialKey,
                int textureKey,
                int packedLight,
                boolean castsShadow,
                String debugName
        ) {
            this(
                    id,
                    kind,
                    geometryKind,
                    x,
                    y,
                    z,
                    yaw,
                    pitch,
                    roll,
                    radius,
                    radius,
                    radius,
                    materialKey,
                    textureKey,
                    packedLight,
                    castsShadow,
                    debugName,
                    null
            );
        }

        public float radius() {
            return Math.max(radiusX, Math.max(radiusY, radiusZ));
        }

        /**
         * Full model geometry participates in the world TLAS because it needs
         * hardware triangle traversal, material-table indexing, and frame-lifetime
         * protection. Lightweight impostor/cross-plane/billboard primitives stay
         * in the per-frame analytic stream; sending particle-like motion through
         * BLAS/TLAS would force scene graph rebuilds and stall presentation behind
         * stale-TLAS gates.
         */
        public boolean usesTlasGeometry() {
            return geometryKind == PrimitiveGeometryKind.MODEL;
        }

        public boolean usesAnalyticFastPath() {
            return !usesTlasGeometry();
        }
    }

    /**
     * Persistent-slot payload for captured vanilla model cubes.
     *
     * <p>This is intentionally separate from {@link DynamicPrimitive}: model
     * topology is identified by {@code id + asset.id}, transforms are TLAS
     * payload, and light/face materials are material-table payload. Keeping
     * those fields in one compact renderer-owned value lets the RT cache use
     * UE-style dirty lanes without rebuilding generic analytic primitive data
     * for every Minecraft submit traversal.</p>
     */
    public static final class DynamicModelInstance {
        private final long id;
        private final PrimitiveKind kind;
        private final DynamicMeshAsset asset;
        private final DynamicMeshInstance.AffineTransform transform;
        private final List<DynamicMeshInstance.FaceMaterial> faceMaterials;
        private final DynamicRenderLane renderLane;
        private final int packedLight;
        private final String debugName;
        private final int hashCode;

        public DynamicModelInstance(
                long id,
                PrimitiveKind kind,
                DynamicMeshAsset asset,
                DynamicMeshInstance.AffineTransform transform,
                List<DynamicMeshInstance.FaceMaterial> faceMaterials,
                int packedLight,
                String debugName
        ) {
            requireNonNegative(id, "id");
            this.id = id;
            this.kind = kind == null ? PrimitiveKind.ENTITY : kind;
            this.asset = Objects.requireNonNull(asset, "asset");
            this.transform = Objects.requireNonNull(transform, "transform");
            this.faceMaterials = List.copyOf(Objects.requireNonNull(faceMaterials, "faceMaterials"));
            if (this.faceMaterials.size() != this.asset.faceCount()) {
                throw new IllegalArgumentException("model face materials must exactly match the mesh asset face count");
            }
            this.renderLane = DynamicRenderLane.fromFaceMaterials(this.faceMaterials);
            this.packedLight = packedLight;
            this.debugName = sanitizeDebugName(debugName);
            int hash = Long.hashCode(this.id);
            hash = 31 * hash + this.kind.hashCode();
            hash = 31 * hash + this.asset.hashCode();
            hash = 31 * hash + this.transform.hashCode();
            hash = 31 * hash + this.faceMaterials.hashCode();
            hash = 31 * hash + this.renderLane.hashCode();
            hash = 31 * hash + Integer.hashCode(this.packedLight);
            this.hashCode = 31 * hash + this.debugName.hashCode();
        }

        public long id() {
            return id;
        }

        public PrimitiveKind kind() {
            return kind;
        }

        public DynamicMeshAsset asset() {
            return asset;
        }

        public DynamicMeshInstance.AffineTransform transform() {
            return transform;
        }

        public List<DynamicMeshInstance.FaceMaterial> faceMaterials() {
            return faceMaterials;
        }

        public DynamicRenderLane renderLane() {
            return renderLane;
        }

        public int packedLight() {
            return packedLight;
        }

        public String debugName() {
            return debugName;
        }

        public DynamicMeshInstance meshInstance() {
            return new DynamicMeshInstance(asset, transform, faceMaterials);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof DynamicModelInstance that
                    && id == that.id
                    && packedLight == that.packedLight
                    && kind == that.kind
                    && asset.equals(that.asset)
                    && transform.equals(that.transform)
                    && faceMaterials.equals(that.faceMaterials)
                    && renderLane == that.renderLane
                    && debugName.equals(that.debugName);
        }

        @Override
        public int hashCode() {
            return hashCode;
        }
    }

    public record BillboardParticle(
            long id,
            ParticleKind kind,
            double x,
            double y,
            double z,
            float size,
            int rgba8,
            int textureId,
            int packedLight,
            float ageFraction,
            float rotationX,
            float rotationY,
            float rotationZ,
            float rotationW,
            float u0,
            float u1,
            float v0,
            float v1,
            float lifecycleAlpha
    ) {
        public BillboardParticle {
            requireNonNegative(id, "id");
            requireFinite(x, "x");
            requireFinite(y, "y");
            requireFinite(z, "z");
            requirePositive(size, "size");
            requireFinite(ageFraction, "ageFraction");
            if (ageFraction < 0.0F || ageFraction > 1.0F) {
                throw new IllegalArgumentException("ageFraction must be in [0, 1]");
            }
            requireFinite(rotationX, "rotationX");
            requireFinite(rotationY, "rotationY");
            requireFinite(rotationZ, "rotationZ");
            requireFinite(rotationW, "rotationW");
            float rotationLengthSquared = rotationX * rotationX + rotationY * rotationY
                    + rotationZ * rotationZ + rotationW * rotationW;
            if (Math.abs(rotationLengthSquared - 1.0F) > 1.0e-3F) {
                throw new IllegalArgumentException("particle rotation must be normalized");
            }
            requireFinite(u0, "u0");
            requireFinite(u1, "u1");
            requireFinite(v0, "v0");
            requireFinite(v1, "v1");
            /* Vanilla sprite animation and mirroring may intentionally reverse either UV axis. */
            lifecycleAlpha = clamp01Finite(lifecycleAlpha, "lifecycleAlpha");
            kind = kind == null ? ParticleKind.TRANSLUCENT_BILLBOARD : kind;
        }

        public BillboardParticle(
                long id,
                ParticleKind kind,
                double x,
                double y,
                double z,
                float size,
                int rgba8,
                int textureId,
                int packedLight,
                float ageFraction
        ) {
            this(
                    id, kind, x, y, z, size, rgba8, textureId, packedLight, ageFraction,
                    0.0F, 0.0F, 0.0F, 1.0F,
                    0.0F, 1.0F, 0.0F, 1.0F,
                    ((rgba8 >>> 24) & 0xFF) / 255.0F
            );
        }
    }

    public record WeatherColumn(
            WeatherKind kind,
            double x,
            double z,
            float bottomY,
            float topY,
            float uOffset,
            float vOffset,
            int lightCoords,
            float alpha
    ) {
        public WeatherColumn {
            kind = kind == null ? WeatherKind.RAIN : kind;
            requireFinite(x, "x");
            requireFinite(z, "z");
            requireFinite(bottomY, "bottomY");
            requireFinite(topY, "topY");
            requireFinite(uOffset, "uOffset");
            requireFinite(vOffset, "vOffset");
            requireFinite(alpha, "alpha");
            if (topY <= bottomY) {
                throw new IllegalArgumentException("weather column topY must be greater than bottomY");
            }
            alpha = clamp01(alpha);
        }
    }

    public record Beam(
            long id,
            BeamKind kind,
            double startX,
            double startY,
            double startZ,
            double endX,
            double endY,
            double endZ,
            float radius,
            int rgba8,
            int textureKey,
            int packedLight,
            boolean additive
    ) {
        public Beam {
            requireNonNegative(id, "id");
            requireFinite(startX, "startX");
            requireFinite(startY, "startY");
            requireFinite(startZ, "startZ");
            requireFinite(endX, "endX");
            requireFinite(endY, "endY");
            requireFinite(endZ, "endZ");
            requirePositive(radius, "radius");
            if (startX == endX && startY == endY && startZ == endZ) {
                throw new IllegalArgumentException("beam endpoints must not be identical");
            }
            kind = kind == null ? BeamKind.GENERIC : kind;
        }
    }

    /** Sparse same-surface terrain decal keyed by exact world block coordinates. */
    public record BlockDecal(
            int blockX,
            int blockY,
            int blockZ,
            float offsetX,
            float offsetY,
            float offsetZ,
            int textureId,
            int progress
    ) {
        public BlockDecal {
            if (blockX < -33_554_432 || blockX > 33_554_431
                    || blockZ < -33_554_432 || blockZ > 33_554_431
                    || blockY < -2_048 || blockY > 2_047) {
                throw new IllegalArgumentException("block decal position must fit BlockPos.asLong encoding");
            }
            requireFinite(offsetX, "blockDecal.offsetX");
            requireFinite(offsetY, "blockDecal.offsetY");
            requireFinite(offsetZ, "blockDecal.offsetZ");
            if (textureId <= 0) {
                throw new IllegalArgumentException("block decal requires a registered texture");
            }
            if (progress < 0 || progress > 9) {
                throw new IllegalArgumentException("block decal progress must be in [0, 9]");
            }
        }

        public long stableId() {
            return ((long) blockX & 0x3FF_FFFFL) << 38
                    | ((long) blockZ & 0x3FF_FFFFL) << 12
                    | ((long) blockY & 0xFFFL);
        }
    }

    public record CelestialBody(
            CelestialKind kind,
            float directionX,
            float directionY,
            float directionZ,
            float angularRadius,
            int rgba8,
            int textureKey,
            float brightness
    ) {
        public CelestialBody {
            kind = kind == null ? CelestialKind.SKY_DISC : kind;
            requireUnitVector(directionX, directionY, directionZ, "direction");
            requirePositive(angularRadius, "angularRadius");
            requireFinite(brightness, "brightness");
            if (brightness < 0.0F) {
                throw new IllegalArgumentException("brightness must not be negative");
            }
        }
    }

    public record SceneLight(
            long id,
            LightKind kind,
            double x,
            double y,
            double z,
            float directionX,
            float directionY,
            float directionZ,
            float radius,
            float intensity,
            int rgb8,
            boolean castsShadow
    ) {
        public SceneLight {
            requireNonNegative(id, "id");
            kind = kind == null ? LightKind.BLOCK_EMISSION : kind;
            requireFinite(x, "x");
            requireFinite(y, "y");
            requireFinite(z, "z");
            if (kind == LightKind.SUN || kind == LightKind.MOON || kind == LightKind.SKY) {
                requireUnitVector(directionX, directionY, directionZ, "direction");
            } else {
                requireFinite(directionX, "directionX");
                requireFinite(directionY, "directionY");
                requireFinite(directionZ, "directionZ");
            }
            requirePositive(radius, "radius");
            requireFinite(intensity, "intensity");
            if (intensity < 0.0F) {
                throw new IllegalArgumentException("intensity must not be negative");
            }
        }
    }

    public record EnvironmentState(
            boolean fogKnown,
            float fogRed,
            float fogGreen,
            float fogBlue,
            float fogAlpha,
            float environmentalStart,
            float environmentalEnd,
            float renderDistanceStart,
            float renderDistanceEnd,
            float skyEnd,
            float cloudEnd,
            boolean cloudKnown,
            int cloudRgba8,
            float cloudHeight,
            int cloudRange,
            int cloudStatus,
            long gameTime,
            float partialTicks,
            boolean skyVisible
    ) {
        private static final EnvironmentState UNKNOWN = new EnvironmentState(
                false,
                0.0F,
                0.0F,
                0.0F,
                0.0F,
                0.0F,
                0.0F,
                0.0F,
                0.0F,
                0.0F,
                0.0F,
                false,
                0,
                0.0F,
                0,
                0,
                0L,
                0.0F,
                false
        );

        public EnvironmentState {
            fogRed = clampColor(fogRed, "fogRed");
            fogGreen = clampColor(fogGreen, "fogGreen");
            fogBlue = clampColor(fogBlue, "fogBlue");
            fogAlpha = clamp01Finite(fogAlpha, "fogAlpha");
            environmentalStart = finiteDistance(environmentalStart, "environmentalStart");
            environmentalEnd = finiteDistance(environmentalEnd, "environmentalEnd");
            renderDistanceStart = finiteDistance(renderDistanceStart, "renderDistanceStart");
            renderDistanceEnd = finiteDistance(renderDistanceEnd, "renderDistanceEnd");
            skyEnd = finiteDistance(skyEnd, "skyEnd");
            cloudEnd = finiteDistance(cloudEnd, "cloudEnd");
            requireFinite(cloudHeight, "cloudHeight");
            cloudRange = Math.max(0, cloudRange);
            cloudStatus = Math.max(0, cloudStatus);
            if (gameTime < 0L) {
                gameTime = 0L;
            }
            partialTicks = clamp01Finite(partialTicks, "partialTicks");
        }

        public static EnvironmentState unknown() {
            return UNKNOWN;
        }

        public boolean hasRenderContent() {
            return fogKnown || cloudKnown || skyVisible;
        }

        public String asLogFragment() {
            return "{fogKnown=" + fogKnown
                    + ", cloudKnown=" + cloudKnown
                    + ", cloudStatus=" + cloudStatus
                    + ", cloudRange=" + cloudRange
                    + ", skyVisible=" + skyVisible
                    + "}";
        }
    }

    private static void requireNonNegative(long value, String name) {
        if (value < 0L) {
            throw new IllegalArgumentException(name + " must not be negative");
        }
    }

    private static void requirePositive(float value, String name) {
        requireFinite(value, name);
        if (value <= 0.0F) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }

    private static void requireFinite(double value, String name) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(name + " must be finite");
        }
    }

    private static void requireFinite(float value, String name) {
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException(name + " must be finite");
        }
    }

    private static float finiteDistance(float value, String name) {
        requireFinite(value, name);
        return Math.max(0.0F, Math.min(value, 1_048_576.0F));
    }

    private static float clampColor(float value, String name) {
        requireFinite(value, name);
        return Math.max(0.0F, Math.min(value, 4.0F));
    }

    private static float clamp01Finite(float value, String name) {
        requireFinite(value, name);
        return clamp01(value);
    }

    private static float clamp01(float value) {
        return Math.max(0.0F, Math.min(1.0F, value));
    }

    private static void requireUnitVector(float x, float y, float z, String name) {
        requireFinite(x, name + ".x");
        requireFinite(y, name + ".y");
        requireFinite(z, name + ".z");
        float lengthSquared = x * x + y * y + z * z;
        if (Math.abs(lengthSquared - 1.0F) > 1.0e-3F) {
            throw new IllegalArgumentException(name + " must be normalized");
        }
    }

    private static String sanitizeDebugName(String debugName) {
        if (debugName == null || debugName.isBlank()) {
            return "";
        }
        return debugName.length() <= 96 ? debugName : debugName.substring(0, 96);
    }
}

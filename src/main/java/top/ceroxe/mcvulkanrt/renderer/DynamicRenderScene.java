package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;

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
        VanillaLightmapState lightmapState
) {
    public static final int MAX_GPU_CELESTIAL_BODIES = 8;
    public static final int MAX_GPU_PRIMITIVES = 64;
    public static final int MAX_GPU_PARTICLES = 256;
    public static final int MAX_GPU_BEAMS = 32;
    public static final int MAX_GPU_LIGHTS = 64;

    private static final DynamicRenderScene EMPTY = new DynamicRenderScene(
            0L,
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            VanillaLightmapState.unknown()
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
        lightmapState = lightmapState == null ? VanillaLightmapState.unknown() : lightmapState;
        if (revision == 0L && totalElements(primitives, particles, beams, celestialBodies, lights) > 0) {
            throw new IllegalArgumentException("non-empty dynamic scene requires a positive revision");
        }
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
                VanillaLightmapState.unknown()
        );
    }

    public static DynamicRenderScene empty() {
        return EMPTY;
    }

    public boolean hasRenderContent() {
        return totalElements() > 0;
    }

    public boolean hasSceneUpdate() {
        return revision > 0L || hasRenderContent() || lightmapState.known();
    }

    public int totalElements() {
        return totalElements(primitives, particles, beams, celestialBodies, lights);
    }

    public String asLogFragment() {
        return "dynamicScene{revision=" + revision
                + ", primitives=" + primitives.size()
                + ", particles=" + particles.size()
                + ", beams=" + beams.size()
                + ", celestialBodies=" + celestialBodies.size()
                + ", lights=" + lights.size()
                + ", totalElements=" + totalElements()
                + ", " + lightmapState.asLogFragment()
                + "}";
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
                effectiveLightmapState
        );
    }

    private static int totalElements(
            List<?> primitives,
            List<?> particles,
            List<?> beams,
            List<?> celestialBodies,
            List<?> lights
    ) {
        return primitives.size()
                + particles.size()
                + beams.size()
                + celestialBodies.size()
                + lights.size();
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
            float radius,
            int materialKey,
            int textureKey,
            int packedLight,
            boolean castsShadow,
            String debugName
    ) {
        public DynamicPrimitive {
            requireNonNegative(id, "id");
            requireFinite(x, "x");
            requireFinite(y, "y");
            requireFinite(z, "z");
            requireFinite(yaw, "yaw");
            requireFinite(pitch, "pitch");
            requireFinite(roll, "roll");
            requirePositive(radius, "radius");
            kind = kind == null ? PrimitiveKind.ENTITY : kind;
            geometryKind = geometryKind == null ? PrimitiveGeometryKind.MODEL : geometryKind;
            debugName = sanitizeDebugName(debugName);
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

    public record BillboardParticle(
            long id,
            ParticleKind kind,
            double x,
            double y,
            double z,
            float size,
            int rgba8,
            int textureKey,
            int packedLight,
            float ageFraction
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
            kind = kind == null ? ParticleKind.TRANSLUCENT_BILLBOARD : kind;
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

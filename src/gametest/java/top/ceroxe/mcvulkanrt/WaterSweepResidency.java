package top.ceroxe.mcvulkanrt;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import net.minecraft.core.BlockPos;
import top.ceroxe.mcvulkanrt.bridge.OpticalMediumMesh;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;
import top.ceroxe.mcvulkanrt.bridge.TerrainFrame;

/** Associates the optical scene of the captured frame with selected world-space water cells. */
final class WaterSweepResidency {
    private static final BlockPos[] points = Arrays.stream(System.getProperty("mcvulkanrt.waterSweepCells", "").split(";"))
            .filter(point -> !point.isBlank()).map(WaterSweepResidency::parse).toArray(BlockPos[]::new);

    private WaterSweepResidency() {}

    /** Checked after world presentation on visual ocean sweeps, up to and including capture frame zero. */
    static final class StartBarrier {
        private static final int REQUIRED_FRAMES = 30;
        private final Scene scene = new Scene();
        private final long startSection, endSection;
        private final boolean requireWater;
        private final int minimumSections;
        private final String expectedHash;
        private long lastSequence = -1;
        private int stableFrames, sectionCount;
        private String previous, hash, waitingFor = "first presented frame";

        StartBarrier(long startSection, long endSection, boolean requireWater, int minimumSections, String expectedHash) {
            this.startSection = startSection;
            this.endSection = endSection;
            this.requireWater = requireWater;
            this.minimumSections = minimumSections;
            if (expectedHash != null && !expectedHash.matches("[a-fA-F0-9]{64}")) {
                throw new IllegalArgumentException("MCVULKANRT_WATER_SWEEP_START_SHA256 must contain 64 hex digits");
            }
            this.expectedHash = expectedHash;
        }

        void observe(TerrainFrame terrain, CameraFrame camera, boolean atStart, boolean rendered, int missingChunks) {
            sectionCount = terrain == null ? 0 : terrain.optics().resident().size();
            if (terrain == null || !terrain.complete() || camera == null || !atStart) reset("starting camera/RT terrain");
            else if (!rendered || missingChunks != 0) reset("view chunks/renderer (missing=" + missingChunks + ")");
            else if (sectionCount < minimumSections || (requireWater && !routeWaterPublished(terrain))) reset("route optical sections");
            else observeSignature(camera.sequence, scene.sample(terrain, camera));
        }

        private boolean routeWaterPublished(TerrainFrame terrain) {
            boolean start = false, end = false;
            for (var section : terrain.optics().resident()) {
                long key = section.key();
                if (key != startSection && key != endSection) continue;
                for (var mesh : section.media()) {
                    if (mesh.profileId().equals("water")) {
                        start |= key == startSection;
                        end |= key == endSection;
                        break;
                    }
                }
            }
            return start && end;
        }

        private void reset(String reason) {
            stableFrames = 0;
            waitingFor = reason;
        }

        void observeSignature(long sequence, String current) {
            boolean changed = !current.equals(previous);
            if (changed) {
                previous = current;
                try {
                    hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                            .digest(current.getBytes(StandardCharsets.UTF_8)));
                } catch (NoSuchAlgorithmException e) {
                    throw new AssertionError(e);
                }
            }
            if (expectedHash != null && !expectedHash.equalsIgnoreCase(hash)) reset("reference start signature");
            else if (changed || sequence != lastSequence) {
                stableFrames = !changed && sequence == lastSequence + 1 ? Math.min(REQUIRED_FRAMES, stableFrames + 1) : 1;
                waitingFor = "stable frames";
            }
            lastSequence = sequence;
        }

        boolean ready() { return stableFrames == REQUIRED_FRAMES; }

        String status() {
            return "condition=" + waitingFor + " stable=" + stableFrames + "/" + REQUIRED_FRAMES
                    + " sections=" + sectionCount + " lastSampleSha256=" + hash + " expectedSha256=" + expectedHash;
        }
    }

    /** Capture-side only. No process-local mesh IDs, revision numbers or list ordering in the signatures. */
    static final class Scene {
        private final IdentityHashMap<OpticalMediumMesh, Long> meshes = new IdentityHashMap<>();
        private TerrainFrame.OpticalSections previous;
        private String apertures;

        private static long mix(long x) {
            x = (x ^ (x >>> 30)) * 0xbf58476d1ce4e5b9L;
            x = (x ^ (x >>> 27)) * 0x94d049bb133111ebL;
            return x ^ (x >>> 31);
        }

        private static long signature(OpticalMediumMesh mesh) {
            long hash = mesh.profileId().hashCode();
            var vertices = mesh.positionView();
            while (vertices.hasRemaining()) hash = hash * 31 + Float.floatToRawIntBits(vertices.get());
            var indices = mesh.indexView();
            while (indices.hasRemaining()) hash = hash * 31 + indices.get();
            return mix(hash * 31 + mesh.rasterIndexCount());
        }

        String sample(TerrainFrame terrain, CameraFrame camera) {
            if (terrain == null || !terrain.complete()) throw new AssertionError("Missing complete water-sweep terrain");
            var optics = terrain.optics();
            if (optics != previous) {
                var entries = new String[optics.resident().size()];
                int i = 0;
                for (var section : optics.resident()) {
                    long content = 0;
                    for (var mesh : section.media()) content += meshes.computeIfAbsent(mesh, Scene::signature);
                    entries[i++] = Long.toHexString(section.key()) + ":" + Long.toHexString(content);
                }
                Arrays.sort(entries);
                apertures = String.join(";", entries);
                previous = optics;
            }
            long hash = 0;
            int count = 0;
            for (var section : terrain.sections()) {
                if (Math.abs(section.x() + 8 - camera.x()) > 32 || Math.abs(section.y() + 8 - camera.y()) > 32
                        || Math.abs(section.z() + 8 - camera.z()) > 32) continue;
                var mesh = section.mesh();
                long key = net.minecraft.core.SectionPos.asLong(section.x() >> 4, section.y() >> 4, section.z() >> 4);
                hash += mix(mix(key) ^ mix(((long) mesh.shadowFingerprint << 32) | Integer.toUnsignedLong(mesh.vertexCount))
                        ^ mix(mesh.layer.ordinal()));
                count++;
            }
            return count + ":" + Long.toHexString(hash) + "," + apertures;
        }
    }

    private static BlockPos parse(String point) {
        String[] xyz = point.split("/", -1);
        if (xyz.length != 3) throw new IllegalArgumentException("Expected x/y/z water cell: " + point);
        return new BlockPos(Integer.parseInt(xyz[0]), Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2]));
    }

    static boolean enabled() { return points.length != 0; }

    // '-' means the section is absent, '0' means present but the point is outside its water volume.
    private static char at(TerrainFrame terrain, BlockPos point) {
        for (var section : terrain.optics().resident()) {
            int x = point.getX() - section.x(), y = point.getY() - section.y(), z = point.getZ() - section.z();
            if ((x | y | z) < 0 || x >= 16 || y >= 16 || z >= 16) continue;
            for (var mesh : section.media()) {
                if (mesh.profileId().equals("water") && mesh.contains(x + .5f, y + .5f, z + .5f)) return '1';
            }
            return '0';
        }
        return '-';
    }

    static boolean allPublished(TerrainFrame terrain) {
        if (terrain == null) return false;
        for (var point : points) if (at(terrain, point) != '1') return false;
        return true;
    }

    static void record(int frame, TerrainFrame terrain) {
        var mask = new StringBuilder(points.length);
        for (var point : points) mask.append(at(terrain, point));
        MCVulkanRTClient.LOG.info("WATER_SWEEP_RESIDENCY frame={} terrainSequence={} opticalRevision={} sectionCount={} waterCells={}",
                frame, terrain.sequence(), terrain.optics().revision(), terrain.optics().resident().size(), mask);
    }
}

package top.ceroxe.mcvulkanrt.terrain;

import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import top.ceroxe.mcvulkanrt.bridge.AtmosphericMedium;
import top.ceroxe.mcvulkanrt.bridge.TerrainMesh;

/** Tests the lower bound of the same distances used by the terrain shader. */
public record TerrainFogOcclusion(Vec3 camera, double sphericalEndSquared, double radialEndSquared, double verticalEnd) {
    // Leave room for camera-relative float transforms and interpolation near the fog boundary.
    private static final double DISTANCE_MARGIN = 1.0 / 256.0;

    public static @Nullable TerrainFogOcclusion create(Vec3 camera, FogData fog) {
        if (fog.color.w != 1.0f) return null;
        var air = fog.getData(AtmosphericMedium.KEY);
        // Exterior air uses exponential extinction in the terrain shader, with no finite opaque boundary.
        double sphere = air != null && !air.underwater() ? Double.POSITIVE_INFINITY
                : opaqueEnd(fog.environmentalStart, fog.environmentalEnd);
        double cylinder = opaqueEnd(fog.renderDistanceStart, fog.renderDistanceEnd);
        if (!Double.isFinite(sphere) && !Double.isFinite(cylinder)) return null;
        return new TerrainFogOcclusion(camera, sphere * sphere, cylinder * cylinder, cylinder);
    }

    public boolean covers(BlockPos origin, TerrainMesh mesh) {
        double x = distanceToInterval(origin.getX() - camera.x, mesh.minX, mesh.maxX);
        double y = distanceToInterval(origin.getY() - camera.y, mesh.minY, mesh.maxY);
        double z = distanceToInterval(origin.getZ() - camera.z, mesh.minZ, mesh.maxZ);
        double horizontalSquared = x * x + z * z;
        return y >= verticalEnd || horizontalSquared >= radialEndSquared || horizontalSquared + y * y >= sphericalEndSquared;
    }

    private static double distanceToInterval(double offset, float min, float max) {
        return Math.max(0, Math.max(offset + min, -offset - max));
    }

    private static double opaqueEnd(float start, float end) {
        return Float.isFinite(start) && Float.isFinite(end) && end > 0.0f && end < Float.MAX_VALUE
                ? Math.max(start, end) + DISTANCE_MARGIN : Double.POSITIVE_INFINITY;
    }
}

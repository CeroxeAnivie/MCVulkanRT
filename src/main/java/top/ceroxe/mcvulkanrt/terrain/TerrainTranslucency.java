package top.ceroxe.mcvulkanrt.terrain;

import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexSorting;
import java.util.function.Function;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import top.ceroxe.mcvulkanrt.RenderSettings;
import top.ceroxe.mcvulkanrt.terrain.TerrainFaceSplit.IndexLayout;

/** CPU positions belong to a single compiled mesh and survive release of its staging buffer. */
public final class TerrainTranslucency {
    private final float[] positions;
    private final @Nullable IndexLayout split;
    private volatile Camera uploaded;
    private volatile @Nullable TerrainPlaneOrder planeOrder;

    public interface Owner {
        @Nullable TerrainTranslucency mcvulkanrt$translucency();
        void mcvulkanrt$translucency(TerrainTranslucency geometry);
    }

    public record Camera(float x, float y, float z, boolean enabled) implements VertexSorting {
        public static Camera at(Vec3 eye, int originX, int originY, int originZ) {
            return new Camera((float)(eye.x - originX), (float)(eye.y - originY), (float)(eye.z - originZ),
                    RenderSettings.TERRAIN_TRANSLUCENT_SORTING.enabled());
        }

        @Override public int[] sort(CompactVectorArray centroids) {
            return VertexSorting.byDistance(x, y, z).sort(centroids);
        }
    }

    TerrainTranslucency(float[] positions, @Nullable IndexLayout split) {
        this.positions = positions;
        this.split = split;
    }

    public static @Nullable TerrainTranslucency capture(MeshData mesh) {
        var state = mesh.drawState();
        var position = state.format().getElement("Position");
        if (position == null || state.vertexCount() < 8) return null;
        var buffer = mesh.vertexBuffer();
        int offset = buffer.position() + position.offset();
        int stride = state.format().getVertexSize();
        float[] positions = new float[state.vertexCount() * 3];
        for (int i = 0; i < positions.length; i += 3, offset += stride) {
            positions[i] = buffer.getFloat(offset);
            positions[i + 1] = buffer.getFloat(offset + Float.BYTES);
            positions[i + 2] = buffer.getFloat(offset + 2 * Float.BYTES);
        }
        return new TerrainTranslucency(positions, null);
    }

    public static @Nullable TerrainTranslucency of(MeshData.@Nullable SortState state) {
        return state == null ? null : ((Owner)(Object)state).mcvulkanrt$translucency();
    }

    public boolean needsUpload(Camera camera) {
        Camera previous = uploaded;
        if (previous == null || previous.enabled != camera.enabled) return true;
        if (!camera.enabled || previous.equals(camera)) return false;
        if (Mth.floor(previous.x) != Mth.floor(camera.x) || Mth.floor(previous.y) != Mth.floor(camera.y)
                || Mth.floor(previous.z) != Mth.floor(camera.z)) return true;
        var planes = planeOrder;
        return planes != null && planes.crossedPlane(previous, camera);
    }

    public void uploaded(Camera camera) { uploaded = camera; }

    public int[] sort(Camera camera, CompactVectorArray centroids, Function<CompactVectorArray, int[]> originalSorting) {
        if (split != null) {
            return split.indices(camera.enabled() ? order(camera) : originalSorting.apply(split.originalCentroids()), camera.enabled());
        }
        return camera.enabled() ? order(camera) : originalSorting.apply(centroids);
    }

    float[] positions() { return positions; }

    public int[] order(Camera camera) {
        var planes = planeOrder;
        if (planes == null) {
            synchronized (this) {
                planes = planeOrder;
                if (planes == null) planeOrder = planes = new TerrainPlaneOrder(positions, split == null ? null : split.plane());
            }
        }
        return planes.order(camera);
    }
}

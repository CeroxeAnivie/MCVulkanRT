package top.ceroxe.mcvulkanrt.integration.authority;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Arrays;

/** Fixed-size primitive voxel input for exact G5/G7 Section compiler scenarios. */
public final class RtAssetCompilerTestVolume {
    private static final int HALO_SIDE = 18;
    private static final int CENTER_SIDE = 16;
    private static final int VOXEL_STRIDE = 3;
    private static final int FLUID_STRIDE = 3;

    private final int[] voxels = new int[HALO_SIDE * HALO_SIDE * HALO_SIDE * VOXEL_STRIDE];
    private final int[] fluidSurfaces = new int[CENTER_SIDE * CENTER_SIDE * CENTER_SIDE * FLUID_STRIDE];
    private final float[] shadeBrightness = new float[HALO_SIDE * HALO_SIDE * HALO_SIDE];
    private final byte[] shadingFlags = new byte[HALO_SIDE * HALO_SIDE * HALO_SIDE];
    private final byte[] aoTranslucency = new byte[20 * 20 * 20];
    private final int[] modelTints = new int[CENTER_SIDE * CENTER_SIDE * CENTER_SIDE * 4];
    private boolean ambientOcclusionEnabled = true;

    public RtAssetCompilerTestVolume() {
        int airId = Block.getId(Blocks.AIR.defaultBlockState());
        int emptyFluidId = Fluid.FLUID_STATE_REGISTRY.getId(Fluids.EMPTY.defaultFluidState());
        Arrays.fill(shadeBrightness, 1.0f);
        Arrays.fill(aoTranslucency, (byte) 1);
        for (int index = 0; index < HALO_SIDE * HALO_SIDE * HALO_SIDE; index++) {
            voxels[index * VOXEL_STRIDE] = airId;
            voxels[index * VOXEL_STRIDE + 1] = emptyFluidId;
        }
        for (int index = 0; index < CENTER_SIDE * CENTER_SIDE * CENTER_SIDE; index++) {
            fluidSurfaces[index * FLUID_STRIDE] = 0xffffff;
        }
    }

    public RtAssetCompilerTestVolume voxel(
            int x, int y, int z, int blockStateId, int fluidStateId, int packedLight
    ) {
        int index = haloIndex(x, y, z) * VOXEL_STRIDE;
        voxels[index] = blockStateId;
        voxels[index + 1] = fluidStateId;
        voxels[index + 2] = packedLight;
        BlockState state = Block.stateById(blockStateId);
        if (state == null) throw new IllegalArgumentException("blockStateId is not registered");
        boolean full = state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        shadeBrightness[index / VOXEL_STRIDE] =
                state.getShadeBrightness(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        boolean translucent = !state.isViewBlocking(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                || state.getLightDampening() == 0;
        shadingFlags[index / VOXEL_STRIDE] = (byte) (full ? 1 : 0);
        aoTranslucency[aoIndex(x, y, z)] = translucent ? (byte) 1 : 0;
        return this;
    }

    public RtAssetCompilerTestVolume voxelShading(
            int x, int y, int z, float brightness,
            boolean aoTranslucent, boolean collisionShapeFullBlock
    ) {
        if (!Float.isFinite(brightness) || brightness < 0.0f || brightness > 1.0f) {
            throw new IllegalArgumentException("brightness must be finite and within [0, 1]");
        }
        int index = haloIndex(x, y, z);
        shadeBrightness[index] = brightness;
        shadingFlags[index] = (byte) (collisionShapeFullBlock ? 1 : 0);
        aoTranslucency[aoIndex(x, y, z)] = aoTranslucent ? (byte) 1 : 0;
        return this;
    }

    public RtAssetCompilerTestVolume aoOcclusion(
            int x, int y, int z, boolean translucent
    ) {
        aoTranslucency[aoIndex(x, y, z)] = translucent ? (byte) 1 : 0;
        return this;
    }

    public RtAssetCompilerTestVolume ambientOcclusion(boolean enabled) {
        ambientOcclusionEnabled = enabled;
        return this;
    }

    public RtAssetCompilerTestVolume modelTint(
            int x, int y, int z, int offset, int rgb
    ) {
        if (offset < 0 || offset >= 4 || (rgb & 0xff00_0000) != 0) {
            throw new IllegalArgumentException("model tint offset or RGB value is invalid");
        }
        modelTints[centerIndex(x, y, z) * 4 + offset] = rgb;
        return this;
    }

    public RtAssetCompilerTestVolume fluidSurface(
            int x, int y, int z, int tintRgb, float flowX, float flowZ
    ) {
        if ((tintRgb & 0xff000000) != 0 || !Float.isFinite(flowX) || !Float.isFinite(flowZ)) {
            throw new IllegalArgumentException("fluid surface values are invalid");
        }
        int index = centerIndex(x, y, z) * FLUID_STRIDE;
        fluidSurfaces[index] = tintRgb;
        fluidSurfaces[index + 1] = Float.floatToRawIntBits(flowX);
        fluidSurfaces[index + 2] = Float.floatToRawIntBits(flowZ);
        return this;
    }

    int blockStateId(int x, int y, int z) {
        return voxels[haloIndex(x, y, z) * VOXEL_STRIDE];
    }

    int fluidStateId(int x, int y, int z) {
        return voxels[haloIndex(x, y, z) * VOXEL_STRIDE + 1];
    }

    int packedLight(int x, int y, int z) {
        return voxels[haloIndex(x, y, z) * VOXEL_STRIDE + 2];
    }

    float shadeBrightness(int x, int y, int z) {
        return shadeBrightness[haloIndex(x, y, z)];
    }

    boolean aoTranslucent(int x, int y, int z) {
        return aoTranslucency[aoIndex(x, y, z)] != 0;
    }

    boolean collisionShapeFullBlock(int x, int y, int z) {
        return (shadingFlags[haloIndex(x, y, z)] & 1) != 0;
    }

    boolean ambientOcclusionEnabled() {
        return ambientOcclusionEnabled;
    }

    int modelTint(int x, int y, int z, int offset) {
        if (offset < 0 || offset >= 4) throw new IndexOutOfBoundsException(offset);
        return modelTints[centerIndex(x, y, z) * 4 + offset];
    }

    int fluidTintRgb(int x, int y, int z) {
        return fluidSurfaces[centerIndex(x, y, z) * FLUID_STRIDE];
    }

    float fluidFlowX(int x, int y, int z) {
        return Float.intBitsToFloat(fluidSurfaces[centerIndex(x, y, z) * FLUID_STRIDE + 1]);
    }

    float fluidFlowZ(int x, int y, int z) {
        return Float.intBitsToFloat(fluidSurfaces[centerIndex(x, y, z) * FLUID_STRIDE + 2]);
    }

    private static int haloIndex(int x, int y, int z) {
        if (x < -1 || x > 16 || y < -1 || y > 16 || z < -1 || z > 16) {
            throw new IndexOutOfBoundsException("voxel is outside the one-cell Section halo");
        }
        return (x + 1) + HALO_SIDE * ((z + 1) + HALO_SIDE * (y + 1));
    }

    private static int centerIndex(int x, int y, int z) {
        if (x < 0 || x >= 16 || y < 0 || y >= 16 || z < 0 || z >= 16) {
            throw new IndexOutOfBoundsException("voxel is outside the center Section");
        }
        return x + CENTER_SIDE * (z + CENTER_SIDE * y);
    }

    private static int aoIndex(int x, int y, int z) {
        if (x < -2 || x > 17 || y < -2 || y > 17 || z < -2 || z > 17) {
            throw new IndexOutOfBoundsException("AO voxel is outside the two-cell shell");
        }
        return x + 2 + 20 * (y + 2) + 400 * (z + 2);
    }
}

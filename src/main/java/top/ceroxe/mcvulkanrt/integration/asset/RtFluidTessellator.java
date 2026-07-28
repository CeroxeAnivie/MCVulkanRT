package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.core.Direction;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.block.HalfTransparentBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionSnapshot;

/** Allocation-free translation of Minecraft 26.2 FluidRenderer geometry rules. */
final class RtFluidTessellator {
    private static final float MAX_FLUID_HEIGHT = 0.8888889f;
    private static final float FACE_OFFSET = 0.001f;

    private final RtFluidQuad quad = new RtFluidQuad();
    private RtSectionSnapshot snapshot;
    private RtAssetResourceGeneration resources;
    private Output output;
    private Fluid fluidType;
    private int x;
    private int y;
    private int z;

    RtAssetBuildStatus tesselate(
            RtSectionSnapshot snapshot,
            RtAssetResourceGeneration resources,
            int x,
            int y,
            int z,
            FluidState fluidState,
            RtResolvedFluidModel model,
            Output output
    ) {
        this.snapshot = snapshot;
        this.resources = resources;
        this.output = output;
        this.fluidType = fluidState.getType();
        this.x = x;
        this.y = y;
        this.z = z;
        try {
            return emitFluid(fluidState, model);
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            return RtAssetBuildStatus.INVALID_INPUT;
        } finally {
            this.snapshot = null;
            this.resources = null;
            this.output = null;
            this.fluidType = null;
        }
    }

    private RtAssetBuildStatus emitFluid(FluidState fluidState, RtResolvedFluidModel model) {
        BlockState self = blockState(x, y, z);
        BlockState down = blockState(x, y - 1, z);
        BlockState up = blockState(x, y + 1, z);
        BlockState north = blockState(x, y, z - 1);
        BlockState south = blockState(x, y, z + 1);
        BlockState west = blockState(x - 1, y, z);
        BlockState east = blockState(x + 1, y, z);
        FluidState downFluid = fluidState(x, y - 1, z);
        FluidState upFluid = fluidState(x, y + 1, z);
        FluidState northFluid = fluidState(x, y, z - 1);
        FluidState southFluid = fluidState(x, y, z + 1);
        FluidState westFluid = fluidState(x - 1, y, z);
        FluidState eastFluid = fluidState(x + 1, y, z);

        boolean renderUp = !same(upFluid);
        boolean renderDown = shouldRenderFace(self, Direction.DOWN, downFluid)
                && !occludedByNeighbor(Direction.DOWN, MAX_FLUID_HEIGHT, down);
        boolean renderNorth = shouldRenderFace(self, Direction.NORTH, northFluid);
        boolean renderSouth = shouldRenderFace(self, Direction.SOUTH, southFluid);
        boolean renderWest = shouldRenderFace(self, Direction.WEST, westFluid);
        boolean renderEast = shouldRenderFace(self, Direction.EAST, eastFluid);
        if (!(renderUp || renderDown || renderNorth || renderSouth || renderWest || renderEast)) {
            return null;
        }

        float selfHeight = height(x, y, z, self, fluidState);
        float northEast;
        float northWest;
        float southEast;
        float southWest;
        if (selfHeight >= 1.0f) {
            northEast = northWest = southEast = southWest = 1.0f;
        } else {
            float northHeight = height(x, y, z - 1, north, northFluid);
            float southHeight = height(x, y, z + 1, south, southFluid);
            float eastHeight = height(x + 1, y, z, east, eastFluid);
            float westHeight = height(x - 1, y, z, west, westFluid);
            northEast = averageHeight(selfHeight, northHeight, eastHeight, x + 1, y, z - 1);
            northWest = averageHeight(selfHeight, northHeight, westHeight, x - 1, y, z - 1);
            southEast = averageHeight(selfHeight, southHeight, eastHeight, x + 1, y, z + 1);
            southWest = averageHeight(selfHeight, southHeight, westHeight, x - 1, y, z + 1);
        }

        int tint = model.tinted() ? snapshot.fluidTintRgb(x, y, z) : 0xffffff;
        int topLight = maxLight(x, y, z);
        float bottom = renderDown ? FACE_OFFSET : 0.0f;
        if (renderUp && !occludedByNeighbor(Direction.UP,
                Math.min(Math.min(northWest, southWest), Math.min(southEast, northEast)), up)) {
            northWest -= FACE_OFFSET;
            southWest -= FACE_OFFSET;
            southEast -= FACE_OFFSET;
            northEast -= FACE_OFFSET;
            float flowX = snapshot.fluidFlowX(x, y, z);
            float flowZ = snapshot.fluidFlowZ(x, y, z);
            float u00;
            float v00;
            float u01;
            float v01;
            float u10;
            float v10;
            float u11;
            float v11;
            long material;
            if (flowX == 0.0f && flowZ == 0.0f) {
                material = model.stillMaterialId();
                u00 = 0.0f; v00 = 0.0f; u01 = 0.0f; v01 = 1.0f;
                u10 = 1.0f; v10 = 1.0f; u11 = 1.0f; v11 = 0.0f;
            } else {
                material = model.flowingMaterialId();
                float angle = (float) Math.atan2(flowZ, flowX) - (float) (Math.PI / 2.0);
                float s = (float) Math.sin(angle) * 0.25f;
                float c = (float) Math.cos(angle) * 0.25f;
                u00 = 0.5f - c - s; v00 = 0.5f - c + s;
                u01 = 0.5f - c + s; v01 = 0.5f + c + s;
                u10 = 0.5f + c + s; v10 = 0.5f + c - s;
                u11 = 0.5f + c - s; v11 = 0.5f - c - s;
            }
            if (!emitFace(Direction.UP, material, tint, topLight, shouldRenderBackwardUpFace(),
                    x, y + northWest, z, u00, v00,
                    x, y + southWest, z + 1, u01, v01,
                    x + 1, y + southEast, z + 1, u10, v10,
                    x + 1, y + northEast, z, u11, v11)) return RtAssetBuildStatus.INVALID_INPUT;
        }
        if (renderDown && !emitFace(Direction.DOWN, model.stillMaterialId(), tint,
                maxLight(x, y - 1, z), false,
                x, y + bottom, z, 0, 0,
                x + 1, y + bottom, z, 1, 0,
                x + 1, y + bottom, z + 1, 1, 1,
                x, y + bottom, z + 1, 0, 1)) return RtAssetBuildStatus.INVALID_INPUT;

        int sideLight = topLight;
        RtAssetBuildStatus sideStatus;
        sideStatus = emitSide(Direction.NORTH, renderNorth, north, northWest, northEast,
                x, x + 1, z + FACE_OFFSET, z + FACE_OFFSET, bottom, tint, sideLight, model);
        if (sideStatus != null) return sideStatus;
        sideStatus = emitSide(Direction.SOUTH, renderSouth, south, southEast, southWest,
                x + 1, x, z + 1 - FACE_OFFSET, z + 1 - FACE_OFFSET, bottom, tint, sideLight, model);
        if (sideStatus != null) return sideStatus;
        sideStatus = emitSide(Direction.WEST, renderWest, west, southWest, northWest,
                x + FACE_OFFSET, x + FACE_OFFSET, z + 1, z,
                bottom, tint, sideLight, model);
        if (sideStatus != null) return sideStatus;
        return emitSide(Direction.EAST, renderEast, east, northEast, southEast,
                x + 1 - FACE_OFFSET, x + 1 - FACE_OFFSET, z, z + 1,
                bottom, tint, sideLight, model);
    }

    private RtAssetBuildStatus emitSide(
            Direction direction, boolean render, BlockState neighbor,
            float height0, float height1, float x0, float x1, float z0, float z1,
            float bottom, int tint, int light, RtResolvedFluidModel model
    ) {
        if (!render || occludedByNeighbor(direction, Math.max(height0, height1), neighbor)) return null;
        boolean overlay = model.overlayMaterialId() >= 0L
                && (neighbor.getBlock() instanceof HalfTransparentBlock
                || neighbor.getBlock() instanceof LeavesBlock);
        long material = overlay ? model.overlayMaterialId() : model.flowingMaterialId();
        return emitFace(direction, material, tint, light, !overlay,
                x0, y + height0, z0, 0.0f, (1.0f - height0) * 0.5f,
                x1, y + height1, z1, 0.5f, (1.0f - height1) * 0.5f,
                x1, y + bottom, z1, 0.5f, 0.5f,
                x0, y + bottom, z0, 0.0f, 0.5f)
                ? null : RtAssetBuildStatus.INVALID_INPUT;
    }

    private boolean emitFace(
            Direction direction, long material, int tint, int light, boolean backFace,
            float x0, float y0, float z0, float u0, float v0,
            float x1, float y1, float z1, float u1, float v1,
            float x2, float y2, float z2, float u2, float v2,
            float x3, float y3, float z3, float u3, float v3
    ) {
        setVertex(0, x0, y0, z0, u0, v0);
        setVertex(1, x1, y1, z1, u1, v1);
        setVertex(2, x2, y2, z2, u2, v2);
        setVertex(3, x3, y3, z3, u3, v3);
        quad.direction = direction;
        quad.materialId = material;
        quad.tintRgb = tint;
        quad.packedLight = light;
        if (!output.emit(quad)) return false;
        if (!backFace) return true;
        swapVertex(1, 3);
        quad.direction = direction.getOpposite();
        return output.emit(quad);
    }

    private void setVertex(int index, float px, float py, float pz, float u, float v) {
        int p = index * 3;
        quad.positions[p] = px;
        quad.positions[p + 1] = py;
        quad.positions[p + 2] = pz;
        int t = index * 2;
        quad.uvs[t] = u;
        quad.uvs[t + 1] = v;
    }

    private void swapVertex(int left, int right) {
        for (int axis = 0; axis < 3; axis++) {
            float value = quad.positions[left * 3 + axis];
            quad.positions[left * 3 + axis] = quad.positions[right * 3 + axis];
            quad.positions[right * 3 + axis] = value;
        }
        for (int axis = 0; axis < 2; axis++) {
            float value = quad.uvs[left * 2 + axis];
            quad.uvs[left * 2 + axis] = quad.uvs[right * 2 + axis];
            quad.uvs[right * 2 + axis] = value;
        }
    }

    private float averageHeight(float self, float first, float second, int cx, int cy, int cz) {
        if (first >= 1.0f || second >= 1.0f) return 1.0f;
        float weighted = 0.0f;
        float weight = 0.0f;
        if (first > 0.0f || second > 0.0f) {
            float corner = height(cx, cy, cz, blockState(cx, cy, cz), fluidState(cx, cy, cz));
            if (corner >= 1.0f) return 1.0f;
            float cornerWeight = corner >= 0.8f ? 10.0f : corner >= 0.0f ? 1.0f : 0.0f;
            weighted += corner * cornerWeight;
            weight += cornerWeight;
        }
        float selfWeight = self >= 0.8f ? 10.0f : self >= 0.0f ? 1.0f : 0.0f;
        float firstWeight = first >= 0.8f ? 10.0f : first >= 0.0f ? 1.0f : 0.0f;
        float secondWeight = second >= 0.8f ? 10.0f : second >= 0.0f ? 1.0f : 0.0f;
        weighted += self * selfWeight + first * firstWeight + second * secondWeight;
        weight += selfWeight + firstWeight + secondWeight;
        if (!(weight > 0.0f)) throw new IllegalStateException("fluid corner has no height samples");
        return weighted / weight;
    }

    @SuppressWarnings("deprecation") // Exact Minecraft 26.2 FluidRenderer#getHeight semantic.
    private float height(int px, int py, int pz, BlockState state, FluidState fluid) {
        if (same(fluid)) {
            if (same(fluidState(px, py + 1, pz))) return 1.0f;
            return fluid.getOwnHeight();
        }
        return state.isSolid() ? -1.0f : 0.0f;
    }

    private boolean shouldRenderFace(BlockState self, Direction direction, FluidState neighborFluid) {
        return !same(neighborFluid) && !occludedByState(direction.getOpposite(), 1.0f, self);
    }

    private boolean occludedByNeighbor(Direction direction, float height, BlockState neighbor) {
        return occludedByState(direction, height, neighbor);
    }

    private static boolean occludedByState(Direction direction, float height, BlockState state) {
        VoxelShape occluder = state.getFaceOcclusionShape(direction.getOpposite());
        if (occluder == Shapes.empty()) return false;
        if (occluder == Shapes.block()) return direction != Direction.UP || height == 1.0f;
        return Shapes.blockOccludes(Shapes.box(0.0, 0.0, 0.0, 1.0, height, 1.0),
                occluder, direction);
    }

    private boolean same(FluidState state) {
        return state.getType().isSame(fluidType);
    }

    private BlockState blockState(int px, int py, int pz) {
        BlockState state = resources.rawBlockState(snapshot.blockStateId(px, py, pz));
        if (state == null) throw new IllegalStateException("missing block state in fluid halo");
        return state;
    }

    private FluidState fluidState(int px, int py, int pz) {
        FluidState state = Fluid.FLUID_STATE_REGISTRY.byId(snapshot.fluidStateId(px, py, pz));
        if (state == null) throw new IllegalStateException("missing fluid state in halo");
        return state;
    }

    private int maxLight(int px, int py, int pz) {
        return LightCoordsUtil.max(snapshot.packedLight(px, py, pz),
                snapshot.packedLight(px, py + 1, pz));
    }

    private boolean shouldRenderBackwardUpFace() {
        for (int offsetX = -1; offsetX <= 1; offsetX++) {
            for (int offsetZ = -1; offsetZ <= 1; offsetZ++) {
                FluidState fluid = fluidState(x + offsetX, y + 1, z + offsetZ);
                BlockState block = blockState(x + offsetX, y + 1, z + offsetZ);
                if (!same(fluid) && !block.isSolidRender()) return true;
            }
        }
        return false;
    }

    interface Output {
        boolean emit(RtFluidQuad quad);
    }
}

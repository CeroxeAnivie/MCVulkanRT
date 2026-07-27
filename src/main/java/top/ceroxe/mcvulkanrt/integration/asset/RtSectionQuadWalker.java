package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionSnapshot;

/** Allocation-free deterministic traversal shared by the preflight and emission passes. */
final class RtSectionQuadWalker implements RtPartCollector {
    static final int MAX_QUADS = 1 << 18;

    private final RandomSource random = RandomSource.create(0L);
    private final byte[] faceVisibility = new byte[Direction.values().length];
    private RtSectionSnapshot snapshot;
    private RtAssetResourceGeneration resources;
    private RtSectionQuadVisitor visitor;
    private BlockState blockState;
    private int blockX;
    private int blockY;
    private int blockZ;
    private int quadCount;
    private RtAssetBuildStatus status;

    WalkResult walk(
            RtSectionSnapshot snapshot,
            RtAssetResourceGeneration resources,
            RtSectionQuadVisitor visitor
    ) {
        this.snapshot = snapshot;
        this.resources = resources;
        this.visitor = visitor;
        quadCount = 0;
        status = null;
        for (int z = 0; z < 16 && status == null; z++) {
            for (int y = 0; y < 16 && status == null; y++) {
                for (int x = 0; x < 16 && status == null; x++) walkBlock(x, y, z);
            }
        }
        RtAssetBuildStatus terminal = status;
        clearReferences();
        return new WalkResult(terminal, quadCount);
    }

    @Override
    public void accept(int partId) {
        if (status != null) return;
        RtResolvedPart part;
        try {
            part = resources.part(partId);
        } catch (IndexOutOfBoundsException invalid) {
            status = RtAssetBuildStatus.INVALID_INPUT;
            return;
        }
        if (part.ambientOcclusion()) {
            status = RtAssetBuildStatus.BLOCKED_AMBIENT_OCCLUSION;
            return;
        }
        for (Direction direction : Direction.values()) {
            if (!visible(direction)) continue;
            emit(part.rawQuads(direction.ordinal()), direction);
            if (status != null) return;
        }
        emit(part.rawQuads(RtResolvedPart.UNCULLED_BUCKET), null);
    }

    private void walkBlock(int x, int y, int z) {
        int blockStateId = snapshot.blockStateId(x, y, z);
        blockState = resources.rawBlockState(blockStateId);
        if (blockState == null) {
            status = RtAssetBuildStatus.INVALID_INPUT;
            return;
        }
        int fluidStateId = snapshot.fluidStateId(x, y, z);
        FluidState fluidState = Fluid.FLUID_STATE_REGISTRY.byId(fluidStateId);
        if (fluidState == null) {
            status = RtAssetBuildStatus.INVALID_INPUT;
            return;
        }
        if (!fluidState.isEmpty()) {
            status = RtAssetBuildStatus.BLOCKED_FLUID_ASSETS;
            return;
        }
        // Vanilla SectionCompiler skips air before model lookup and only tesselates MODEL render
        // shapes. Resource catalogs may legally expose a missing-model fallback for invisible
        // states; consulting that fallback would fabricate quads and AO/animation requirements.
        if (blockState.isAir() || blockState.getRenderShape() != RenderShape.MODEL) return;
        RtResolvedModel model = resources.model(blockStateId);
        if (model == null) {
            status = RtAssetBuildStatus.INVALID_INPUT;
            return;
        }
        blockX = x;
        blockY = y;
        blockZ = z;
        java.util.Arrays.fill(faceVisibility, (byte) 0);
        random.setSeed(snapshot.modelSeed(x, y, z));
        model.collectParts(random, this);
    }

    private boolean visible(Direction direction) {
        int index = direction.ordinal();
        byte cached = faceVisibility[index];
        if (cached != 0) return cached > 0;
        int neighborX = blockX + direction.getStepX();
        int neighborY = blockY + direction.getStepY();
        int neighborZ = blockZ + direction.getStepZ();
        BlockState neighbor = resources.rawBlockState(
                snapshot.blockStateId(neighborX, neighborY, neighborZ)
        );
        if (neighbor == null) {
            status = RtAssetBuildStatus.INVALID_INPUT;
            return false;
        }
        boolean visible = Block.shouldRenderFace(blockState, neighbor, direction);
        faceVisibility[index] = visible ? (byte) 1 : (byte) -1;
        return visible;
    }

    private void emit(RtResolvedQuad[] quads, Direction culledDirection) {
        for (RtResolvedQuad quad : quads) {
            if (quad.animated()) {
                status = RtAssetBuildStatus.BLOCKED_ANIMATION_CLOCK;
                return;
            }
            if (++quadCount > MAX_QUADS) {
                status = RtAssetBuildStatus.INVALID_INPUT;
                return;
            }
            if (visitor == null) continue;
            Direction lightDirection = culledDirection;
            if (lightDirection == null) {
                Direction quadDirection = Direction.values()[quad.faceDirection()];
                if (liesOnBoundary(quad, quadDirection)) lightDirection = quadDirection;
            }
            int lightX = blockX;
            int lightY = blockY;
            int lightZ = blockZ;
            if (lightDirection != null) {
                lightX += lightDirection.getStepX();
                lightY += lightDirection.getStepY();
                lightZ += lightDirection.getStepZ();
            }
            visitor.visit(quad, blockX, blockY, blockZ, lightX, lightY, lightZ);
        }
    }

    private static boolean liesOnBoundary(RtResolvedQuad quad, Direction direction) {
        int axis = switch (direction.getAxis()) {
            case X -> 0;
            case Y -> 1;
            case Z -> 2;
        };
        float expected = direction.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 1.0F : 0.0F;
        for (int vertex = 0; vertex < 4; vertex++) {
            if (Math.abs(quad.position(vertex, axis) - expected) > 1.0E-5F) return false;
        }
        return true;
    }

    private void clearReferences() {
        snapshot = null;
        resources = null;
        visitor = null;
        blockState = null;
    }

    record WalkResult(RtAssetBuildStatus status, int quadCount) {
        boolean passed() {
            return status == null;
        }
    }
}

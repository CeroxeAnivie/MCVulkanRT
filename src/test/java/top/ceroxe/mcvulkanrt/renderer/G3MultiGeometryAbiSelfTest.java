package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;
import java.util.Set;
import top.ceroxe.rt.renderer.api.AccelerationStructureBuildMode;
import top.ceroxe.rt.renderer.api.AccelerationStructureKind;
import top.ceroxe.rt.renderer.api.AccelerationStructureResource;
import top.ceroxe.rt.renderer.api.AccelerationStructureTriangleGeometry;
import top.ceroxe.rt.renderer.api.BufferResource;
import top.ceroxe.rt.renderer.api.BufferUsage;
import top.ceroxe.rt.renderer.api.ByteRange;
import top.ceroxe.rt.renderer.api.BuildBottomLevelAccelerationStructureCommand;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.ResourceGenerationKey;
import top.ceroxe.rt.renderer.api.ResourceSlice;
import top.ceroxe.rt.renderer.api.ResourceVersion;

/** Stage 4 gate for ordered BLAS geometry and metadata ABI. */
public final class G3MultiGeometryAbiSelfTest {
    private G3MultiGeometryAbiSelfTest() {}
    public static void main(String[] args) {
        G3MultiGeometryAbi.Layout layout = G3MultiGeometryAbi.validate(List.of(
                new G3MultiGeometryAbi.Segment(0, 36, 0, 12, 0, 0),
                new G3MultiGeometryAbi.Segment(256, 72, 32, 24, 1, 1)));
        require(layout.segments().size() == 2, "two geometry segments were not retained");
        require(layout.forShaderGeometryIndex(1).vertexOffset() == 256, "shader geometry index mapped to wrong arena offset");
        expectFailure(() -> G3MultiGeometryAbi.validate(List.of(
                new G3MultiGeometryAbi.Segment(0, 36, 0, 12, 1, 0))), "metadata slot mismatch was accepted");
        expectFailure(() -> layout.forShaderGeometryIndex(2), "out-of-range geometry index was accepted");

        BufferResource vertices = new BufferResource(new RenderResourceId(0x6400L), ResourceVersion.initial(), 512L,
                Set.of(BufferUsage.VERTEX, BufferUsage.ACCELERATION_STRUCTURE_BUILD_INPUT));
        BufferResource indices = new BufferResource(new RenderResourceId(0x6401L), ResourceVersion.initial(), 128L,
                Set.of(BufferUsage.INDEX, BufferUsage.ACCELERATION_STRUCTURE_BUILD_INPUT));
        AccelerationStructureTriangleGeometry geometryA = geometry(vertices, indices, 0L, 0L, 36L, 12L);
        AccelerationStructureTriangleGeometry geometryB = geometry(vertices, indices, 256L, 32L, 72L, 24L);
        AccelerationStructureResource blas = new AccelerationStructureResource(new RenderResourceId(0x6402L),
                ResourceVersion.initial(), AccelerationStructureKind.BOTTOM_LEVEL, false);
        BuildBottomLevelAccelerationStructureCommand command = new BuildBottomLevelAccelerationStructureCommand(
                blas, AccelerationStructureBuildMode.BUILD, List.of(geometryA, geometryB));
        G3MultiGeometryAbi.Layout commandLayout = G3MultiGeometryAbi.validate(command, layout.segments());
        require(commandLayout.forShaderGeometryIndex(0).indexOffset() == 0L,
                "first geometry index arena offset changed during command projection");
        require(commandLayout.forShaderGeometryIndex(1).indexOffset() == 32L,
                "second geometry index arena offset changed during command projection");
        expectFailure(() -> G3MultiGeometryAbi.validate(command,
                List.of(layout.segments().get(0), new G3MultiGeometryAbi.Segment(128, 72, 32, 24, 1, 1))),
                "metadata range mismatch was accepted");
        expectFailure(() -> G3MultiGeometryAbi.validate(List.of(layout.segments().get(1), layout.segments().get(0)),
                command.geometries()), "reordered metadata was accepted");
        expectFailure(() -> G3MultiGeometryAbi.validate(
                java.util.Collections.nCopies(1025, layout.segments().get(0))),
                "unbounded geometry metadata was accepted");
        System.out.println("G3_MULTI_GEOMETRY_ABI_OK segments=2 order=validated ranges=validated customIndex=validated");
    }

    private static AccelerationStructureTriangleGeometry geometry(BufferResource vertices, BufferResource indices,
            long vertexOffset, long indexOffset, long vertexBytes, long indexBytes) {
        ResourceSlice.BufferSlice vertexSlice = new ResourceSlice.BufferSlice(vertices,
                new ByteRange(vertexOffset, vertexBytes));
        ResourceSlice.BufferSlice indexSlice = new ResourceSlice.BufferSlice(indices,
                new ByteRange(indexOffset, indexBytes));
        return new AccelerationStructureTriangleGeometry(vertexSlice, 12, (int) (vertexBytes / 12), indexSlice,
                top.ceroxe.rt.renderer.api.AccelerationStructureIndexFormat.UINT32, (int) (indexBytes / 4));
    }
    private static void expectFailure(Runnable action, String message) {
        try { action.run(); } catch (RuntimeException expected) { return; }
        throw new AssertionError(message);
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}

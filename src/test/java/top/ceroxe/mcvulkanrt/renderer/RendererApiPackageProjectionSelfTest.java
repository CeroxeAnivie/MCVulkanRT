package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;
import java.util.Map;
import java.util.Set;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceDescriptor;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame;
import top.ceroxe.rt.renderer.api.AccelerationStructureTriangleGeometry;
import top.ceroxe.rt.renderer.api.BufferResource;
import top.ceroxe.rt.renderer.api.BufferUsage;
import top.ceroxe.rt.renderer.api.ByteRange;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.ResourceGenerationKey;
import top.ceroxe.rt.renderer.api.ResourceSlice;
import top.ceroxe.rt.renderer.api.ResourceVersion;

/** Focused proof that G3 accepts only complete G2 world packages. */
public final class RendererApiPackageProjectionSelfTest {
    private RendererApiPackageProjectionSelfTest() {
    }

    public static void main(String[] args) {
        SemanticFramePackage rejected = SemanticFramePackage.rejected(1L, "fixture rejection");
        RendererApiPackageProjection.Result result = RendererApiPackageProjection.project(rejected);
        require(!result.frame().complete(), "rejected G2 package crossed the G3 completeness gate");
        require(result.frame().rejection() != null, "G3 projection lost the G2 rejection reason");

        RendererApiResourceTable resources = new RendererApiResourceTable(8);
        SemanticResourceId id = new SemanticResourceId(71L);
        resources.register(id, new SemanticResourceDescriptor.Buffer(0L, 64L));
        ResourceGenerationKey generation = resources.generation(id);
        resources.acknowledgeChangedResources(resources.changedResources());
        require(resources.closeIfPresent(id).orElseThrow().equals(generation),
                "published resource close did not return its generation");
        require(resources.changedRetirements().get(id).equals(generation),
                "published resource close did not stage an API retirement");

        SemanticResourceId unpublished = new SemanticResourceId(72L);
        resources.register(unpublished, new SemanticResourceDescriptor.Buffer(0L, 64L));
        resources.closeIfPresent(unpublished);
        require(!resources.changedRetirements().containsKey(unpublished),
                "unpublished resource close manufactured an API retirement");
        verifyResourceGenerationReplacement();
        verifyBlasPlannerLifecycle();
        System.out.println("G3_PACKAGE_PROJECTION_OK source=G2_SemanticFramePackage_ONLY");
    }

    private static void verifyResourceGenerationReplacement() {
        RendererApiResourceTable resources = new RendererApiResourceTable(4);
        SemanticResourceId id = new SemanticResourceId(73L);
        resources.register(id, new SemanticResourceDescriptor.Buffer(0L, 64L));
        BufferResource oldResource = resources.buffer(id);
        resources.acknowledgeChangedResources(resources.changedResources());

        resources.mergeSemanticSnapshots(Map.of(id, new SemanticWorldFrame.ResourceFact(id,
                new SemanticResourceDescriptor.Buffer(0L, 128L), 1L)));
        BufferResource replacement = resources.buffer(id);
        require(replacement.version().value() == oldResource.version().value() + 1L,
                "descriptor replacement did not create exactly one new API generation");
        require(resources.changedRetirements().get(id).equals(ResourceGenerationKey.of(oldResource)),
                "replacement lost the published predecessor retirement");
        expectFailure(() -> resources.mergeSemanticSnapshots(Map.of(id, new SemanticWorldFrame.ResourceFact(id,
                new SemanticResourceDescriptor.Buffer(0L, 256L), 2L))),
                "second replacement overwrote an unacknowledged retirement");

        resources.acknowledgeChangedResources(resources.changedResources());
        resources.acknowledgeChangedRetirements(resources.changedRetirements());
        require(resources.changedRetirements().isEmpty(), "predecessor retirement was not acknowledged exactly once");
        ResourceGenerationKey activeGeneration = ResourceGenerationKey.of(replacement);
        require(resources.closeIfPresent(id).orElseThrow().equals(activeGeneration),
                "active replacement did not close to its exact generation");
        resources.acknowledgeChangedRetirements(resources.changedRetirements());
        require(resources.size() == 0, "retired replacement remained resident in the resource table");
    }

    private static void verifyBlasPlannerLifecycle() {
        RayTracingGeometryMapper.MappedGeometry geometryA = geometry(101L, 1L);
        RayTracingGeometryMapper.MappedGeometry geometryB = geometry(102L, 1L);
        RayTracingGeometryMapper.MappedGeometry geometryB2 = geometry(102L, 2L);
        RayTracingGeometryMapper.MappedGeometry geometryC = geometry(103L, 1L);
        try (RtAccelerationStructurePlanner planner = new RtAccelerationStructurePlanner(2)) {
            planner.beginFrame();
            RtAccelerationStructurePlanner.Plan first = planner.resolve(geometryA);
            require(first.changed() && first.build().isPresent() && first.predecessor().isEmpty(),
                    "first BLAS identity was not staged as a new build");
            require(planner.retireUnused().isEmpty(), "first accepted scene retired a nonexistent predecessor");
            planner.commit();
            require(planner.size() == 1, "first accepted BLAS was not retained");

            planner.beginFrame();
            RtAccelerationStructurePlanner.Plan reused = planner.resolve(geometryA);
            require(!reused.changed() && reused.resource().equals(first.resource()),
                    "unchanged geometry did not reuse its accepted BLAS");
            require(planner.retireUnused().isEmpty(), "reused BLAS was incorrectly retired");
            planner.commit();

            planner.beginFrame();
            RtAccelerationStructurePlanner.Plan replacementScene = planner.resolve(geometryB);
            List<top.ceroxe.rt.renderer.api.AccelerationStructureResource> stale = planner.retireUnused();
            require(stale.equals(List.of(first.resource())), "scene replacement did not retire the old BLAS exactly once");
            planner.commit();
            require(planner.size() == 1, "accepted BLAS state retained historical scene geometry");

            planner.beginFrame();
            RtAccelerationStructurePlanner.Plan rejected = planner.resolve(geometryC);
            require(planner.retireUnused().equals(List.of(replacementScene.resource())),
                    "rejected scene did not stage the currently accepted BLAS retirement");
            planner.rollback();
            require(planner.size() == 1, "rejected scene mutated accepted BLAS state");

            planner.beginFrame();
            RtAccelerationStructurePlanner.Plan afterRollback = planner.resolve(geometryB);
            require(!afterRollback.changed() && afterRollback.resource().equals(replacementScene.resource()),
                    "rollback lost the previous accepted BLAS");
            require(planner.retireUnused().isEmpty(), "rollback left a stale retirement marker");
            planner.commit();

            planner.beginFrame();
            RtAccelerationStructurePlanner.Plan versionReplacement = planner.resolve(geometryB2);
            require(versionReplacement.changed()
                            && versionReplacement.predecessor().orElseThrow().equals(replacementScene.resource()),
                    "content-version replacement did not expose its predecessor");
            require(planner.retireUnused().isEmpty(),
                    "content-version predecessor was duplicated as an unused-identity retirement");
            planner.commit();
            require(planner.size() == 1, "content-version replacement retained both BLAS versions");

            require(rejected.resource().equals(versionReplacement.resource()),
                    "rollback did not reclaim the unsubmitted BLAS identity");
        }

        try (RtAccelerationStructurePlanner planner = new RtAccelerationStructurePlanner(1)) {
            planner.beginFrame();
            planner.resolve(geometryA);
            planner.retireUnused();
            planner.commit();
            planner.beginFrame();
            planner.resolve(geometryB);
            require(planner.retireUnused().size() == 1,
                    "single-entry planner could not replace its entire accepted scene");
            planner.commit();
            require(planner.size() == 1, "single-entry planner exceeded its accepted-scene capacity");
        }

        try (RtAccelerationStructurePlanner planner = new RtAccelerationStructurePlanner(1)) {
            planner.beginFrame();
            RtAccelerationStructurePlanner.Plan grouped = planner.resolve(List.of(geometryA, geometryB));
            require(grouped.build().orElseThrow().geometries().size() == 2,
                    "grouped BLAS did not preserve both ordered geometry segments");
            planner.retireUnused();
            planner.commit();
            planner.beginFrame();
            RtAccelerationStructurePlanner.Plan reused = planner.resolve(List.of(geometryA, geometryB));
            require(!reused.changed() && reused.resource().equals(grouped.resource()),
                    "unchanged grouped BLAS was rebuilt");
            planner.retireUnused();
            planner.commit();
        }
    }

    private static RayTracingGeometryMapper.MappedGeometry geometry(long resourceId, long contentVersion) {
        ResourceVersion version = new ResourceVersion(contentVersion);
        BufferResource vertices = new BufferResource(new RenderResourceId(resourceId), version, 36L,
                Set.of(BufferUsage.VERTEX, BufferUsage.ACCELERATION_STRUCTURE_BUILD_INPUT));
        ResourceSlice.BufferSlice vertexSlice = new ResourceSlice.BufferSlice(vertices, new ByteRange(0L, 36L));
        AccelerationStructureTriangleGeometry triangles = new AccelerationStructureTriangleGeometry(
                vertexSlice, 12, 3, null, null, 0);
        RayTracingGeometryMapper.PositionBinding position =
                new RayTracingGeometryMapper.PositionBinding(0, "Position", 0);
        RayTracingGeometryMapper.GeometryKey key = new RayTracingGeometryMapper.GeometryKey(
                new SemanticResourceId(resourceId), contentVersion, 0L, 36L,
                null, 0L, 0L, 0L, null, 12, 3, 3, 0, position);
        return new RayTracingGeometryMapper.MappedGeometry(key, triangles,
                new RayTracingGeometryMapper.ShaderGeometry(vertexSlice, 0L));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void expectFailure(Runnable action, String message) {
        try {
            action.run();
        } catch (RuntimeException expected) {
            return;
        }
        throw new AssertionError(message);
    }
}

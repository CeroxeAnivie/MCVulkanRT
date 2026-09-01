package top.ceroxe.mcvulkanrt.renderer;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import top.ceroxe.mcvulkanrt.semantic.SemanticAssetView;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.SemanticReplayOracle;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame;
import top.ceroxe.rt.renderer.api.AccelerationStructureBuildMode;
import top.ceroxe.rt.renderer.api.AccelerationStructureResource;
import top.ceroxe.rt.renderer.api.BuildBottomLevelAccelerationStructureCommand;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.TextureAspect;
import top.ceroxe.rt.renderer.api.TextureDimension;
import top.ceroxe.rt.renderer.api.TextureFormat;
import top.ceroxe.rt.renderer.api.TextureResource;
import top.ceroxe.rt.renderer.api.TextureSubresourceRange;
import top.ceroxe.rt.renderer.api.TextureUsage;
import top.ceroxe.rt.renderer.api.TextureView;
import top.ceroxe.rt.renderer.api.TextureViewDimension;

/**
 * Stage-6 admission for a bounded full-draw batch.
 *
 * <p>The sealed G2 package is the only input.  Admission never falls back to a diagnostic
 * payload, a guessed vertex stream, or a second capture path.  A rejected package is represented
 * by an immutable result and cannot produce RendererAPI commands.</p>
 */
public final class G3FullDrawPackageAdmission {
    public static final Limits DEFAULT_LIMITS = new Limits(4096, 1024, 256L << 20, 65536);

    private G3FullDrawPackageAdmission() {
    }

    public static Admission admit(SemanticFramePackage source) {
        return admit(source, DEFAULT_LIMITS);
    }

    public static Admission admit(SemanticFramePackage source, Limits limits) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(limits, "limits");
        if (!source.complete()) return Admission.rejected(source, "G2 package is incomplete: "
                + source.firstRejectionReason());
        SemanticReplayOracle.Result oracle = source.oracleVerification();
        if (!oracle.valid()) return Admission.rejected(source, "G2 package oracle rejected: "
                + oracle.failure());
        RendererApiPackageProjection.Result projection = RendererApiPackageProjection.project(source);
        return admit(projection, limits);
    }

    /**
     * Admits against the runtime's persistent resource/planner state. The working resource table
     * is copied first, so a rejected package cannot mutate the previously accepted scene or leave
     * unsubmitted generations resident.
     */
    static Admission admit(SemanticFramePackage source, Limits limits,
            RendererApiResourceTable persistentResources, RtAccelerationStructurePlanner persistentPlanner) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(limits, "limits");
        Objects.requireNonNull(persistentResources, "persistentResources");
        Objects.requireNonNull(persistentPlanner, "persistentPlanner");
        if (!source.complete()) return Admission.rejected(source, "G2 package is incomplete: "
                + source.firstRejectionReason());
        SemanticReplayOracle.Result oracle = source.oracleVerification();
        if (!oracle.valid()) return Admission.rejected(source, "G2 package oracle rejected: "
                + oracle.failure());
        RendererApiPackageProjection.Result projection = RendererApiPackageProjection.project(source, persistentResources);
        if (!projection.frame().complete()) return admit(projection, limits);
        RendererApiResourceTable working = persistentResources.snapshotAll();
        try {
            working.mergeSemanticSnapshots(projection.frame().resources());
            return admit(projection, limits, working, persistentPlanner, false);
        } catch (RuntimeException failure) {
            return Admission.rejected(null, "persistent G3 admission rejected: " + failure.getMessage());
        }
    }

    static Admission admit(RendererApiPackageProjection.Result projection, Limits limits) {
        Objects.requireNonNull(projection, "projection");
        Objects.requireNonNull(limits, "limits");
        SemanticWorldFrame frame = projection.frame();
        SemanticAssetView assets = projection.assets();
        if (!frame.complete()) return Admission.rejected(null, "G2 projection rejected: " + frame.rejection());
        if (frame.draws().isEmpty()) return Admission.rejected(null, "package has no executable draws");
        if (frame.draws().size() > limits.maxDraws()) {
            return Admission.rejected(null, "draw count exceeds stage-6 bound: " + frame.draws().size());
        }
        if (frame.width() > limits.maxWidth() || frame.height() > limits.maxHeight()) {
            return Admission.rejected(null, "present extent exceeds stage-6 bound");
        }
        long ownedBytes = assets.ownedBytes();
        if (ownedBytes < 0L || ownedBytes > limits.maxOwnedBytes()) {
            return Admission.rejected(null, "owned package bytes exceed stage-6 bound: " + ownedBytes);
        }
        if (frame.resources().size() > limits.maxResources()) {
            return Admission.rejected(null, "resource count exceeds stage-6 bound: " + frame.resources().size());
        }

        RendererApiResourceTable resources;
        try {
            resources = RendererApiResourceTable.fromSemanticSnapshots(frame.resources(), limits.maxResources());
        } catch (RuntimeException failure) {
            return Admission.rejected(null, "resource projection rejected: " + failure.getMessage());
        }
        if (projection.presentedTextureView().isEmpty()) {
            return Admission.rejected(null, "package has no exact presented texture view");
        }
        TextureView output = providerOutput(frame);

        RtAccelerationStructurePlanner planner = new RtAccelerationStructurePlanner(limits.maxGeometries());
        try {
            return admit(projection, limits, resources, planner, true);
        } finally {
            planner.close();
        }
    }

    private static Admission admit(RendererApiPackageProjection.Result projection, Limits limits,
            RendererApiResourceTable resources, RtAccelerationStructurePlanner planner,
            boolean commitPlanner) {
        Objects.requireNonNull(projection, "projection");
        Objects.requireNonNull(limits, "limits");
        Objects.requireNonNull(resources, "resources");
        Objects.requireNonNull(planner, "planner");
        SemanticWorldFrame frame = projection.frame();
        SemanticAssetView assets = projection.assets();
        if (!frame.complete()) return Admission.rejected(null, "G2 projection rejected: " + frame.rejection());
        if (frame.draws().isEmpty()) return Admission.rejected(null, "package has no executable draws");
        if (frame.draws().size() > limits.maxDraws()) {
            return Admission.rejected(null, "draw count exceeds stage-6 bound: " + frame.draws().size());
        }
        if (frame.width() > limits.maxWidth() || frame.height() > limits.maxHeight()) {
            return Admission.rejected(null, "present extent exceeds stage-6 bound");
        }
        long ownedBytes = assets.ownedBytes();
        if (ownedBytes < 0L || ownedBytes > limits.maxOwnedBytes()) {
            return Admission.rejected(null, "owned package bytes exceed stage-6 bound: " + ownedBytes);
        }
        if (frame.resources().size() > limits.maxResources()) {
            return Admission.rejected(null, "resource count exceeds stage-6 bound: " + frame.resources().size());
        }
        if (projection.presentedTextureView().isEmpty()) {
            return Admission.rejected(null, "package has no exact presented texture view");
        }
        TextureView output = providerOutput(frame);
        ArrayList<DrawPlan> plans = new ArrayList<>(frame.draws().size());
        try {
            planner.beginFrame();
            List<AccelerationStructureResource> retiredBlas;
            ArrayList<RayTracingGeometryMapper.MappedGeometry> mappedGeometries =
                    new ArrayList<>(frame.draws().size());
            ArrayList<String> blockers = new ArrayList<>();
            for (int drawIndex = 0; drawIndex < frame.draws().size(); drawIndex++) {
                SemanticWorldFrame.Draw draw = frame.draws().get(drawIndex);
                try {
                    RayTracingGeometryMapper.PositionBinding position = positionBinding(draw);
                    RayTracingGeometryMapper.MappedGeometry mapped = RayTracingGeometryMapper.map(
                            resources, draw, position, assets);
                    mappedGeometries.add(mapped);
                } catch (RuntimeException failure) {
                    blockers.add("draw[" + drawIndex + "] topology=" + draw.pipeline().topology()
                            + " count=" + draw.elementCount() + " indexed=" + draw.indexed()
                            + ": " + String.valueOf(failure.getMessage()));
                }
            }
            if (!blockers.isEmpty()) {
                planner.rollback();
                return Admission.rejected(null, "RT blockers=" + String.join(" | ", blockers));
            }
            // One ordered multi-geometry BLAS is the retained scene identity for this package.
            // Draws remain separate semantic facts, but they must not allocate one AS per draw.
            RtAccelerationStructurePlanner.Plan blas = planner.resolve(mappedGeometries);
            Optional<BuildBottomLevelAccelerationStructureCommand> build = blas.changed()
                    ? Optional.of(new BuildBottomLevelAccelerationStructureCommand(blas.resource(),
                            AccelerationStructureBuildMode.BUILD,
                            mappedGeometries.stream().map(RayTracingGeometryMapper.MappedGeometry::geometry).toList()))
                    : Optional.empty();
            for (int drawIndex = 0; drawIndex < frame.draws().size(); drawIndex++) {
                plans.add(new DrawPlan(frame.draws().get(drawIndex), mappedGeometries.get(drawIndex), blas, build));
            }
            retiredBlas = planner.retireUnused();
            if (commitPlanner) planner.commit();
            return Admission.accepted(frame, resources, assets, output, plans, ownedBytes,
                    projection.closedResources(), retiredBlas);
        } catch (RuntimeException failure) {
            planner.rollback();
            return Admission.rejected(null, "draw admission rejected: " + failure.getMessage());
        }
    }

    static TextureView providerOutput(SemanticWorldFrame frame) {
        // One renderer-owned output identity is reused across package intervals. A package
        // sequence is evidence, not a reason to allocate another native image every frame.
        long id = 0x6f00_0000_0000_0001L;
        TextureResource texture = new TextureResource(new RenderResourceId(id), ResourceVersion.initial(),
                TextureDimension.TEXTURE_2D, frame.width(), frame.height(), 1, 1, 1, 1,
                TextureFormat.RGBA8_UNORM,
                java.util.Set.of(TextureUsage.COLOR_ATTACHMENT, TextureUsage.STORAGE_READ_WRITE, TextureUsage.COPY_SOURCE,
                        TextureUsage.COPY_DESTINATION));
        return new TextureView(texture, TextureViewDimension.TEXTURE_2D,
                new TextureSubresourceRange(TextureAspect.COLOR, 0, 1, 0, 1));
    }

    private static RayTracingGeometryMapper.PositionBinding positionBinding(SemanticWorldFrame.Draw draw) {
        RayTracingGeometryMapper.PositionBinding found = null;
        for (SemanticWorldFrame.BufferBinding buffer : draw.vertexBuffers()) {
            var binding = draw.pipeline().vertexBindings().stream()
                    .filter(candidate -> candidate.slot() == buffer.slot()).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("draw vertex slot lacks pipeline layout: "
                            + buffer.slot()));
            for (var attribute : binding.layout().attributes()) {
                if (!"Position".equals(attribute.name())) continue;
                if (found != null) throw new IllegalArgumentException("draw has multiple Position attributes");
                found = new RayTracingGeometryMapper.PositionBinding(buffer.slot(), attribute.name(), attribute.column());
            }
        }
        if (found == null) {
            String reflected = draw.pipeline().shaders().interfaceContract().orElseThrow().vertexInputs().stream()
                    .map(variable -> variable.name() + "@" + variable.location())
                    .collect(java.util.stream.Collectors.joining(","));
            String captured = draw.pipeline().vertexBindings().stream()
                    .flatMap(binding -> binding.layout().attributes().stream())
                    .map(attribute -> attribute.name() + "@" + attribute.column())
                    .collect(java.util.stream.Collectors.joining(","));
            throw new IllegalArgumentException("draw has no reflected Position attribute reflected=" + reflected
                    + " captured=" + captured);
        }
        return found;
    }

    public record Limits(int maxDraws, int maxGeometries, long maxOwnedBytes, int maxResources) {
        public Limits {
            if (maxDraws <= 0 || maxGeometries <= 0 || maxOwnedBytes <= 0L || maxResources <= 0) {
                throw new IllegalArgumentException("invalid stage-6 admission limits");
            }
        }

        int maxWidth() { return 16384; }
        int maxHeight() { return 16384; }
    }

    public record DrawPlan(SemanticWorldFrame.Draw draw, RayTracingGeometryMapper.MappedGeometry geometry,
            RtAccelerationStructurePlanner.Plan blas, Optional<BuildBottomLevelAccelerationStructureCommand> build) {
        public DrawPlan {
            Objects.requireNonNull(draw, "draw");
            Objects.requireNonNull(geometry, "geometry");
            Objects.requireNonNull(blas, "blas");
            build = Objects.requireNonNull(build, "build");
            if (build.isPresent() && (!blas.changed()
                    || !build.get().destination().equals(blas.resource())
                    || !build.get().geometries().contains(geometry.geometry()))) {
                throw new IllegalArgumentException("stage-6 BLAS command does not match mapped draw");
            }
            if (!blas.changed() && build.isPresent()) throw new IllegalArgumentException("unchanged BLAS has a build command");
        }
    }

    public record Admission(boolean accepted, SemanticWorldFrame frame, RendererApiResourceTable resources,
            SemanticAssetView assets, TextureView output, List<DrawPlan> draws, long ownedBytes, String rejection,
            Set<top.ceroxe.mcvulkanrt.semantic.SemanticResourceId> closedResources,
            List<AccelerationStructureResource> retiredBlas) {
        public Admission {
            draws = List.copyOf(Objects.requireNonNull(draws, "draws"));
            closedResources = Set.copyOf(Objects.requireNonNull(closedResources, "closedResources"));
            retiredBlas = List.copyOf(Objects.requireNonNull(retiredBlas, "retiredBlas"));
            if (accepted && (frame == null || resources == null || assets == null || output == null
                    || rejection != null || draws.isEmpty())) {
                throw new IllegalArgumentException("accepted admission is incomplete");
            }
            if (!accepted && rejection == null) throw new IllegalArgumentException("rejected admission has no reason");
        }

        private static Admission accepted(SemanticWorldFrame frame, RendererApiResourceTable resources,
                SemanticAssetView assets, TextureView output, List<DrawPlan> draws, long ownedBytes,
                java.util.Set<top.ceroxe.mcvulkanrt.semantic.SemanticResourceId> closedResources,
                List<AccelerationStructureResource> retiredBlas) {
            return new Admission(true, frame, resources, assets, output, draws, ownedBytes, null,
                    closedResources, retiredBlas);
        }

        private static Admission rejected(SemanticFramePackage source, String reason) {
            return new Admission(false, null, null, null, null, List.of(), 0L,
                    (source == null ? "" : "package=" + source.packageId() + ": ")
                            + (reason == null || reason.isBlank() ? "stage-6 admission rejected" : reason),
                    Set.of(), List.of());
        }
    }
}

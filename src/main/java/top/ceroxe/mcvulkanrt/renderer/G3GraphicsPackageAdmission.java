package top.ceroxe.mcvulkanrt.renderer;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.SemanticReplayOracle;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame;
import top.ceroxe.rt.renderer.api.TextureFormat;
import top.ceroxe.rt.renderer.api.TextureView;

/**
 * Package-only admission for the generic graphics lane.
 *
 * <p>This gate is deliberately separate from RT geometry admission: a vertexless draw is a
 * valid graphics fact, but it is not a valid source for a synthetic BLAS. Both lanes still use
 * the same sealed G2 package, projection, ownership limits, and persistent resource table.</p>
 */
final class G3GraphicsPackageAdmission {
    private G3GraphicsPackageAdmission() {
    }

    static Admission admit(SemanticFramePackage source, G3FullDrawPackageAdmission.Limits limits,
            RendererApiResourceTable persistentResources) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(limits, "limits");
        Objects.requireNonNull(persistentResources, "persistentResources");
        if (!source.complete()) return Admission.rejected(source, "G2 package is incomplete: "
                + source.firstRejectionReason());
        SemanticReplayOracle.Result oracle = source.oracleVerification();
        if (!oracle.valid()) return Admission.rejected(source, "G2 package oracle rejected: " + oracle.failure());
        RendererApiPackageProjection.Result projection = RendererApiPackageProjection.project(source, persistentResources);
        SemanticWorldFrame frame = projection.frame();
        if (!frame.complete()) return Admission.rejected(source, "G2 projection rejected: " + frame.rejection());
        if (frame.draws().isEmpty()) return Admission.rejected(source, "package has no executable draws");
        if (frame.draws().size() > limits.maxDraws()) {
            return Admission.rejected(source, "draw count exceeds graphics bound: " + frame.draws().size());
        }
        if (frame.width() > limits.maxWidth() || frame.height() > limits.maxHeight()) {
            return Admission.rejected(source, "present extent exceeds graphics bound");
        }
        long ownedBytes = projection.assets().ownedBytes();
        if (ownedBytes < 0L || ownedBytes > limits.maxOwnedBytes()) {
            return Admission.rejected(source, "owned package bytes exceed graphics bound: " + ownedBytes);
        }
        if (frame.resources().size() > limits.maxResources()) {
            return Admission.rejected(source, "resource count exceeds graphics bound: " + frame.resources().size());
        }
        if (projection.presentedTextureView().isEmpty()) {
            return Admission.rejected(source, "package has no exact presented texture view");
        }
        TextureView output = G3FullDrawPackageAdmission.providerOutput(frame);
        RendererApiResourceTable working = persistentResources.snapshotAll();
        try {
            working.mergeSemanticSnapshots(frame.resources());
            List<SemanticWorldFrame.Draw> draws = new ArrayList<>(frame.draws().size());
            List<String> blockers = new ArrayList<>();
            for (int index = 0; index < frame.draws().size(); index++) {
                SemanticWorldFrame.Draw draw = frame.draws().get(index);
                try {
                    validateDraw(draw, output, index);
                    // Compile during admission so no shader/compiler failure can occur after the
                    // package has been selected for execution.
                    G3GraphicsPipelineCompiler.compile(draw.pipeline());
                    draws.add(draw);
                } catch (RuntimeException failure) {
                    // Do not short-circuit a package at the first draw.  A stable,
                    // complete blocker set makes producer fixes converge in one
                    // iteration and keeps runtime smoke from becoming discovery.
                    blockers.add("draw[" + index + "]:" + String.valueOf(failure.getMessage()));
                }
            }
            if (!blockers.isEmpty()) {
                return Admission.rejected(source, "graphics blockers=" + String.join(" | ", blockers));
            }
            return new Admission(true, frame, working, projection.assets(), output, List.copyOf(draws), ownedBytes,
                    projection.closedResources(), null);
        } catch (RuntimeException failure) {
            return Admission.rejected(source, "graphics admission rejected: " + failure.getMessage());
        }
    }

    private static void validateDraw(SemanticWorldFrame.Draw draw, TextureView output, int index) {
        if (draw.pipeline().colorTargets().size() != 1
                || draw.pipeline().colorTargets().get(0).format().isEmpty()
                || !TextureFormat.valueOf(draw.pipeline().colorTargets().get(0).format().orElseThrow().name())
                        .equals(output.texture().format())) {
            throw new IllegalArgumentException("draw[" + index + "] color target is not the exact RGBA8 present format");
        }
        if (draw.elementCount() < 0 || draw.instanceCount() < 0 || draw.firstInstance() < 0
                || draw.firstElement() < 0 || (!draw.indexed() && draw.baseVertex() < 0)) {
            throw new IllegalArgumentException("draw[" + index + "] has invalid non-negative draw parameters");
        }
        if (draw.indexed()) {
            long end = Math.addExact((long) draw.firstElement(), draw.elementCount());
            long elements = draw.indexLength() / draw.indexEncoding().bytes();
            if (end > elements) throw new IllegalArgumentException("draw[" + index + "] index range exceeds bound slice");
        }
    }

    record Admission(boolean accepted, SemanticWorldFrame frame, RendererApiResourceTable resources,
            top.ceroxe.mcvulkanrt.semantic.SemanticAssetView assets, TextureView output,
            List<SemanticWorldFrame.Draw> draws, long ownedBytes,
            java.util.Set<top.ceroxe.mcvulkanrt.semantic.SemanticResourceId> closedResources, String rejection) {
        Admission {
            draws = List.copyOf(Objects.requireNonNull(draws, "draws"));
            closedResources = java.util.Set.copyOf(Objects.requireNonNull(closedResources, "closedResources"));
            if (accepted && (frame == null || resources == null || assets == null || output == null
                    || draws.isEmpty() || ownedBytes < 0L || rejection != null)) {
                throw new IllegalArgumentException("accepted graphics admission is incomplete");
            }
            if (!accepted && (rejection == null || frame != null || resources != null || assets != null
                    || output != null || !draws.isEmpty())) {
                throw new IllegalArgumentException("rejected graphics admission is incomplete");
            }
        }

        private static Admission rejected(SemanticFramePackage source, String reason) {
            return new Admission(false, null, null, null, null, List.of(), 0L, java.util.Set.of(),
                    (source == null ? "" : "package=" + source.packageId() + ": ")
                            + (reason == null || reason.isBlank() ? "graphics admission rejected" : reason));
        }
    }
}

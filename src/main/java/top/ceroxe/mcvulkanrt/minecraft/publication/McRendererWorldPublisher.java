package top.ceroxe.mcvulkanrt.minecraft.publication;

import top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot.McSectionSnapshotCompilation;
import top.ceroxe.mcvulkanrt.minecraft.world.McCompileCompletionCoordinator;
import top.ceroxe.mcvulkanrt.minecraft.world.McWorldPublicationLease;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldPublication;

import java.util.Objects;

/** Owner-thread two-phase publication: retry the exact lease until renderer acceptance returns. */
public final class McRendererWorldPublisher {
    private final McCompileCompletionCoordinator<McSectionSnapshotCompilation> completions;
    private final McRendererWorldPublicationSink renderer;

    public McRendererWorldPublisher(
            McCompileCompletionCoordinator<McSectionSnapshotCompilation> completions,
            McRendererWorldPublicationSink renderer
    ) {
        this.completions = Objects.requireNonNull(completions, "completions");
        this.renderer = Objects.requireNonNull(renderer, "renderer");
    }

    /** Returns the acknowledged renderer publication, or {@code null} when no facts are pending. */
    public RendererWorldPublication publishPending() {
        McWorldPublicationLease<McSectionSnapshotCompilation> lease = completions.beginPublication();
        if (lease == null) {
            return null;
        }
        RendererWorldPublication publication =
                McRendererWorldPublicationAssembler.assemble(lease);
        renderer.publish(publication);
        completions.acknowledge(lease.leaseId());
        return publication;
    }
}

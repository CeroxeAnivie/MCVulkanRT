package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.rt.renderer.api.RenderCommand;
import top.ceroxe.rt.renderer.api.RenderResource;
import top.ceroxe.rt.renderer.api.RenderResourceTransaction;

/**
 * Immutable execution-boundary value produced after G2 capture has been sealed.
 *
 * <p>The capture package never contains this type.  Keeping the API command list here makes the
 * backend conversion explicit at the G2-to-execution boundary and prevents the execution worker
 * from reaching back through a mutable projector to discover which commands belong to a frame.</p>
 */
public record RendererApiExecutionBatch(long submitIndex, List<RenderCommand> commands,
        Set<SemanticResourceId> retireAfterSubmission,
        Map<SemanticResourceId, RenderResource> changedResources,
        RenderResourceTransaction resourceTransaction) {
    public RendererApiExecutionBatch {
        if (submitIndex < 0L) throw new IllegalArgumentException("submitIndex must not be negative");
        commands = List.copyOf(Objects.requireNonNull(commands, "commands"));
        retireAfterSubmission = Set.copyOf(Objects.requireNonNull(retireAfterSubmission,
                "retireAfterSubmission"));
        changedResources = Map.copyOf(Objects.requireNonNull(changedResources, "changedResources"));
        resourceTransaction = Objects.requireNonNull(resourceTransaction, "resourceTransaction");
        if (commands.isEmpty() && changedResources.isEmpty()) {
            throw new IllegalArgumentException("execution batch is empty");
        }
        if (resourceTransaction.buffers().size() + resourceTransaction.textures().size()
                != changedResources.size()) {
            throw new IllegalArgumentException("resource transaction does not match changed resources");
        }
    }
}

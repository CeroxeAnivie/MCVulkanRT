package top.ceroxe.mcvulkanrt.renderer;

import java.util.Objects;
import top.ceroxe.rt.renderer.api.CommandExecutionEvidence;
import top.ceroxe.rt.renderer.api.RenderCommandTransaction;
import top.ceroxe.rt.renderer.api.RenderResourceTransaction;
import top.ceroxe.rt.renderer.api.Renderer;
import top.ceroxe.rt.renderer.api.ResourceTransactionEvidence;

/**
 * Owns the two transaction identity domains of one RendererAPI session.
 *
 * <p>Captured submit indices and world-frame sequences describe Minecraft ordering; they are not
 * RendererAPI transaction identities. Both the synchronous resource projector and the RT frame
 * provider share this clock so neither producer can submit a stale identity after the other has
 * advanced the renderer. Payload objects are retained exactly; rebasing copies only the small
 * immutable command/resource lists required by the API value types.</p>
 */
final class RendererApiSubmissionClock {
    private long nextResourceRevision = 1L;
    private long nextCommandSequence = 1L;

    synchronized ResourceTransactionEvidence submitResources(Renderer renderer, RenderResourceTransaction source) {
        Objects.requireNonNull(renderer, "renderer");
        RenderResourceTransaction scheduled = scheduleResources(source);
        ResourceTransactionEvidence evidence = Objects.requireNonNull(renderer.submitResources(scheduled),
                "resource transaction evidence");
        if (evidence.transactionRevision() != scheduled.revision()) {
            throw new IllegalStateException("renderer returned evidence for a different resource transaction");
        }
        return evidence;
    }

    synchronized CommandExecutionEvidence submitCommands(Renderer renderer, RenderCommandTransaction source) {
        Objects.requireNonNull(renderer, "renderer");
        RenderCommandTransaction scheduled = scheduleCommands(source);
        CommandExecutionEvidence evidence = Objects.requireNonNull(renderer.submitCommands(scheduled),
                "command execution evidence");
        if (evidence.transactionSequence() != scheduled.sequence()) {
            throw new IllegalStateException("renderer returned evidence for a different command transaction");
        }
        return evidence;
    }

    synchronized RenderResourceTransaction scheduleResources(RenderResourceTransaction source) {
        Objects.requireNonNull(source, "source");
        long revision = takeResourceRevision();
        return new RenderResourceTransaction(revision, source.buffers(), source.textures(),
                source.retiredGenerations());
    }

    synchronized RenderCommandTransaction scheduleCommands(RenderCommandTransaction source) {
        Objects.requireNonNull(source, "source");
        return new RenderCommandTransaction(takeCommandSequence(), source.commands());
    }

    private long takeResourceRevision() {
        long revision = nextResourceRevision;
        nextResourceRevision = Math.addExact(revision, 1L);
        return revision;
    }

    private long takeCommandSequence() {
        long sequence = nextCommandSequence;
        nextCommandSequence = Math.addExact(sequence, 1L);
        return sequence;
    }
}

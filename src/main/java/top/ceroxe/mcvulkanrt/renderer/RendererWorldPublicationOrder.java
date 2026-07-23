package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldPublication;

import java.util.Objects;

/**
 * Pure ordering gate for host-world publications.
 *
 * <p>This state machine has no scene, GPU, or Minecraft dependency so its
 * stale-world and duplicate-sequence behavior can be tested without runtime
 * infrastructure. A new epoch is the only transition permitted to restart a
 * publication sequence.</p>
 */
final class RendererWorldPublicationOrder {
    private long acceptedWorldEpoch = -1L;
    private long acceptedPublicationSequence = -1L;

    synchronized Decision classify(RendererWorldPublication publication) {
        RendererWorldPublication checked = Objects.requireNonNull(publication, "publication");
        if (checked.worldEpoch() < acceptedWorldEpoch) {
            return Decision.STALE_WORLD;
        }
        if (checked.worldEpoch() > acceptedWorldEpoch) {
            return Decision.NEW_WORLD;
        }
        if (checked.publicationSequence() <= acceptedPublicationSequence) {
            return Decision.STALE_PUBLICATION;
        }
        return Decision.CURRENT_WORLD;
    }

    synchronized void commit(RendererWorldPublication publication, Decision decision) {
        RendererWorldPublication checked = Objects.requireNonNull(publication, "publication");
        Decision checkedDecision = Objects.requireNonNull(decision, "decision");
        if (checkedDecision != classify(checked)) {
            throw new IllegalStateException("publication order changed before commit");
        }
        switch (checkedDecision) {
            case NEW_WORLD -> {
                acceptedWorldEpoch = checked.worldEpoch();
                acceptedPublicationSequence = checked.publicationSequence();
            }
            case CURRENT_WORLD -> acceptedPublicationSequence = checked.publicationSequence();
            case STALE_WORLD, STALE_PUBLICATION ->
                    throw new IllegalArgumentException("cannot commit a rejected publication");
        }
    }

    synchronized Decision accept(RendererWorldPublication publication) {
        Decision decision = classify(publication);
        if (decision == Decision.NEW_WORLD || decision == Decision.CURRENT_WORLD) {
            commit(publication, decision);
        }
        return decision;
    }

    synchronized void reset() {
        acceptedWorldEpoch = -1L;
        acceptedPublicationSequence = -1L;
    }

    enum Decision {
        NEW_WORLD,
        CURRENT_WORLD,
        STALE_WORLD,
        STALE_PUBLICATION
    }
}

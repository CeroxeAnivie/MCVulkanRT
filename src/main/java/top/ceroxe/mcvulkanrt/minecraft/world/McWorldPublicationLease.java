package top.ceroxe.mcvulkanrt.minecraft.world;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable publication lease pairing lightweight ledger facts with their retained payloads.
 *
 * <p>The lease is retried verbatim until acknowledgement. Payload ownership therefore cannot be
 * lost when renderer publication fails, and successor completions remain outside this lease.</p>
 */
public record McWorldPublicationLease<P>(
        McWorldChangeSet changes,
        Map<Long, McCompileCompletion<P>> acceptedCompletions
) {
    public McWorldPublicationLease {
        changes = Objects.requireNonNull(changes, "changes");
        acceptedCompletions = Map.copyOf(Objects.requireNonNull(
                acceptedCompletions,
                "acceptedCompletions"
        ));
        Set<Long> expected = new LinkedHashSet<>();
        for (McWorldChangeSet.SectionDelta delta : changes.sectionDeltas()) {
            expected.addAll(delta.acceptedCompileRequests().values());
        }
        if (!acceptedCompletions.keySet().equals(expected)) {
            throw new IllegalArgumentException(
                    "publication payloads differ from accepted compile facts: expected="
                            + expected + ", actual=" + acceptedCompletions.keySet()
            );
        }
        for (Map.Entry<Long, McCompileCompletion<P>> entry : acceptedCompletions.entrySet()) {
            long request = entry.getKey();
            McCompileCompletion<P> completion = Objects.requireNonNull(
                    entry.getValue(),
                    "accepted completion"
            );
            if (completion.ticket().requestSequence() != request) {
                throw new IllegalArgumentException("completion payload is keyed by another request");
            }
            if (changes.discardedCompileRequests().contains(request)) {
                throw new IllegalArgumentException("discarded completion cannot be published");
            }
        }
    }

    public long leaseId() {
        return changes.leaseId();
    }
}

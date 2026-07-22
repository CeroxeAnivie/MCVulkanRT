package top.ceroxe.mcvulkanrt.bridge.material;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Guards publication of asynchronously decoded texture sources across resource generations.
 *
 * <p>This class is intentionally not synchronized. Its owner must mutate it under the same lock
 * that commits texture slots, making the source-current check and slot replacement one atomic
 * operation.</p>
 */
final class TextureSourceGenerationLedger {
    private final Map<String, Source> sources = new HashMap<>();
    private long resourceEpoch = 1L;
    private long nextTicketGeneration;

    Request requestReference(String name, Object sourceIdentity) {
        return request(name, sourceIdentity, IdentityMode.REFERENCE);
    }

    Request requestValue(String name, Object sourceIdentity) {
        return request(name, sourceIdentity, IdentityMode.VALUE);
    }

    boolean isCurrent(Ticket ticket) {
        Ticket checked = Objects.requireNonNull(ticket, "ticket");
        Source current = sources.get(checked.name);
        return current != null
                && checked.resourceEpoch == resourceEpoch
                && current.resourceEpoch == checked.resourceEpoch
                && current.ticketGeneration == checked.ticketGeneration;
    }

    boolean isPublished(Ticket ticket) {
        if (!isCurrent(ticket)) {
            return false;
        }
        return sources.get(ticket.name).published;
    }

    /** Marks a slot committed only if no newer source superseded the decoding ticket. */
    boolean publish(Ticket ticket) {
        if (!isCurrent(ticket)) {
            return false;
        }
        Source current = sources.get(ticket.name);
        sources.put(ticket.name, current.withPublished());
        return true;
    }

    /** Retires every outstanding worker ticket while retaining stable texture slots elsewhere. */
    void invalidateResources() {
        resourceEpoch = next(resourceEpoch, "texture resource epoch");
        sources.clear();
    }

    private Request request(String name, Object sourceIdentity, IdentityMode identityMode) {
        String checkedName = Objects.requireNonNull(name, "name");
        Object checkedIdentity = Objects.requireNonNull(sourceIdentity, "sourceIdentity");
        Source current = sources.get(checkedName);
        if (current != null
                && current.resourceEpoch == resourceEpoch
                && current.identityMode == identityMode
                && current.matches(checkedIdentity)) {
            return new Request(
                    new Ticket(checkedName, resourceEpoch, current.ticketGeneration),
                    current.published
            );
        }
        nextTicketGeneration = next(nextTicketGeneration, "texture source ticket generation");
        Source replacement = new Source(
                checkedIdentity,
                identityMode,
                resourceEpoch,
                nextTicketGeneration,
                false
        );
        sources.put(checkedName, replacement);
        return new Request(
                new Ticket(checkedName, resourceEpoch, nextTicketGeneration),
                false
        );
    }

    private static long next(long value, String name) {
        if (value == Long.MAX_VALUE) {
            throw new IllegalStateException(name + " exhausted");
        }
        return value + 1L;
    }

    record Ticket(String name, long resourceEpoch, long ticketGeneration) {
        Ticket {
            name = Objects.requireNonNull(name, "name");
            if (resourceEpoch <= 0L || ticketGeneration <= 0L) {
                throw new IllegalArgumentException("texture source generations must be positive");
            }
        }
    }

    record Request(Ticket ticket, boolean published) {
        Request {
            ticket = Objects.requireNonNull(ticket, "ticket");
        }
    }

    private enum IdentityMode {
        REFERENCE,
        VALUE
    }

    private record Source(
            Object identity,
            IdentityMode identityMode,
            long resourceEpoch,
            long ticketGeneration,
            boolean published
    ) {
        private Source {
            identity = Objects.requireNonNull(identity, "identity");
            identityMode = Objects.requireNonNull(identityMode, "identityMode");
        }

        private boolean matches(Object candidate) {
            return identityMode == IdentityMode.REFERENCE
                    ? identity == candidate
                    : identity.equals(candidate);
        }

        private Source withPublished() {
            return published ? this : new Source(
                    identity, identityMode, resourceEpoch, ticketGeneration, true
            );
        }
    }
}

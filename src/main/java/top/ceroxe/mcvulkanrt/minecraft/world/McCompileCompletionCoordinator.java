package top.ceroxe.mcvulkanrt.minecraft.world;

import top.ceroxe.mcvulkanrt.minecraft.diagnostics.McBridgeJfr;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Owner-thread admission and lease store for bounded asynchronous compile results.
 *
 * <p>The mailbox is only transport. This coordinator first classifies a ticket, retains its opaque
 * payload, and only then commits the lightweight acceptance fact to the ledger. Accepted payloads
 * remain strongly reachable until the exact world publication lease is acknowledged. This closes
 * the failure window where diagnostics say a result was accepted but publication has already lost
 * the data needed to reproduce or retry it.</p>
 */
public final class McCompileCompletionCoordinator<P> {
    private final McWorldLedger ledger;
    private final McCompileCompletionMailbox<P> mailbox;
    private final int admittedCapacity;
    private final Map<Long, McCompileCompletion<P>> admitted = new LinkedHashMap<>();
    private long observedWorldEpoch = -1L;
    private McWorldPublicationLease<P> inFlight;

    public McCompileCompletionCoordinator(
            McWorldLedger ledger,
            McCompileCompletionMailbox<P> mailbox,
            int admittedCapacity
    ) {
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.mailbox = Objects.requireNonNull(mailbox, "mailbox");
        if (admittedCapacity <= 0) {
            throw new IllegalArgumentException("admitted completion capacity must be positive");
        }
        this.admittedCapacity = admittedCapacity;
    }

    public McCompletionOffer offer(McCompileCompletion<P> completion) {
        return mailbox.offer(completion);
    }

    /** Drains at most {@code maxCompletions}; retained payload pressure applies backpressure. */
    public McCompletionDrainReport drain(int maxCompletions, long observedNanos) {
        if (maxCompletions <= 0) {
            throw new IllegalArgumentException("completion drain budget must be positive");
        }
        synchronizeWorldEpoch();
        McMailboxOverflow overflow = mailbox.consumeOverflow(observedNanos);
        EnumMap<McCompileAcceptance, Integer> outcomes = new EnumMap<>(McCompileAcceptance.class);
        int drained = 0;
        while (drained < maxCompletions && admitted.size() < admittedCapacity) {
            McCompileCompletion<P> completion = mailbox.poll();
            if (completion == null) {
                break;
            }
            McSectionCompileTicket ticket = completion.ticket();
            McCompileAcceptance outcome = ledger.classifyCompileCompletion(ticket);
            if (outcome == McCompileAcceptance.ACCEPTED) {
                long request = ticket.requestSequence();
                McCompileCompletion<P> previous = admitted.putIfAbsent(request, completion);
                if (previous != null) {
                    throw new IllegalStateException("duplicate retained completion request: " + request);
                }
                outcome = ledger.acceptCompileCompletion(ticket);
                if (outcome != McCompileAcceptance.ACCEPTED) {
                    admitted.remove(request);
                    throw new IllegalStateException(
                            "compile acceptance changed on the owner thread: " + outcome
                    );
                }
            }
            outcomes.merge(outcome, 1, Math::addExact);
            drained++;
            McBridgeJfr.recordCompletion(
                    ticket,
                    completion.completedNanos(),
                    outcome,
                    mailbox.size(),
                    mailbox.capacity()
            );
        }
        return new McCompletionDrainReport(
                drained,
                outcomes,
                overflow,
                mailbox.size(),
                admitted.size()
        );
    }

    /** Returns the same payload-bearing lease until it is acknowledged. */
    public McWorldPublicationLease<P> beginPublication() {
        synchronizeWorldEpoch();
        McWorldChangeSet changes = ledger.beginPublication();
        if (changes == null) {
            return null;
        }
        if (inFlight != null) {
            if (inFlight.leaseId() != changes.leaseId()) {
                throw new IllegalStateException("ledger and completion publication leases diverged");
            }
            return inFlight;
        }
        Map<Long, McCompileCompletion<P>> payloads = new LinkedHashMap<>();
        for (McWorldChangeSet.SectionDelta delta : changes.sectionDeltas()) {
            for (long request : delta.acceptedCompileRequests().values()) {
                McCompileCompletion<P> completion = admitted.get(request);
                if (completion == null) {
                    throw new IllegalStateException(
                            "accepted compile fact has no retained payload: request=" + request
                    );
                }
                payloads.put(request, completion);
            }
        }
        inFlight = new McWorldPublicationLease<>(changes, payloads);
        return inFlight;
    }

    /** Releases only payloads made terminal by the acknowledged lease. */
    public void acknowledge(long leaseId) {
        synchronizeWorldEpoch();
        if (inFlight == null || inFlight.leaseId() != leaseId) {
            throw new IllegalArgumentException("unknown payload-bearing publication lease: " + leaseId);
        }
        ledger.acknowledge(leaseId);
        for (long request : inFlight.acceptedCompletions().keySet()) {
            admitted.remove(request);
        }
        for (long request : inFlight.changes().discardedCompileRequests()) {
            admitted.remove(request);
        }
        inFlight = null;
    }

    public int admittedCompletionCount() {
        synchronizeWorldEpoch();
        return admitted.size();
    }

    private void synchronizeWorldEpoch() {
        long current = ledger.version().worldEpoch();
        if (observedWorldEpoch == current) {
            return;
        }
        // All retained payloads are identified by the previous world epoch and are unrecoverably
        // stale after LevelExtractor/GameRenderer transition to another ClientLevel.
        admitted.clear();
        inFlight = null;
        observedWorldEpoch = current;
    }
}

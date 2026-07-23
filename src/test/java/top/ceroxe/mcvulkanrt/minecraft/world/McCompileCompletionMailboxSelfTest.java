package top.ceroxe.mcvulkanrt.minecraft.world;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Dependency-free concurrency and overflow checks for the fixed-memory completion transport. */
public final class McCompileCompletionMailboxSelfTest {
    private McCompileCompletionMailboxSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        neverBlocksAndReportsOverflow();
        acceptsConcurrentProducersWithoutExceedingCapacity();
        confinesDrainAndOverflowObservationToTheOwner();
        System.out.println("McCompileCompletionMailboxSelfTest passed");
    }

    private static void neverBlocksAndReportsOverflow() {
        McCompileCompletionMailbox<String> mailbox =
                new McCompileCompletionMailbox<>(Thread.currentThread(), 2);
        require(mailbox.offer(completion(1L)) == McCompletionOffer.ENQUEUED,
                "first completion must enqueue");
        require(mailbox.offer(completion(2L)) == McCompletionOffer.ENQUEUED,
                "second completion must fill the mailbox");
        require(mailbox.offer(completion(3L)) == McCompletionOffer.RESYNC_REQUIRED,
                "full mailbox must reject work with an explicit recovery outcome");
        require(mailbox.resyncRequired(), "overflow must remain visible until owner observation");

        McMailboxOverflow overflow = mailbox.consumeOverflow(100L);
        require(overflow != null && overflow.droppedCompletions() == 1L,
                "owner must observe the exact dropped count");
        require(!mailbox.resyncRequired(), "observed overflow must clear only the observed count");
        require(mailbox.poll().ticket().requestSequence() == 1L,
                "bounded transport must preserve FIFO order");
        require(mailbox.poll().ticket().requestSequence() == 2L,
                "second accepted completion must remain intact");
        require(mailbox.poll() == null, "rejected completion must never appear as accepted work");
    }

    private static void acceptsConcurrentProducersWithoutExceedingCapacity() throws Exception {
        int capacity = 64;
        int producers = 4;
        int attemptsPerProducer = 40;
        McCompileCompletionMailbox<String> mailbox =
                new McCompileCompletionMailbox<>(Thread.currentThread(), capacity);
        AtomicInteger enqueued = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        List<Thread> workers = new ArrayList<>();
        for (int workerIndex = 0; workerIndex < producers; workerIndex++) {
            int worker = workerIndex;
            Thread thread = new Thread(() -> {
                for (int attempt = 0; attempt < attemptsPerProducer; attempt++) {
                    long request = 1L + worker * attemptsPerProducer + attempt;
                    if (mailbox.offer(completion(request)) == McCompletionOffer.ENQUEUED) {
                        enqueued.incrementAndGet();
                    } else {
                        rejected.incrementAndGet();
                    }
                }
            }, "mc-completion-producer-" + workerIndex);
            workers.add(thread);
            thread.start();
        }
        for (Thread worker : workers) {
            worker.join(5_000L);
            require(!worker.isAlive(), "producer must never block on mailbox capacity");
        }
        require(enqueued.get() == capacity, "fixed mailbox must admit exactly its capacity");
        require(rejected.get() == producers * attemptsPerProducer - capacity,
                "every excess completion must produce a rejection outcome");
        require(mailbox.size() == capacity, "concurrent offers must never overrun fixed storage");
        McMailboxOverflow overflow = mailbox.consumeOverflow(200L);
        require(overflow.droppedCompletions() == rejected.get(),
                "overflow observation must retain all concurrent producer losses");
    }

    private static void confinesDrainAndOverflowObservationToTheOwner() throws Exception {
        McCompileCompletionMailbox<String> mailbox =
                new McCompileCompletionMailbox<>(Thread.currentThread(), 1);
        AtomicReference<Throwable> pollFailure = new AtomicReference<>();
        AtomicReference<Throwable> overflowFailure = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                mailbox.poll();
            } catch (Throwable throwable) {
                pollFailure.set(throwable);
            }
            try {
                mailbox.consumeOverflow(300L);
            } catch (Throwable throwable) {
                overflowFailure.set(throwable);
            }
        }, "mc-completion-illegal-consumer");
        worker.start();
        worker.join(5_000L);
        require(!worker.isAlive(), "illegal consumer probe must terminate");
        require(pollFailure.get() instanceof IllegalStateException,
                "only owner thread may consume completions");
        require(overflowFailure.get() instanceof IllegalStateException,
                "only owner thread may consume overflow evidence");
    }

    private static McCompileCompletion<String> completion(long requestSequence) {
        McWorldVersion world = new McWorldVersion(1L, 1L);
        McSectionRevision revision = new McSectionRevision(
                1L,
                new SectionKey((int) requestSequence, 0, 0),
                requestSequence,
                1L,
                1L,
                1L
        );
        McSectionCompileTicket ticket = new McSectionCompileTicket(
                requestSequence,
                world,
                revision,
                McCompileLane.SOURCE_GEOMETRY,
                McDirtyReason.CHUNK_ENTER.bit(),
                requestSequence
        );
        return new McCompileCompletion<>(ticket, "payload-" + requestSequence, requestSequence + 1L);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}

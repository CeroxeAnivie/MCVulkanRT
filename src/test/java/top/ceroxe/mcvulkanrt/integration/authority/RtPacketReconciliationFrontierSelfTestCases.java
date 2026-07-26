package top.ceroxe.mcvulkanrt.integration.authority;

import static top.ceroxe.mcvulkanrt.integration.authority.McAuthorityTestSupport.check;

/** Adversarial capacity, ordering, cancellation, and reset checks for the primitive frontier pool. */
final class RtPacketReconciliationFrontierSelfTestCases {
    private RtPacketReconciliationFrontierSelfTestCases() {
    }

    static void run() {
        preservesPerChunkFrontierOrderAtCapacity();
        cancellationAndResetReturnEverySlot();
    }

    private static void preservesPerChunkFrontierOrderAtCapacity() {
        RtAuthorityRegistryHealth health = new RtAuthorityRegistryHealth();
        RtPacketReconciliationFrontierLedger ledger =
                new RtPacketReconciliationFrontierLedger(health, 3);

        int first = ledger.reserve();
        ledger.commit(first, 7L, 2, 11L);
        int second = ledger.reserve();
        ledger.commit(second, 7L, 1, 12L);
        int otherChunk = ledger.reserve();
        ledger.commit(otherChunk, 9L, 1, 21L);

        check(ledger.size() == 3 && ledger.maximumSize() == 3,
                "frontier ledger lost bounded global debt");
        check(ledger.maximumChunkDepth() == 2,
                "frontier ledger lost per-Chunk depth telemetry");
        check(ledger.reserve() == -1 && health.capacityRejections == 1L,
                "full frontier ledger did not fail closed");

        check(ledger.consume(7L) == RtPacketReconciliationFrontierLedger.SUPERSEDED,
                "first packet in a coalesced frontier was not superseded");
        check(ledger.consume(7L) == 11L,
                "first same-Chunk frontier returned the wrong generation");
        check(ledger.consume(7L) == 12L,
                "second same-Chunk frontier overtook the first");
        check(ledger.consume(9L) == 21L,
                "interleaved Chunk frontier returned the wrong generation");
        check(ledger.consume(7L) == RtPacketReconciliationFrontierLedger.MISSING,
                "empty frontier ledger did not report a missing key");
        check(ledger.size() == 0, "frontier consumption leaked slot debt");
    }

    private static void cancellationAndResetReturnEverySlot() {
        RtAuthorityRegistryHealth health = new RtAuthorityRegistryHealth();
        RtPacketReconciliationFrontierLedger ledger =
                new RtPacketReconciliationFrontierLedger(health, 2);

        int cancelled = ledger.reserve();
        ledger.cancel(cancelled);
        check(ledger.size() == 0, "cancelled frontier reservation leaked debt");

        int first = ledger.reserve();
        ledger.commit(first, 1L, 1, 1L);
        int second = ledger.reserve();
        ledger.commit(second, 1L, 1, 2L);
        ledger.clear();
        check(ledger.size() == 0, "frontier reset retained debt");

        int reusedFirst = ledger.reserve();
        int reusedSecond = ledger.reserve();
        check(reusedFirst >= 0 && reusedSecond >= 0,
                "frontier reset did not return every fixed slot");
        ledger.cancel(reusedFirst);
        ledger.cancel(reusedSecond);
        check(ledger.size() == 0 && health.capacityRejections == 0L,
                "frontier reuse introduced failure or debt");
    }
}

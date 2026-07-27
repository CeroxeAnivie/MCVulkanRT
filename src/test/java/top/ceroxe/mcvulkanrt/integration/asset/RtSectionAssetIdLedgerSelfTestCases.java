package top.ceroxe.mcvulkanrt.integration.asset;

/** Growth, churn, reservation and capacity checks for the primitive stable-ID owner. */
final class RtSectionAssetIdLedgerSelfTestCases {
    private RtSectionAssetIdLedgerSelfTestCases() {
    }

    static void runAll() {
        RtSectionAssetIdLedger ledger = new RtSectionAssetIdLedger(10_000);
        check(ledger.primitivePayloadBytes() < 1L << 20,
                "adaptive ID ledger reserved its maximum payload eagerly");
        for (int key = 0; key < 10_000; key++) commitNew(ledger, key);
        check(ledger.size() == 10_000, "ID ledger did not admit its declared capacity");
        check(ledger.reserve(10_001L, 1L, 1L) == null,
                "ID ledger accepted an entry beyond its declared capacity");

        for (int key = 0; key < 10_000; key += 2) {
            check(ledger.retire(key, 1L, 1L), "ID retirement lost an exact owner");
        }
        for (int key = 10_000; key < 15_000; key++) commitNew(ledger, key);
        check(ledger.size() == 10_000,
                "tombstone churn changed live ID cardinality or exhausted probing");

        RtSectionAssetIdLedger.Reservation held = ledger.reserveExisting(1L, 1L, 1L);
        check(held != null && held != RtSectionAssetIdLedger.Reservation.BUSY,
                "existing identity could not be reserved");
        check(ledger.reserveExisting(1L, 1L, 1L) == RtSectionAssetIdLedger.Reservation.BUSY,
                "concurrent reservation was confused with an absent identity");
        ledger.rollback(held);
    }

    private static void commitNew(RtSectionAssetIdLedger ledger, long key) {
        RtSectionAssetIdLedger.Reservation reservation = ledger.reserve(key, 1L, 1L);
        check(reservation != null && reservation != RtSectionAssetIdLedger.Reservation.BUSY,
                "valid stable ID reservation failed");
        RtSectionAssetIds prepared = ledger.prepare(reservation);
        check(ledger.commit(reservation, prepared), "valid stable ID commit failed");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

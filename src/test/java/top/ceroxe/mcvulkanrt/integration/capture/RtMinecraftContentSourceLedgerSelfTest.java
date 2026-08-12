package top.ceroxe.mcvulkanrt.integration.capture;

/** Mechanical contract for bounded source accounting; no renderer or Minecraft runtime needed. */
public final class RtMinecraftContentSourceLedgerSelfTest {
    private RtMinecraftContentSourceLedgerSelfTest() { }

    public static void main(String[] args) {
        RtMinecraftContentSourceLedger.reset();
        RtMinecraftContentSourceLedger.markCaptured(RtMinecraftContentSource.TERRAIN);
        RtMinecraftContentSourceLedger.markUploaded(RtMinecraftContentSource.UNKNOWN);
        RtMinecraftContentSourceLedger.markUnassociated(null);
        RtMinecraftContentSourceLedger.Snapshot first = RtMinecraftContentSourceLedger.snapshot();
        check(first.source(RtMinecraftContentSource.TERRAIN).captured() == 1L,
                "terrain capture was not recorded");
        check(first.source(RtMinecraftContentSource.UNKNOWN).uploaded() == 1L,
                "unknown upload was not recorded");
        check(first.source(RtMinecraftContentSource.UNKNOWN).unassociated() == 1L,
                "null source was not classified as unknown");
        check(first.source(RtMinecraftContentSource.SKY).unsupported() == 1L
                        && first.source(RtMinecraftContentSource.CLOUD).unsupported() == 1L
                        && first.source(RtMinecraftContentSource.WEATHER).unsupported() == 1L
                        && first.source(RtMinecraftContentSource.WORLD_BORDER).unsupported() == 1L,
                "GPU-only sources are not explicit gaps");

        RtMinecraftContentSourceLedger.reset();
        RtMinecraftContentSourceLedger.Snapshot second = RtMinecraftContentSourceLedger.snapshot();
        check(second.source(RtMinecraftContentSource.TERRAIN).captured() == 0L,
                "reset retained the previous frame");
        check(second.source(RtMinecraftContentSource.UNKNOWN).uploaded() == 0L,
                "reset retained unknown upload count");
        check(second.source(RtMinecraftContentSource.SKY).unsupported() == 1L,
                "reset lost explicit unsupported state");
        System.out.println("CAPTURE_FIRST_CONTENT_LEDGER_PASS reset=true unknown=true gpuOnlyExplicit=true");
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}

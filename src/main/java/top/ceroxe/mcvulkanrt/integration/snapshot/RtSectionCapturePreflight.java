package top.ceroxe.mcvulkanrt.integration.snapshot;

/**
 * Reusable client-thread result for pre-capture semantic admission.
 *
 * <p>The caller owns one instance and may reuse it after the current decision has been copied.
 * This avoids allocating one result object for every G4 ready hint while still carrying the exact
 * revisions needed to suppress irrelevant wakeups without relying on a collision-prone hash.</p>
 */
public final class RtSectionCapturePreflight {
    private RtSectionCaptureAdmission admission = RtSectionCaptureAdmission.NOT_READY;
    private long sectionKey;
    private long levelEpoch;
    private long recordGeneration;
    private long geometryInputRevision;
    private long assetResourceGeneration;
    private long renderConfigEpoch;

    public RtSectionCaptureAdmission admission() {
        return admission;
    }

    public long sectionKey() {
        return sectionKey;
    }

    public long levelEpoch() {
        return levelEpoch;
    }

    public long recordGeneration() {
        return recordGeneration;
    }

    public long geometryInputRevision() {
        return geometryInputRevision;
    }

    public long assetResourceGeneration() {
        return assetResourceGeneration;
    }

    public long renderConfigEpoch() {
        return renderConfigEpoch;
    }

    public void reset(long sectionKey) {
        set(RtSectionCaptureAdmission.NOT_READY, sectionKey, 0L, 0L, 0L, 0L, 0L);
    }

    public void set(
            RtSectionCaptureAdmission admission,
            long sectionKey,
            long levelEpoch,
            long recordGeneration,
            long geometryInputRevision,
            long assetResourceGeneration,
            long renderConfigEpoch
    ) {
        if (admission == null) throw new NullPointerException("admission");
        this.admission = admission;
        this.sectionKey = sectionKey;
        this.levelEpoch = levelEpoch;
        this.recordGeneration = recordGeneration;
        this.geometryInputRevision = geometryInputRevision;
        this.assetResourceGeneration = assetResourceGeneration;
        this.renderConfigEpoch = renderConfigEpoch;
    }
}

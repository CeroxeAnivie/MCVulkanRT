package top.ceroxe.mcvulkanrt.renderer.rt.acceleration;

/** Scalar readiness snapshot for section-owned world-TLAS inputs. */
public record RtSectionTlasBuildStats(
        long revision,
        long resourceRevision,
        long materialRevision,
        int instances,
        int pendingSectionBuilds,
        long pendingTriangles,
        long cachedTriangles
) {
    public RtSectionTlasBuildStats {
        if (revision < 0L || resourceRevision < 0L || materialRevision < 0L) {
            throw new IllegalArgumentException("section revisions must not be negative");
        }
        if (instances < 0) {
            throw new IllegalArgumentException("instances must not be negative");
        }
        if (pendingSectionBuilds < 0) {
            throw new IllegalArgumentException("pendingSectionBuilds must not be negative");
        }
        if (pendingTriangles < 0L) {
            throw new IllegalArgumentException("pendingTriangles must not be negative");
        }
        if (cachedTriangles < 0L) {
            throw new IllegalArgumentException("cachedTriangles must not be negative");
        }
    }

    public boolean hasPendingSectionBuilds() {
        return pendingSectionBuilds > 0;
    }
}

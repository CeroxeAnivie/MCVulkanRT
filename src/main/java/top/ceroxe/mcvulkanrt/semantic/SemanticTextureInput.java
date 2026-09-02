package top.ceroxe.mcvulkanrt.semantic;

/** Exact texture generation and bounded content proof consumed by a draw. */
public record SemanticTextureInput(long resourceId, long generation, long contentFingerprint,
        NativeReadLease[] leases, SemanticTextureCoverage[] coverage, boolean fullCoverage,
        int width, int height, int mipLevels, int samplerFilter, int addressModeU, int addressModeV) {
    public SemanticTextureInput {
        if (resourceId <= 0L || generation < 0L || contentFingerprint == 0L) {
            throw new IllegalArgumentException("texture input proof is incomplete");
        }
        leases = leases == null ? new NativeReadLease[0] : leases.clone();
        coverage = coverage == null ? new SemanticTextureCoverage[0] : coverage.clone();
        if (width < 0 || height < 0 || mipLevels < 0 || samplerFilter < 0 || samplerFilter > 2
                || addressModeU < 0 || addressModeU > 2 || addressModeV < 0 || addressModeV > 2) {
            throw new IllegalArgumentException("texture input descriptor is invalid");
        }
    }

    /** Compatibility constructor for existing complete-texture fixtures. */
    public SemanticTextureInput(long resourceId, long generation, long contentFingerprint,
            NativeReadLease[] leases) {
        this(resourceId, generation, contentFingerprint, leases, new SemanticTextureCoverage[0], true);
    }

    public SemanticTextureInput(long resourceId, long generation, long contentFingerprint,
            NativeReadLease lease) {
        this(resourceId, generation, contentFingerprint,
                lease == null ? new NativeReadLease[0] : new NativeReadLease[]{lease},
                new SemanticTextureCoverage[0], true);
    }

    public SemanticTextureInput(long resourceId, long generation, long contentFingerprint,
            NativeReadLease[] leases, SemanticTextureCoverage[] coverage, boolean fullCoverage) {
        this(resourceId, generation, contentFingerprint, leases, coverage, fullCoverage, 0, 0, 0, 0, 0, 0);
    }

    @Override public NativeReadLease[] leases() { return leases.clone(); }
    @Override public SemanticTextureCoverage[] coverage() { return coverage.clone(); }

    /** Package-local immutable array view used by the worker reducer. */
    NativeReadLease[] leasesView() { return leases; }

    /** Package-local immutable array view used by the replay oracle. */
    SemanticTextureCoverage[] coverageView() { return coverage; }

    /** Compatibility accessor for single-range callers; new code must use leases(). */
    public NativeReadLease lease() {
        return leases.length == 0 ? null : leases[0];
    }

    public boolean complete() {
        // Sparse allocations (notably atlases) legitimately have
        // fullCoverage=false.  Binding completeness proves that the captured
        // leases and descriptor are readable; the independent oracle checks
        // every draw's actual UV footprint against the sparse rectangles.
        if (leases.length == 0) return false;
        for (NativeReadLease lease : leases) if (lease == null || !lease.readable()) return false;
        return true;
    }

    public long stableHash() {
        long result = resourceId ^ generation ^ contentFingerprint ^ leases.length ^ (fullCoverage ? 1L : 0L)
                ^ ((long)width << 7) ^ ((long)height << 19) ^ ((long)mipLevels << 31) ^ samplerFilter
                ^ ((long)addressModeU << 43) ^ ((long)addressModeV << 47);
        for (NativeReadLease lease : leases) {
            long identity = lease == null ? 0L : lease.ownershipId() ^ lease.length();
            result = Long.rotateLeft(result ^ identity, 11);
        }
        for (SemanticTextureCoverage rectangle : coverage) {
            result = Long.rotateLeft(result ^ (rectangle == null ? 0L : rectangle.stableHash()), 7);
        }
        return result;
    }
}

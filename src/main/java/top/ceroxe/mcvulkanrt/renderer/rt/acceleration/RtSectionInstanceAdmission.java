package top.ceroxe.mcvulkanrt.renderer.rt.acceleration;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.renderer.RendererViewState;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Stateful Base/FarField admission for persistent section BLAS resources.
 *
 * <p>The resident scene is deliberately not the active ray tracing scene. Base
 * keeps the nearest full-detail sections, while FarField groups the remainder
 * into distance-scaled cells that can later own independent proxy BLASes and
 * material slots. A retention margin keeps instances near a capacity boundary
 * stable across small camera movements instead of rebuilding the TLAS every
 * time two equally distant sections exchange rank.</p>
 */
public final class RtSectionInstanceAdmission {
    private static final int NEAR_FAR_FIELD_SPAN = 2;
    private static final int MID_FAR_FIELD_SPAN = 4;
    private static final int DISTANT_FAR_FIELD_SPAN = 8;
    private static final int MID_FAR_FIELD_START_SECTIONS = 16;
    private static final int DISTANT_FAR_FIELD_START_SECTIONS = 32;

    private final int initialBaseCapacity;
    private final int initialFarFieldCellCapacity;
    private final int retentionMargin;
    private final boolean persistentResidentCoverage;
    private final boolean growFarFieldCapacityToFit;
    private final boolean growBaseCapacityToAuthoritativeView;
    private int baseCapacityHighWater;
    private int farFieldCellHighWater;
    private Set<SectionKey> retainedBaseSections = Set.of();
    private Set<FarFieldCellKey> retainedFarFieldCells = Set.of();
    /*
     * The renderer publishes source and completed-BLAS membership revisions.
     * Do not use Collection identity as a cache key here: HashMap.keySet()
     * keeps its identity while its membership changes.  This is the RT
     * equivalent of UE's cached instance handles: stable slots are retained
     * until an explicit ownership mutation invalidates them.
     */
    private Admission cachedAdmission;
    private long cachedResidentMembershipRevision = -1L;
    private long cachedBaseAvailabilityRevision = -1L;
    /*
     * Membership ownership is revisioned by RtSectionBlasCache.  Snapshot it
     * once at that boundary instead of defensively rebuilding Set.copyOf on
     * every camera publication.  The source collections are mutable map views,
     * so retaining them directly would let a later enqueue mutate an in-flight
     * admission.  These immutable snapshots are therefore both the allocation
     * fix and the renderer/submission lifetime boundary.
     */
    private Set<SectionKey> cachedResidentSections = Set.of();
    private Set<SectionKey> cachedBaseAvailableSections = Set.of();
    private long cachedResidentSnapshotRevision = -1L;
    private long cachedBaseAvailabilitySnapshotRevision = -1L;
    private long cachedMembershipSnapshotHits;
    private long cachedMembershipSnapshotMisses;
    /*
     * A sampled JFR stack proves only that a caller entered the planner. These
     * counters make the ownership result explicit: invocation, immutable-plan
     * cache hit, and real Set/sort build are separate facts.
     */
    private long planInvocations;
    private long planBuilds;
    private int cachedBaseCapacity = -1;
    private boolean cachedViewSensitive;
    private RendererViewState cachedViewState = RendererViewState.allResident();
    private long cachedPlanHits;
    private long cachedPlanMisses;

    public RtSectionInstanceAdmission(int baseCapacity, int farFieldCellCapacity, int retentionMargin) {
        this(baseCapacity, farFieldCellCapacity, retentionMargin, false, false, false);
    }

    public RtSectionInstanceAdmission(
            int baseCapacity,
            int farFieldCellCapacity,
            int retentionMargin,
            boolean persistentResidentCoverage,
            boolean growFarFieldCapacityToFit
    ) {
        this(
                baseCapacity,
                farFieldCellCapacity,
                retentionMargin,
                persistentResidentCoverage,
                growFarFieldCapacityToFit,
                false
        );
    }

    public RtSectionInstanceAdmission(
            int baseCapacity,
            int farFieldCellCapacity,
            int retentionMargin,
            boolean persistentResidentCoverage,
            boolean growFarFieldCapacityToFit,
            boolean growBaseCapacityToAuthoritativeView
    ) {
        if (baseCapacity <= 0) {
            throw new IllegalArgumentException("baseCapacity must be positive");
        }
        if (farFieldCellCapacity <= 0) {
            throw new IllegalArgumentException("farFieldCellCapacity must be positive");
        }
        if (retentionMargin < 0) {
            throw new IllegalArgumentException("retentionMargin must not be negative");
        }
        this.initialBaseCapacity = baseCapacity;
        this.initialFarFieldCellCapacity = farFieldCellCapacity;
        this.retentionMargin = retentionMargin;
        this.persistentResidentCoverage = persistentResidentCoverage;
        this.growFarFieldCapacityToFit = growFarFieldCapacityToFit;
        this.growBaseCapacityToAuthoritativeView = growBaseCapacityToAuthoritativeView;
        this.baseCapacityHighWater = baseCapacity;
        this.farFieldCellHighWater = farFieldCellCapacity;
    }

    public synchronized Admission plan(RendererViewState viewState, Collection<SectionKey> residentSectionKeys) {
        return plan(viewState, residentSectionKeys, residentSectionKeys);
    }

    public synchronized Admission plan(
            RendererViewState viewState,
            Collection<SectionKey> residentSectionKeys,
            Collection<SectionKey> baseAvailableSectionKeys
    ) {
        /*
         * Compatibility entry point for isolated callers and tests that do
         * not own a membership revision.  It deliberately does not cache:
         * a mutable Collection can change without any observable token.
         */
        return buildPlan(viewState, residentSectionKeys, baseAvailableSectionKeys);
    }

    public synchronized Admission plan(
            RendererViewState viewState,
            Collection<SectionKey> residentSectionKeys,
            Collection<SectionKey> baseAvailableSectionKeys,
            long residentMembershipRevision,
            long baseAvailabilityRevision
    ) {
        Objects.requireNonNull(viewState, "viewState");
        Objects.requireNonNull(residentSectionKeys, "residentSectionKeys");
        Objects.requireNonNull(baseAvailableSectionKeys, "baseAvailableSectionKeys");
        if (residentMembershipRevision < 0L || baseAvailabilityRevision < 0L) {
            throw new IllegalArgumentException("admission membership revisions must not be negative");
        }
        planInvocations++;

        MembershipSnapshot membership = snapshotMembership(
                residentSectionKeys,
                baseAvailableSectionKeys,
                residentMembershipRevision,
                baseAvailabilityRevision
        );
        int baseCapacity = effectiveBaseCapacity(viewState);
        boolean viewSensitive = viewAffectsAdmission(
                viewState,
                membership.residentSections(),
                membership.baseAvailableSections(),
                baseCapacity
        );
        if (cachedAdmission != null
                && cachedResidentMembershipRevision == residentMembershipRevision
                && cachedBaseAvailabilityRevision == baseAvailabilityRevision
                && cachedBaseCapacity == baseCapacity
                && cachedViewSensitive == viewSensitive
                && (!viewSensitive || sameAdmissionView(cachedViewState, viewState))) {
            cachedPlanHits++;
            return cachedAdmission;
        }

        cachedPlanMisses++;
        Admission admission = buildPlan(
                viewState,
                membership.residentSections(),
                membership.baseAvailableSections(),
                baseCapacity
        );
        cachedAdmission = admission;
        cachedResidentMembershipRevision = residentMembershipRevision;
        cachedBaseAvailabilityRevision = baseAvailabilityRevision;
        cachedBaseCapacity = baseCapacity;
        cachedViewSensitive = viewSensitive;
        cachedViewState = viewState;
        return admission;
    }

    private Admission buildPlan(
            RendererViewState viewState,
            Collection<SectionKey> residentSectionKeys,
            Collection<SectionKey> baseAvailableSectionKeys
    ) {
        return buildPlan(
                Objects.requireNonNull(viewState, "viewState"),
                Objects.requireNonNull(residentSectionKeys, "residentSectionKeys"),
                Objects.requireNonNull(baseAvailableSectionKeys, "baseAvailableSectionKeys"),
                effectiveBaseCapacity(viewState)
        );
    }

    private Admission buildPlan(
            RendererViewState viewState,
            Collection<SectionKey> residentSectionKeys,
            Collection<SectionKey> baseAvailableSectionKeys,
            int baseCapacity
    ) {
        planBuilds++;
        Set<SectionKey> residentSections = sectionSet(residentSectionKeys);
        Set<SectionKey> baseAvailableSections = sectionSet(baseAvailableSectionKeys);
        if (!residentSections.containsAll(baseAvailableSections)) {
            throw new IllegalArgumentException("Base-available sections must be resident source sections");
        }
        if (!viewState.authoritative()) {
            List<SectionKey> allResident = baseAvailableSections.stream()
                    .sorted(stableSectionOrder())
                    .toList();
            retainedBaseSections = Set.copyOf(allResident);
            retainedFarFieldCells = Set.of();
            return new Admission(allResident, List.of(), allResident.size(), 0);
        }
        if (!persistentResidentCoverage
                && residentSections.size() <= baseCapacity
                && baseAvailableSections.containsAll(residentSections)) {
            /*
             * UE5 GPUScene keeps persistent primitives resident and treats view
             * relevance as a consumer-side selection. Rebuilding the TLAS from
             * Minecraft's rotating frustum when every resident section already
             * fits the Base budget turns camera motion into topology churn.
             * Keep the complete resident set in stable section order; only real
             * section residency changes may alter this compact TLAS.
             */
            List<SectionKey> allResident = residentSections.stream()
                    .sorted(stableSectionOrder())
                    .toList();
            retainedBaseSections = Set.copyOf(allResident);
            retainedFarFieldCells = Set.of();
            return new Admission(allResident, List.of(), allResident.size(), 0);
        }

        if (persistentResidentCoverage && residentSections.size() <= baseCapacity) {
            /*
             * GPUScene keeps persistent primitive identities independent from
             * per-view relevance. While Minecraft's complete resident section
             * set fits the exact BLAS/TLAS capacity, making Base membership a
             * function of the rotating frustum needlessly converts camera motion
             * into FarField topology churn. Admit every completed exact BLAS in
             * canonical order and use FarField only as temporary coverage for
             * source sections whose exact BLAS is still building.
             */
            List<SectionKey> baseSections = baseAvailableSections.stream()
                    .sorted(stableSectionOrder())
                    .toList();
            Set<SectionKey> baseSet = baseAvailableSections;
            if (baseSet.containsAll(residentSections)) {
                /*
                 * Every resident primitive already has an exact Base slot.
                 * Its active TLAS identity is therefore independent from the
                 * camera and raster-frustum order; ranking the complete 32
                 * distance set here merely manufactures CPU work.  This is the
                 * direct GPUScene case: persistent slot ownership is complete,
                 * so view relevance has no topology work left to perform.
                 */
                retainedBaseSections = baseSet;
                retainedFarFieldCells = Set.of();
                return new Admission(baseSections, List.of(), residentSections.size(), 0);
            }
            List<SectionKey> rankedResidentSections = rankVisibleSections(
                    viewState,
                    List.copyOf(residentSections)
            );
            List<FarFieldCell> farFieldCells = selectFarFieldCellsWithRetention(
                    buildFarFieldCells(viewState, rankedResidentSections, baseSet)
            );
            int coveredSections = baseSections.size();
            for (FarFieldCell cell : farFieldCells) {
                coveredSections = Math.addExact(coveredSections, cell.sourceSections().size());
            }
            retainedBaseSections = baseSet;
            retainedFarFieldCells = farFieldCells.stream()
                    .map(FarFieldCell::key)
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            return new Admission(
                    baseSections,
                    farFieldCells,
                    residentSections.size(),
                    residentSections.size() - coveredSections
            );
        }

        List<SectionKey> coverageSections = persistentResidentCoverage
                ? rankVisibleSections(viewState, List.copyOf(residentSections))
                : visibleResidentSections(viewState, residentSections);
        if (coverageSections.isEmpty()) {
            retainedBaseSections = Set.of();
            retainedFarFieldCells = Set.of();
            return Admission.empty();
        }

        List<SectionKey> rankedSections = rankVisibleSections(viewState, coverageSections);
        List<SectionKey> rankedBaseCandidates = persistentResidentCoverage
                ? rankVisibleSections(viewState, List.copyOf(baseAvailableSections))
                : rankedSections;
        List<SectionKey> rankedBaseAvailableSections = rankedBaseCandidates.stream()
                .filter(baseAvailableSections::contains)
                .toList();
        List<SectionKey> baseSections = selectWithRetention(
                rankedBaseAvailableSections,
                retainedBaseSections,
                baseCapacity,
                retentionMargin
        );
        Set<SectionKey> baseSet = Set.copyOf(baseSections);
        List<FarFieldCell> rankedFarFieldCells = buildFarFieldCells(viewState, rankedSections, baseSet);
        List<FarFieldCell> farFieldCells = selectFarFieldCellsWithRetention(rankedFarFieldCells);

        int coveredSections = baseSections.size();
        for (FarFieldCell cell : farFieldCells) {
            coveredSections = Math.addExact(coveredSections, cell.sourceSections().size());
        }
        retainedBaseSections = baseSet;
        retainedFarFieldCells = farFieldCells.stream()
                .map(FarFieldCell::key)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        return new Admission(
                baseSections,
                farFieldCells,
                coverageSections.size(),
                coverageSections.size() - coveredSections
        );
    }

    /**
     * Returns whether camera/frustum data can change the active instance
     * topology for the supplied resident source set.  Callers use this to keep
     * a persistent Base-only snapshot across view publications; source,
     * geometry and material revisions remain independently invalidating.
     */
    public synchronized boolean viewAffectsAdmission(
            RendererViewState viewState,
            Collection<SectionKey> residentSectionKeys
    ) {
        Objects.requireNonNull(viewState, "viewState");
        Objects.requireNonNull(residentSectionKeys, "residentSectionKeys");
        return viewAffectsAdmission(
                viewState,
                residentSectionKeys,
                residentSectionKeys,
                effectiveBaseCapacity(viewState)
        );
    }

    public synchronized boolean viewAffectsAdmission(
            RendererViewState viewState,
            Collection<SectionKey> residentSectionKeys,
            Collection<SectionKey> baseAvailableSectionKeys
    ) {
        Objects.requireNonNull(viewState, "viewState");
        Objects.requireNonNull(residentSectionKeys, "residentSectionKeys");
        Objects.requireNonNull(baseAvailableSectionKeys, "baseAvailableSectionKeys");
        return viewAffectsAdmission(
                viewState,
                residentSectionKeys,
                baseAvailableSectionKeys,
                effectiveBaseCapacity(viewState)
        );
    }

    private boolean viewAffectsAdmission(
            RendererViewState viewState,
            Collection<SectionKey> residentSectionKeys,
            Collection<SectionKey> baseAvailableSectionKeys,
            int baseCapacity
    ) {
        if (!viewState.authoritative()) {
            return false;
        }
        /*
         * Even below the exact-slot capacity, incomplete BLAS availability
         * produces camera-ranked FarField cells.  Treating that warm-up state
         * as view-independent reused a stale proxy plan after rotation.
         */
        return residentSectionKeys.size() > baseCapacity
                || !baseAvailableSectionKeys.containsAll(residentSectionKeys);
    }

    synchronized int baseCapacityHighWater() {
        return baseCapacityHighWater;
    }

    public synchronized long cachedPlanHits() {
        return cachedPlanHits;
    }

    public synchronized long cachedPlanMisses() {
        return cachedPlanMisses;
    }

    public synchronized long cachedMembershipSnapshotHits() {
        return cachedMembershipSnapshotHits;
    }

    public synchronized long cachedMembershipSnapshotMisses() {
        return cachedMembershipSnapshotMisses;
    }

    synchronized long planInvocations() {
        return planInvocations;
    }

    synchronized long planBuilds() {
        return planBuilds;
    }

    private MembershipSnapshot snapshotMembership(
            Collection<SectionKey> residentSectionKeys,
            Collection<SectionKey> baseAvailableSectionKeys,
            long residentMembershipRevision,
            long baseAvailabilityRevision
    ) {
        boolean residentStable = cachedResidentSnapshotRevision == residentMembershipRevision;
        boolean baseAvailableStable = cachedBaseAvailabilitySnapshotRevision == baseAvailabilityRevision;
        if (residentStable && baseAvailableStable) {
            cachedMembershipSnapshotHits++;
            return new MembershipSnapshot(cachedResidentSections, cachedBaseAvailableSections);
        }

        /*
         * Rebuild only the ownership domain whose producer revision changed.
         * Base availability is allowed to change independently while section
         * source membership remains stable during asynchronous BLAS warm-up.
         */
        if (!residentStable) {
            cachedResidentSections = PackedSectionSet.copyOf(residentSectionKeys);
            cachedResidentSnapshotRevision = residentMembershipRevision;
        }
        if (!baseAvailableStable) {
            cachedBaseAvailableSections = PackedSectionSet.copyOf(baseAvailableSectionKeys);
            cachedBaseAvailabilitySnapshotRevision = baseAvailabilityRevision;
        }
        if (!cachedResidentSections.containsAll(cachedBaseAvailableSections)) {
            throw new IllegalArgumentException("Base-available sections must be resident source sections");
        }
        cachedMembershipSnapshotMisses++;
        return new MembershipSnapshot(cachedResidentSections, cachedBaseAvailableSections);
    }

    private boolean sameAdmissionView(RendererViewState first, RendererViewState second) {
        return first.authoritative() == second.authoritative()
                && first.cameraValid() == second.cameraValid()
                && first.cameraSectionX() == second.cameraSectionX()
                && first.cameraSectionY() == second.cameraSectionY()
                && first.cameraSectionZ() == second.cameraSectionZ()
                /*
                 * Persistent coverage ranks the renderer-owned resident
                 * membership, never Minecraft's rotating raster render list.
                 * Keeping that list in this key made yaw-only updates rebuild
                 * an identical Base/FarField plan and allocate its complete
                 * Set/sort graph. Legacy view-owned admission still needs the
                 * list because it deliberately selects only visible sections.
                 */
                && (persistentResidentCoverage
                || first.visibleSectionKeys().equals(second.visibleSectionKeys()));
    }

    private int effectiveBaseCapacity(RendererViewState viewState) {
        if (!growBaseCapacityToAuthoritativeView || !viewState.authoritative()) {
            return baseCapacityHighWater;
        }
        baseCapacityHighWater = Math.max(baseCapacityHighWater, viewState.visibleSectionKeys().size());
        return baseCapacityHighWater;
    }

    private List<FarFieldCell> selectFarFieldCellsWithRetention(List<FarFieldCell> rankedCells) {
        Map<FarFieldCellKey, FarFieldCell> cellsByKey = new HashMap<>();
        for (FarFieldCell cell : rankedCells) {
            cellsByKey.put(cell.key(), cell);
        }

        int farFieldCellCapacity = effectiveFarFieldCellCapacity(rankedCells.size());
        int retentionLimit = Math.min(rankedCells.size(), saturatedAdd(farFieldCellCapacity, retentionMargin));
        Set<FarFieldCellKey> retentionCandidates = new HashSet<>();
        for (int index = 0; index < retentionLimit; index++) {
            retentionCandidates.add(rankedCells.get(index).key());
        }
        LinkedHashSet<FarFieldCellKey> selected = new LinkedHashSet<>();
        for (FarFieldCell cell : rankedCells) {
            if (retainedFarFieldCells.contains(cell.key()) && retentionCandidates.contains(cell.key())) {
                selected.add(cell.key());
                if (selected.size() == farFieldCellCapacity) {
                    break;
                }
            }
        }
        for (FarFieldCell cell : rankedCells) {
            if (selected.size() == farFieldCellCapacity) {
                break;
            }
            selected.add(cell.key());
        }

        List<FarFieldCell> result = new ArrayList<>(selected.size());
        for (FarFieldCellKey key : selected) {
            result.add(cellsByKey.get(key));
        }
        result.sort(farFieldCellOrder());
        return List.copyOf(result);
    }

    private int effectiveFarFieldCellCapacity(int requiredCells) {
        if (!growFarFieldCapacityToFit || requiredCells <= farFieldCellHighWater) {
            return farFieldCellHighWater;
        }
        farFieldCellHighWater = nextPowerOfTwo(requiredCells);
        return farFieldCellHighWater;
    }

    private static int nextPowerOfTwo(int value) {
        if (value <= 1) {
            return 1;
        }
        if (value > 1 << 30) {
            return Integer.MAX_VALUE;
        }
        return 1 << (32 - Integer.numberOfLeadingZeros(value - 1));
    }

    private static int saturatedAdd(int left, int right) {
        long result = (long) left + right;
        return result >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) result;
    }

    private static List<SectionKey> visibleResidentSections(
            RendererViewState viewState,
            Set<SectionKey> residentSections
    ) {
        List<SectionKey> result = new ArrayList<>();
        for (SectionKey key : viewState.visibleSectionKeys()) {
            if (residentSections.contains(key)) {
                result.add(key);
            }
        }
        return List.copyOf(result);
    }

    private static List<SectionKey> rankVisibleSections(
            RendererViewState viewState,
            List<SectionKey> visibleSections
    ) {
        List<SectionKey> ranked = new ArrayList<>(visibleSections);
        if (viewState.cameraValid()) {
            ranked.sort(Comparator
                    .comparingLong((SectionKey key) -> sectionDistanceSquared(key, viewState))
                    .thenComparing(stableSectionOrder()));
        }
        return List.copyOf(ranked);
    }

    private static List<SectionKey> selectWithRetention(
            List<SectionKey> rankedSections,
            Set<SectionKey> retainedSections,
            int capacity,
            int retentionMargin
    ) {
        int retentionLimit = Math.min(rankedSections.size(), capacity + retentionMargin);
        Set<SectionKey> retentionCandidates = new HashSet<>(rankedSections.subList(0, retentionLimit));
        LinkedHashSet<SectionKey> selected = new LinkedHashSet<>();
        for (SectionKey key : rankedSections) {
            if (retainedSections.contains(key) && retentionCandidates.contains(key)) {
                selected.add(key);
                if (selected.size() == capacity) {
                    break;
                }
            }
        }
        for (SectionKey key : rankedSections) {
            if (selected.size() == capacity) {
                break;
            }
            selected.add(key);
        }
        return List.copyOf(selected);
    }

    private static List<FarFieldCell> buildFarFieldCells(
            RendererViewState viewState,
            List<SectionKey> rankedSections,
            Set<SectionKey> baseSections
    ) {
        Map<FarFieldCellKey, FarFieldCellBuilder> builders = new LinkedHashMap<>();
        for (SectionKey key : rankedSections) {
            if (baseSections.contains(key)) {
                continue;
            }
            int span = farFieldSpan(key, viewState);
            FarFieldCellKey cellKey = new FarFieldCellKey(
                    Math.floorDiv(key.x(), span) * span,
                    Math.floorDiv(key.z(), span) * span,
                    span
            );
            builders.computeIfAbsent(cellKey, FarFieldCellBuilder::new)
                    .add(key, viewState.cameraValid() ? sectionDistanceSquared(key, viewState) : 0L);
        }

        List<FarFieldCell> cells = new ArrayList<>(builders.size());
        for (FarFieldCellBuilder builder : builders.values()) {
            cells.add(builder.build());
        }
        cells.sort(farFieldCellOrder());
        return List.copyOf(cells);
    }

    private static int farFieldSpan(SectionKey key, RendererViewState viewState) {
        if (!viewState.cameraValid()) {
            return NEAR_FAR_FIELD_SPAN;
        }
        long deltaX = Math.abs((long) key.x() - viewState.cameraSectionX());
        long deltaZ = Math.abs((long) key.z() - viewState.cameraSectionZ());
        long horizontalDistance = Math.max(deltaX, deltaZ);
        if (horizontalDistance >= DISTANT_FAR_FIELD_START_SECTIONS) {
            return DISTANT_FAR_FIELD_SPAN;
        }
        if (horizontalDistance >= MID_FAR_FIELD_START_SECTIONS) {
            return MID_FAR_FIELD_SPAN;
        }
        return NEAR_FAR_FIELD_SPAN;
    }

    private static Comparator<FarFieldCell> farFieldCellOrder() {
        return Comparator.comparingLong(FarFieldCell::distanceSquared)
                .thenComparingInt(cell -> cell.key().spanSections())
                .thenComparingInt(cell -> cell.key().originSectionX())
                .thenComparingInt(cell -> cell.key().originSectionZ());
    }

    private static Comparator<SectionKey> stableSectionOrder() {
        return Comparator.comparingInt(SectionKey::x)
                .thenComparingInt(SectionKey::y)
                .thenComparingInt(SectionKey::z);
    }

    private static long sectionDistanceSquared(SectionKey key, RendererViewState viewState) {
        long deltaX = (long) key.x() - viewState.cameraSectionX();
        long deltaY = (long) key.y() - viewState.cameraSectionY();
        long deltaZ = (long) key.z() - viewState.cameraSectionZ();
        return saturatedSquareSum(deltaX, deltaY, deltaZ);
    }

    private static long saturatedSquareSum(long first, long second, long third) {
        try {
            long firstSquare = Math.multiplyExact(first, first);
            long secondSquare = Math.multiplyExact(second, second);
            long thirdSquare = Math.multiplyExact(third, third);
            return Math.addExact(Math.addExact(firstSquare, secondSquare), thirdSquare);
        } catch (ArithmeticException ignored) {
            return Long.MAX_VALUE;
        }
    }

    @SuppressWarnings("unchecked")
    private static Set<SectionKey> sectionSet(Collection<SectionKey> sectionKeys) {
        /*
         * The revision-aware path supplies immutable Set snapshots. The
         * compatibility overload may still receive a List, for which we keep
         * the old defensive copy. Java erases the generic type of Set, while
         * every public entry point is statically typed to SectionKey.
         */
        if (sectionKeys instanceof Set<?>) {
            return (Set<SectionKey>) sectionKeys;
        }
        return PackedSectionSet.copyOf(sectionKeys);
    }

    /**
     * Immutable, value-equivalent Set publication backed by packed Minecraft
     * section coordinates. This changes neither admission membership nor
     * ordering decisions: every planner branch still applies its existing
     * canonical sort before publishing Base/FarField output. It only avoids
     * rebuilding an object-probed SetN table on each BLAS-availability revision.
     */
    private static final class PackedSectionSet extends AbstractSet<SectionKey> {
        private final List<SectionKey> keys;
        private final LongOpenHashSet packedKeys;

        private PackedSectionSet(Collection<SectionKey> source) {
            Objects.requireNonNull(source, "source");
            ArrayList<SectionKey> copiedKeys = new ArrayList<>(source.size());
            LongOpenHashSet copiedPackedKeys = new LongOpenHashSet(source.size());
            for (SectionKey key : source) {
                SectionKey nonNullKey = Objects.requireNonNull(key, "section membership key");
                if (!copiedPackedKeys.add(packedSection(nonNullKey))) {
                    throw new IllegalArgumentException("section membership must not contain duplicates: " + nonNullKey);
                }
                copiedKeys.add(nonNullKey);
            }
            keys = List.copyOf(copiedKeys);
            packedKeys = copiedPackedKeys;
        }

        static PackedSectionSet copyOf(Collection<SectionKey> source) {
            return source instanceof PackedSectionSet packed ? packed : new PackedSectionSet(source);
        }

        @Override
        public Iterator<SectionKey> iterator() {
            return keys.iterator();
        }

        @Override
        public int size() {
            return keys.size();
        }

        @Override
        public boolean contains(Object candidate) {
            return candidate instanceof SectionKey key && packedKeys.contains(packedSection(key));
        }

        private static long packedSection(SectionKey key) {
            return SectionPos.asLong(key.x(), key.y(), key.z());
        }
    }

    private record MembershipSnapshot(
            Set<SectionKey> residentSections,
            Set<SectionKey> baseAvailableSections
    ) {
    }

    public record Admission(
            List<SectionKey> baseSections,
            List<FarFieldCell> farFieldCells,
            int visibleResidentSections,
            int uncoveredSections
    ) {
        public Admission {
            baseSections = List.copyOf(baseSections);
            farFieldCells = List.copyOf(farFieldCells);
            if (visibleResidentSections < 0 || uncoveredSections < 0 || uncoveredSections > visibleResidentSections) {
                throw new IllegalArgumentException("invalid admission coverage counts");
            }
            int coveredSections = validateCoveredSections(baseSections, farFieldCells);
            if (coveredSections + uncoveredSections != visibleResidentSections) {
                throw new IllegalArgumentException("admission coverage must equal visible resident section count");
            }
        }

        static Admission empty() {
            return new Admission(List.of(), List.of(), 0, 0);
        }

        public int coveredSections() {
            return visibleResidentSections - uncoveredSections;
        }

        private static int validateCoveredSections(
                List<SectionKey> baseSections,
                List<FarFieldCell> farFieldCells
        ) {
            /*
             * JFR proved the old HashSet<SectionKey> validation allocated a
             * HashMap node per section on the ACTIVE path.  Keep the same
             * duplicate/overlap invariant, but validate packed section
             * coordinates: the admission boundary cares about Minecraft's
             * section identity, not record-object allocation.
             */
            int expectedSize = baseSections.size();
            for (FarFieldCell cell : farFieldCells) {
                expectedSize = Math.addExact(expectedSize, cell.sourceSections().size());
            }
            LongOpenHashSet covered = new LongOpenHashSet(expectedSize);
            for (SectionKey section : baseSections) {
                if (!covered.add(packedSection(section))) {
                    throw new IllegalArgumentException("base admission must not contain duplicate sections");
                }
            }
            for (FarFieldCell cell : farFieldCells) {
                for (SectionKey sourceSection : cell.sourceSections()) {
                    if (!covered.add(packedSection(sourceSection))) {
                        throw new IllegalArgumentException("section admitted to multiple Base/FarField layers");
                    }
                }
            }
            return covered.size();
        }

        private static long packedSection(SectionKey key) {
            return SectionPos.asLong(key.x(), key.y(), key.z());
        }
    }

    public record FarFieldCell(FarFieldCellKey key, List<SectionKey> sourceSections, long distanceSquared) {
        public FarFieldCell {
            key = Objects.requireNonNull(key, "key");
            sourceSections = List.copyOf(sourceSections);
            if (sourceSections.isEmpty()) {
                throw new IllegalArgumentException("far-field cell must contain source sections");
            }
            if (distanceSquared < 0L) {
                throw new IllegalArgumentException("distanceSquared must not be negative");
            }
            for (SectionKey sourceSection : sourceSections) {
                if (!key.contains(sourceSection)) {
                    throw new IllegalArgumentException("far-field source section lies outside its cell");
                }
            }
        }
    }

    public record FarFieldCellKey(int originSectionX, int originSectionZ, int spanSections) {
        public FarFieldCellKey {
            if (spanSections <= 0 || (spanSections & (spanSections - 1)) != 0) {
                throw new IllegalArgumentException("far-field span must be a positive power of two");
            }
            if (Math.floorMod(originSectionX, spanSections) != 0
                    || Math.floorMod(originSectionZ, spanSections) != 0) {
                throw new IllegalArgumentException("far-field origin must align to its span");
            }
        }

        public boolean contains(SectionKey key) {
            Objects.requireNonNull(key, "key");
            return key.x() >= originSectionX
                    && key.x() < (long) originSectionX + spanSections
                    && key.z() >= originSectionZ
                    && key.z() < (long) originSectionZ + spanSections;
        }
    }

    private static final class FarFieldCellBuilder {
        private final FarFieldCellKey key;
        private final List<SectionKey> sourceSections = new ArrayList<>();
        private long distanceSquared = Long.MAX_VALUE;

        private FarFieldCellBuilder(FarFieldCellKey key) {
            this.key = Objects.requireNonNull(key, "key");
        }

        private void add(SectionKey sourceSection, long sourceDistanceSquared) {
            sourceSections.add(Objects.requireNonNull(sourceSection, "sourceSection"));
            distanceSquared = Math.min(distanceSquared, sourceDistanceSquared);
        }

        private FarFieldCell build() {
            sourceSections.sort(stableSectionOrder());
            return new FarFieldCell(key, sourceSections, distanceSquared);
        }
    }
}

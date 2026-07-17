package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.AbstractSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable renderer view produced by Minecraft's completed section-visibility pass.
 *
 * <p>The resident RT scene and the active RT view deliberately have different
 * lifetimes. Section BLASes and material slots remain persistent, while this
 * value identifies which stable instances are eligible for the current TLAS.</p>
 */
public record RendererViewState(
        long revision,
        boolean authoritative,
        boolean cameraValid,
        int cameraSectionX,
        int cameraSectionY,
        int cameraSectionZ,
        List<SectionKey> visibleSectionKeys
) {
    private static final Comparator<SectionKey> SECTION_ORDER = Comparator
            .comparingInt(SectionKey::x)
            .thenComparingInt(SectionKey::y)
            .thenComparingInt(SectionKey::z);
    private static final RendererViewState ALL_RESIDENT =
            new RendererViewState(0L, false, false, 0, 0, 0, List.of());

    public RendererViewState {
        if (revision < 0L) {
            throw new IllegalArgumentException("view revision must not be negative");
        }
        Objects.requireNonNull(visibleSectionKeys, "visibleSectionKeys");
        visibleSectionKeys = canonicalSectionKeys(visibleSectionKeys);
        if (!authoritative && !visibleSectionKeys.isEmpty()) {
            throw new IllegalArgumentException("non-authoritative view must not carry visible section keys");
        }
        if (!authoritative && cameraValid) {
            throw new IllegalArgumentException("non-authoritative view must not carry a camera section");
        }
    }

    public static List<SectionKey> canonicalVisibleSections(List<SectionKey> sectionKeys) {
        return canonicalSectionKeys(sectionKeys);
    }

    /**
     * Publishes section-key membership in the single canonical spatial order used
     * by renderer view, foreground epochs, and RT coverage snapshots.
     *
     * <p>Keeping this ordering here prevents downstream systems from rebuilding
     * ad-hoc {@code HashSet}/{@code Set.copyOf} mirrors merely to recover set
     * semantics on a hot path. The returned list is strictly ordered, immutable,
     * and duplicate-free.</p>
     */
    public static List<SectionKey> canonicalSectionKeys(List<SectionKey> sectionKeys) {
        Objects.requireNonNull(sectionKeys, "sectionKeys");
        boolean canonical = true;
        for (int index = 0; index < sectionKeys.size(); index++) {
            SectionKey current = Objects.requireNonNull(sectionKeys.get(index), "section key");
            if (index > 0 && SECTION_ORDER.compare(sectionKeys.get(index - 1), current) >= 0) {
                canonical = false;
                break;
            }
        }
        if (canonical) {
            return List.copyOf(sectionKeys);
        }
        return new LinkedHashSet<>(sectionKeys).stream().sorted(SECTION_ORDER).toList();
    }

    public static boolean isCanonicalSectionKeyList(List<SectionKey> sectionKeys) {
        Objects.requireNonNull(sectionKeys, "sectionKeys");
        for (int index = 0; index < sectionKeys.size(); index++) {
            SectionKey current = Objects.requireNonNull(sectionKeys.get(index), "section key");
            if (index > 0 && SECTION_ORDER.compare(sectionKeys.get(index - 1), current) >= 0) {
                return false;
            }
        }
        return true;
    }

    public static boolean containsCanonicalSection(List<SectionKey> canonicalSectionKeys, SectionKey key) {
        Objects.requireNonNull(canonicalSectionKeys, "canonicalSectionKeys");
        Objects.requireNonNull(key, "section key");
        return Collections.binarySearch(canonicalSectionKeys, key, SECTION_ORDER) >= 0;
    }

    public static RendererViewState allResident() {
        return ALL_RESIDENT;
    }

    public static RendererViewState minecraft(long revision, List<SectionKey> visibleSectionKeys) {
        return new RendererViewState(revision, true, false, 0, 0, 0, visibleSectionKeys);
    }

    public static RendererViewState minecraft(
            long revision,
            RendererFrameState frameState,
            List<SectionKey> visibleSectionKeys
    ) {
        Objects.requireNonNull(frameState, "frameState");
        if (!frameState.valid()) {
            return minecraft(revision, visibleSectionKeys);
        }
        return new RendererViewState(
                revision,
                true,
                true,
                blockToSection(frameState.cameraX()),
                blockToSection(frameState.cameraY()),
                blockToSection(frameState.cameraZ()),
                visibleSectionKeys
        );
    }

    /**
     * Tests membership against the canonical visible-section publication
     * without materializing a second 32-distance hash set.
     *
     * <p>The constructor guarantees strict {@link #SECTION_ORDER} ordering, so
     * each retained presentation section can be located in logarithmic time.
     * This is intentionally owned by the value that owns the ordering
     * invariant; downstream RT admission must not duplicate that comparator or
     * fall back to {@link List#containsAll(Collection)}'s quadratic scan.</p>
     */
    public boolean containsAllVisibleSections(Collection<SectionKey> sectionKeys) {
        Objects.requireNonNull(sectionKeys, "sectionKeys");
        if (sectionKeys.size() > visibleSectionKeys.size()) {
            return false;
        }
        for (SectionKey key : sectionKeys) {
            Objects.requireNonNull(key, "section key");
            if (!containsCanonicalSection(visibleSectionKeys, key)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Exposes the canonical visible generation as immutable set semantics
     * without materializing a second hash table.
     *
     * <p>The view is safe to retain because {@link #visibleSectionKeys} is an
     * immutable publication. Membership remains logarithmic and iteration
     * preserves the canonical spatial order used by successor admission.</p>
     */
    public Set<SectionKey> visibleSectionKeySet() {
        return visibleSectionKeys.isEmpty()
                ? Set.of()
                : new CanonicalVisibleSectionSet(visibleSectionKeys);
    }

    public String asLogFragment() {
        return "rendererView{revision=" + revision
                + ", authoritative=" + authoritative
                + ", cameraValid=" + cameraValid
                + ", visibleSections=" + visibleSectionKeys.size()
                + "}";
    }

    private static int blockToSection(double coordinate) {
        return (int) Math.floor(coordinate / 16.0D);
    }

    private static final class CanonicalVisibleSectionSet extends AbstractSet<SectionKey> {
        private final List<SectionKey> orderedKeys;

        private CanonicalVisibleSectionSet(List<SectionKey> orderedKeys) {
            this.orderedKeys = orderedKeys;
        }

        @Override
        public Iterator<SectionKey> iterator() {
            return orderedKeys.iterator();
        }

        @Override
        public int size() {
            return orderedKeys.size();
        }

        @Override
        public boolean contains(Object candidate) {
            return candidate instanceof SectionKey key
                    && containsCanonicalSection(orderedKeys, key);
        }
    }
}

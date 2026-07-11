package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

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
    private static final RendererViewState ALL_RESIDENT =
            new RendererViewState(0L, false, false, 0, 0, 0, List.of());

    public RendererViewState {
        if (revision < 0L) {
            throw new IllegalArgumentException("view revision must not be negative");
        }
        Objects.requireNonNull(visibleSectionKeys, "visibleSectionKeys");
        visibleSectionKeys = new LinkedHashSet<>(visibleSectionKeys).stream()
                .sorted(java.util.Comparator
                        .comparingInt(SectionKey::x)
                        .thenComparingInt(SectionKey::y)
                        .thenComparingInt(SectionKey::z))
                .toList();
        if (!authoritative && !visibleSectionKeys.isEmpty()) {
            throw new IllegalArgumentException("non-authoritative view must not carry visible section keys");
        }
        if (!authoritative && cameraValid) {
            throw new IllegalArgumentException("non-authoritative view must not carry a camera section");
        }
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
}

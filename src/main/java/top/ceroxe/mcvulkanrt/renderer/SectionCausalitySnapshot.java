package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Map;
import java.util.Objects;

/** Immutable causality identities aligned with one section revision publication. */
public final class SectionCausalitySnapshot {
    private static final SectionCausalitySnapshot EMPTY = new SectionCausalitySnapshot(
            SectionRevisionSnapshot.empty(),
            new RendererFrameCausality[0]
    );

    private final SectionRevisionSnapshot revisions;
    private final RendererFrameCausality[] causalities;

    private SectionCausalitySnapshot(
            SectionRevisionSnapshot revisions,
            RendererFrameCausality[] causalities
    ) {
        this.revisions = Objects.requireNonNull(revisions, "revisions");
        this.causalities = Objects.requireNonNull(causalities, "causalities");
        if (causalities.length != revisions.size()) {
            throw new IllegalArgumentException("section causality count must match section revisions");
        }
        for (RendererFrameCausality causality : causalities) {
            Objects.requireNonNull(causality, "section causality");
        }
    }

    public static SectionCausalitySnapshot empty() {
        return EMPTY;
    }

    public static SectionCausalitySnapshot constant(
            SectionRevisionSnapshot revisions,
            RendererFrameCausality causality
    ) {
        Objects.requireNonNull(revisions, "revisions");
        Objects.requireNonNull(causality, "causality");
        if (revisions.isEmpty()) {
            return EMPTY;
        }
        RendererFrameCausality[] values = new RendererFrameCausality[revisions.size()];
        java.util.Arrays.fill(values, causality);
        return new SectionCausalitySnapshot(revisions, values);
    }

    public static SectionCausalitySnapshot select(
            SectionRevisionSnapshot revisions,
            Map<SectionKey, RendererFrameCausality> source
    ) {
        Objects.requireNonNull(revisions, "revisions");
        Objects.requireNonNull(source, "source");
        if (revisions.isEmpty()) {
            return EMPTY;
        }
        RendererFrameCausality[] values = new RendererFrameCausality[revisions.size()];
        for (int index = 0; index < revisions.sectionKeys().size(); index++) {
            SectionKey key = revisions.sectionKeys().get(index);
            values[index] = Objects.requireNonNull(source.get(key), "section causality for " + key);
        }
        return new SectionCausalitySnapshot(revisions, values);
    }

    public SectionCausalitySnapshot rebase(SectionRevisionSnapshot targetRevisions) {
        Objects.requireNonNull(targetRevisions, "targetRevisions");
        if (!membership().equals(targetRevisions.membership())) {
            throw new IllegalArgumentException("section causality rebase requires equal memberships");
        }
        if (revisions == targetRevisions) {
            return this;
        }
        RendererFrameCausality[] values = new RendererFrameCausality[targetRevisions.size()];
        for (int index = 0; index < targetRevisions.sectionKeys().size(); index++) {
            SectionKey key = targetRevisions.sectionKeys().get(index);
            int sourceIndex = membership().canonicalIndex(key);
            values[index] = causalities[sourceIndex];
        }
        return new SectionCausalitySnapshot(targetRevisions, values);
    }

    public PackedSectionMembership membership() {
        return revisions.membership();
    }

    public SectionRevisionSnapshot revisions() {
        return revisions;
    }

    public int size() {
        return causalities.length;
    }

    public RendererFrameCausality causality(SectionKey key) {
        Objects.requireNonNull(key, "section key");
        int index = membership().canonicalIndex(key);
        return index < 0 ? null : causalities[index];
    }
}

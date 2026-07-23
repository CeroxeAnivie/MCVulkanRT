package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtTakeoverTimeline;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

/** Owns source-preparation and effective immutable extraction-ticket identity. */
final class MinecraftExtractionTargetOwner {
    private final AtomicReference<ExtractionTarget> sourcePreparation =
            new AtomicReference<>(ExtractionTarget.empty());
    private final AtomicReference<ExtractionTarget> effective =
            new AtomicReference<>(ExtractionTarget.empty());

    ExtractionTarget effectiveTarget() {
        return effective.get();
    }

    void reset() {
        sourcePreparation.set(ExtractionTarget.empty());
        effective.set(ExtractionTarget.empty());
    }

    void refreshEffectiveTarget(ExtractionTarget visible) {
        ExtractionTarget checked = Objects.requireNonNull(visible, "visible");
        ExtractionTarget generation = sourcePreparation.get();
        effective.updateAndGet(previous -> stableEffectiveTarget(previous, generation, checked));
    }

    Update replaceSourcePreparation(Set<SectionKey> rendererPreparation, ExtractionTarget visible) {
        Set<SectionKey> requested = Objects.requireNonNull(rendererPreparation, "rendererPreparation");
        ExtractionTarget checkedVisible = Objects.requireNonNull(visible, "visible");
        Set<SectionKey> next = requested.isEmpty() ? checkedVisible.keys() : requested;
        ExtractionTarget previous = sourcePreparation.get();
        if (previous.keys() == next) {
            return Update.unchanged(previous);
        }
        if (previous.keys().equals(next)) {
            sourcePreparation.set(previous.withKeysIdentity(next));
            return Update.unchanged(previous);
        }
        ExtractionTarget replacement = next == checkedVisible.keys()
                ? checkedVisible
                : ExtractionTarget.from(next, previous);
        ExtractionTarget prior = sourcePreparation.getAndSet(replacement);
        refreshEffectiveTarget(checkedVisible);
        return new Update(prior.keys(), replacement.keys(), !prior.keys().equals(replacement.keys()));
    }

    /**
     * Publishes one renderer source-preparation generation and admits only columns whose section
     * membership entered that generation or whose exact source is no longer reusable.
     */
    Update publishSourcePreparation(
            Set<SectionKey> rendererPreparation,
            ExtractionTarget visible,
            Function<Set<SectionKey>, Set<SectionKey>> missingReusableSourceQuery,
            Consumer<Set<ChunkKey>> chunkAdmission
    ) {
        Function<Set<SectionKey>, Set<SectionKey>> checkedMissingQuery = Objects.requireNonNull(
                missingReusableSourceQuery, "missingReusableSourceQuery"
        );
        Consumer<Set<ChunkKey>> checkedAdmission = Objects.requireNonNull(chunkAdmission, "chunkAdmission");
        Update update = replaceSourcePreparation(rendererPreparation, visible);
        if (!update.coverageChanged()) return update;

        Set<ChunkKey> columns = foregroundColumnsRequiringAdmission(
                update.previousKeys(),
                update.nextKeys(),
                checkedMissingQuery.apply(update.nextKeys())
        );
        RtTakeoverTimeline.logEdgeOnce(
                "rtSourcePreparation:" + update.nextKeys().hashCode(),
                "rtSourcePreparationPublished",
                "sections=" + update.nextKeys().size() + ", admissionColumns=" + columns.size()
        );
        checkedAdmission.accept(columns);
        return update;
    }

    static Set<ChunkKey> foregroundColumnsRequiringAdmission(
            Set<SectionKey> previousGeneration,
            Set<SectionKey> nextGeneration,
            Set<SectionKey> missingReusableSources
    ) {
        Objects.requireNonNull(previousGeneration, "previousGeneration");
        Objects.requireNonNull(nextGeneration, "nextGeneration");
        Objects.requireNonNull(missingReusableSources, "missingReusableSources");
        LinkedHashSet<SectionKey> sectionsRequiringAdmission = new LinkedHashSet<>();
        for (SectionKey key : nextGeneration) {
            if (!previousGeneration.contains(key) || missingReusableSources.contains(key)) {
                sectionsRequiringAdmission.add(key);
            }
        }
        return ChunkColumnAdmission.visibleColumns(sectionsRequiringAdmission);
    }

    static ExtractionTarget stableEffectiveTarget(
            ExtractionTarget previous,
            ExtractionTarget generation,
            ExtractionTarget visible
    ) {
        Objects.requireNonNull(previous, "previous");
        Objects.requireNonNull(generation, "generation");
        Objects.requireNonNull(visible, "visible");
        ExtractionTarget next = generation.keys().isEmpty() ? visible : generation;
        return previous.equals(next) ? previous : next;
    }

    record Update(Set<SectionKey> previousKeys, Set<SectionKey> nextKeys, boolean coverageChanged) {
        Update {
            previousKeys = Set.copyOf(Objects.requireNonNull(previousKeys, "previousKeys"));
            nextKeys = Set.copyOf(Objects.requireNonNull(nextKeys, "nextKeys"));
        }

        static Update unchanged(ExtractionTarget target) {
            return new Update(target.keys(), target.keys(), false);
        }
    }
}

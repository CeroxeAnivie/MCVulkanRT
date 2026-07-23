package top.ceroxe.mcvulkanrt.bridge;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtFirstFrontCausalityRecorder;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtSceneCausalityRecorder;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtForegroundAdmissionFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtTakeoverTimeline;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Sole transaction owner for Minecraft raster visibility publication.
 *
 * <p>The exact vanilla node sequence, drawable classification, RT-geometry intersection, immutable
 * extraction target and chunk-column index advance together. No consumer can observe a new raster
 * profile paired with an old source target, and unchanged frames remain allocation-free.</p>
 */
final class MinecraftVisibilityPublicationOwner {
    private static final int DIAGNOSTIC_KEY_LIMIT = 8;

    private final MinecraftVisibilityState visibility;
    private final MinecraftExtractionTargetOwner extractionTargets;
    private final MinecraftVisibleSectionProfileOwner profile = new MinecraftVisibleSectionProfileOwner();
    private final PackedSectionMembership.Builder rayGeometry = PackedSectionMembership.builder(16);
    private final LongOpenHashSet drawableMembership = new LongOpenHashSet(16);
    private final long[] uncompiledDiagnosticNodes = new long[DIAGNOSTIC_KEY_LIMIT];
    private final long[] drawableDiagnosticNodes = new long[DIAGNOSTIC_KEY_LIMIT];
    private final Timing timing = new Timing();

    MinecraftVisibilityPublicationOwner(
            MinecraftVisibilityState visibility,
            MinecraftExtractionTargetOwner extractionTargets
    ) {
        this.visibility = Objects.requireNonNull(visibility, "visibility");
        this.extractionTargets = Objects.requireNonNull(extractionTargets, "extractionTargets");
    }

    String publish(
            Iterable<SectionRenderDispatcher.RenderSection> visibleSections,
            TerrainResidencySnapshot terrainResidency,
            boolean bootstrapPending,
            Consumer<PackedSectionMembership> rendererPublication,
            Runnable sourceTargetRefresh
    ) {
        if (visibleSections == null) return profile.classification();
        Objects.requireNonNull(terrainResidency, "terrainResidency");
        Consumer<PackedSectionMembership> checkedRenderer = Objects.requireNonNull(
                rendererPublication, "rendererPublication"
        );
        Runnable checkedRefresh = Objects.requireNonNull(sourceTargetRefresh, "sourceTargetRefresh");
        long stageStartNanos = System.nanoTime();
        long residentRevision = bootstrapPending ? terrainResidency.revision() : Long.MIN_VALUE;
        if (visibleSections instanceof List<?> sections
                && profile.matches(sections, residentRevision, bootstrapPending)) {
            timing.collectMicros += elapsedMicros(stageStartNanos);
            timing.exactDuplicates++;
            timing.calls++;
            timing.maybeLog();
            return profile.classification();
        }

        PackedSectionMembership residentGeometry = terrainResidency.geometryMembership();
        int expected = visibleSections instanceof List<?> sections ? sections.size() : 16;
        PackedSectionMembership.Builder geometryBuilder = rayGeometry.reset(expected);
        drawableMembership.clear();
        int diagnosticUncompiled = 0;
        int diagnosticDrawable = 0;
        int uncompiled = 0;
        int empty = 0;
        int drawable = 0;
        long[] nodes = new long[expected];
        boolean[] drawableByNode = new boolean[nodes.length];
        int count = 0;
        for (SectionRenderDispatcher.RenderSection section : visibleSections) {
            if (section == null) continue;
            long node = section.getSectionNode();
            if (count == nodes.length) {
                int next = Math.max(16, nodes.length * 2);
                nodes = Arrays.copyOf(nodes, next);
                drawableByNode = Arrays.copyOf(drawableByNode, next);
            }
            if (residentGeometry.containsPacked(node)) geometryBuilder.addPacked(node);
            SectionMesh mesh = section.getSectionMesh();
            boolean ownsDrawable = mesh != CompiledSectionMesh.UNCOMPILED
                    && mesh != CompiledSectionMesh.EMPTY
                    && mesh.hasRenderableLayers();
            if (mesh == CompiledSectionMesh.UNCOMPILED) {
                uncompiled++;
                if (diagnosticUncompiled < DIAGNOSTIC_KEY_LIMIT) {
                    uncompiledDiagnosticNodes[diagnosticUncompiled++] = node;
                }
            } else if (ownsDrawable) {
                drawable++;
                drawableMembership.add(node);
                if (diagnosticDrawable < DIAGNOSTIC_KEY_LIMIT) {
                    drawableDiagnosticNodes[diagnosticDrawable++] = node;
                }
            } else {
                empty++;
            }
            nodes[count] = node;
            drawableByNode[count] = ownsDrawable;
            count++;
        }
        String classification = MinecraftVisibleSectionProfileOwner.classification(
                count, uncompiled, empty, drawable,
                uncompiledDiagnosticNodes, diagnosticUncompiled,
                drawableDiagnosticNodes, diagnosticDrawable
        );
        timing.collectMicros += elapsedMicros(stageStartNanos);
        stageStartNanos = System.nanoTime();
        ExtractionTarget previousTarget = visibility.target();
        PackedSectionMembership nextKeys = geometryBuilder.buildCanonical(previousTarget.membership());
        if (!profile.publish(nodes, drawableByNode, count, residentRevision, bootstrapPending, classification)) {
            timing.exactDuplicates++;
            timing.calls++;
            timing.maybeLog();
            return profile.classification();
        }
        timing.changedPublications++;
        timing.freezeMicros += elapsedMicros(stageStartNanos);

        stageStartNanos = System.nanoTime();
        RtForegroundAdmissionFlightRecorder.observeVisibleAuthority(nextKeys);
        int drawableCount = drawable;
        RtFirstFrontCausalityRecorder.recordVisibleAuthority(
                count,
                nextKeys,
                drawableCount,
                key -> drawableMembership.contains(SectionPos.asLong(key.x(), key.y(), key.z()))
        );
        timing.flightRecorderMicros += elapsedMicros(stageStartNanos);

        stageStartNanos = System.nanoTime();
        ExtractionTarget nextTarget = previousTarget.keys().equals(nextKeys)
                ? previousTarget
                : ExtractionTarget.fromMembership(nextKeys, previousTarget);
        Set<SectionKey> previousKeys = visibility.replaceTarget(nextTarget);
        extractionTargets.refreshEffectiveTarget(visibility.target());
        timing.targetIndexMicros += elapsedMicros(stageStartNanos);

        stageStartNanos = System.nanoTime();
        for (SectionKey key : nextKeys) {
            if (!previousKeys.contains(key)) {
                RtSceneCausalityRecorder.recordSection(
                        RtSceneCausalityRecorder.HOST_VISIBLE, key, -1L, -1L,
                        drawableMembership.contains(SectionPos.asLong(key.x(), key.y(), key.z())) ? 1L : 0L, 0
                );
            }
        }
        for (SectionKey key : previousKeys) {
            if (!nextKeys.contains(key)) {
                RtSceneCausalityRecorder.recordSection(
                        RtSceneCausalityRecorder.MC_HIDDEN, key, -1L, -1L, 0L, 0
                );
            }
        }
        timing.causalityDiffMicros += elapsedMicros(stageStartNanos);

        stageStartNanos = System.nanoTime();
        visibility.publishChunkColumns(nextKeys.chunkColumns());
        timing.chunkColumnsMicros += elapsedMicros(stageStartNanos);
        stageStartNanos = System.nanoTime();
        checkedRenderer.accept(nextKeys);
        timing.publishMicros += elapsedMicros(stageStartNanos);
        stageStartNanos = System.nanoTime();
        checkedRefresh.run();
        timing.refreshTargetMicros += elapsedMicros(stageStartNanos);
        timing.calls++;
        timing.maybeLog();
        return profile.classification();
    }

    String classification() {
        return profile.classification();
    }

    void reset() {
        profile.reset();
        rayGeometry.reset(16);
        drawableMembership.clear();
        timing.reset();
    }

    private static long elapsedMicros(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000L;
    }

    private static final class Timing {
        private long calls;
        private long collectMicros;
        private long freezeMicros;
        private long flightRecorderMicros;
        private long targetIndexMicros;
        private long causalityDiffMicros;
        private long chunkColumnsMicros;
        private long publishMicros;
        private long refreshTargetMicros;
        private long exactDuplicates;
        private long changedPublications;
        private long windowStartNanos;
        private final long[] last = new long[11];

        private void maybeLog() {
            if (!RtTakeoverTimeline.edgeLoggingEnabled()) return;
            long now = System.nanoTime();
            if (windowStartNanos == 0L) {
                windowStartNanos = now;
                remember();
                return;
            }
            if (now - windowStartNanos < 1_000_000_000L) return;
            RtTakeoverTimeline.logSmokeAggregate(
                    "visibleSectionsStages",
                    "windowMs=" + (now - windowStartNanos) / 1_000_000L
                            + ", calls=" + delta(calls, last[0])
                            + ", exactDuplicates=" + delta(exactDuplicates, last[9])
                            + ", changedPublications=" + delta(changedPublications, last[10])
                            + ", micros={collect=" + delta(collectMicros, last[1])
                            + ", freeze=" + delta(freezeMicros, last[2])
                            + ", flightRecorder=" + delta(flightRecorderMicros, last[3])
                            + ", targetIndex=" + delta(targetIndexMicros, last[4])
                            + ", causalityDiff=" + delta(causalityDiffMicros, last[5])
                            + ", chunkColumns=" + delta(chunkColumnsMicros, last[6])
                            + ", publish=" + delta(publishMicros, last[7])
                            + ", refreshTarget=" + delta(refreshTargetMicros, last[8]) + "}"
            );
            windowStartNanos = now;
            remember();
        }

        private void remember() {
            last[0] = calls; last[1] = collectMicros; last[2] = freezeMicros;
            last[3] = flightRecorderMicros; last[4] = targetIndexMicros;
            last[5] = causalityDiffMicros; last[6] = chunkColumnsMicros;
            last[7] = publishMicros; last[8] = refreshTargetMicros;
            last[9] = exactDuplicates; last[10] = changedPublications;
        }

        private void reset() {
            calls = collectMicros = freezeMicros = flightRecorderMicros = targetIndexMicros = 0L;
            causalityDiffMicros = chunkColumnsMicros = publishMicros = refreshTargetMicros = 0L;
            exactDuplicates = changedPublications = windowStartNanos = 0L;
            Arrays.fill(last, 0L);
        }

        private static long delta(long current, long previous) {
            return Math.max(0L, current - previous);
        }
    }
}

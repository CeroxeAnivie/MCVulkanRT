package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Owns the last authoritative raster frustum profile published by Minecraft.
 *
 * <p>The owner never derives visibility from renderer residency. It only
 * compares the exact node sequence and drawable state emitted by
 * {@code LevelRenderer.visibleSections()}, allowing the bridge to suppress an
 * unchanged publication without inventing a second visibility authority.</p>
 */
final class MinecraftVisibleSectionProfileOwner {
    private VisibleSectionPublication lastPublication = VisibleSectionPublication.empty();
    private String lastClassification = emptyClassification();

    void reset() {
        lastPublication = VisibleSectionPublication.empty();
        lastClassification = emptyClassification();
    }

    String classification() {
        return lastClassification;
    }

    boolean matches(List<?> sections, long residentRayCoverageRevision, boolean bootstrapPending) {
        return lastPublication.matches(sections, residentRayCoverageRevision, bootstrapPending);
    }

    boolean publish(
            long[] sectionNodes,
            boolean[] drawableByNode,
            int sectionCount,
            long residentRayCoverageRevision,
            boolean bootstrapPending,
            String classification
    ) {
        VisibleSectionPublication next = new VisibleSectionPublication(
                sectionNodes, drawableByNode, sectionCount, residentRayCoverageRevision, bootstrapPending
        );
        if (next.hasSameProfile(lastPublication)) {
            return false;
        }
        lastPublication = next;
        lastClassification = Objects.requireNonNull(classification, "classification");
        return true;
    }

    static boolean sameSectionProfile(
            long[] previousNodes,
            boolean[] previousDrawable,
            long[] currentNodes,
            boolean[] currentDrawable
    ) {
        Objects.requireNonNull(previousNodes, "previousNodes");
        Objects.requireNonNull(previousDrawable, "previousDrawable");
        Objects.requireNonNull(currentNodes, "currentNodes");
        Objects.requireNonNull(currentDrawable, "currentDrawable");
        if (previousNodes.length != previousDrawable.length || currentNodes.length != currentDrawable.length) {
            throw new IllegalArgumentException("section profile node and drawable counts must match");
        }
        if (previousNodes.length != currentNodes.length) return false;
        for (int index = 0; index < previousNodes.length; index++) {
            if (previousNodes[index] != currentNodes[index] || previousDrawable[index] != currentDrawable[index]) {
                return false;
            }
        }
        return true;
    }

    static boolean sameAuthorityEpoch(
            long previousResidentRevision,
            boolean previousBootstrapPending,
            long currentResidentRevision,
            boolean currentBootstrapPending
    ) {
        return previousResidentRevision == currentResidentRevision
                && previousBootstrapPending == currentBootstrapPending;
    }

    static String classification(
            int visible,
            int uncompiled,
            int empty,
            int drawable,
            long[] uncompiledNodes,
            int uncompiledNodeCount,
            long[] drawableNodes,
            int drawableNodeCount
    ) {
        return "visible=" + visible
                + ", uncompiled=" + uncompiled
                + ", empty=" + empty
                + ", drawable=" + drawable
                + ", uncompiledKeys=" + diagnosticNodes(uncompiledNodes, uncompiledNodeCount, uncompiled)
                + ", drawableKeys=" + diagnosticNodes(drawableNodes, drawableNodeCount, drawable);
    }

    private static String emptyClassification() {
        return "visible=0, uncompiled=0, empty=0, drawable=0, uncompiledKeys=[], drawableKeys=[]";
    }

    private static String diagnosticNodes(long[] nodes, int nodeCount, int totalCount) {
        if (totalCount <= 0 || nodeCount == 0) return "[]";
        StringBuilder value = new StringBuilder("[");
        for (int index = 0; index < nodeCount; index++) {
            if (index != 0) value.append(',');
            value.append(nodes[index]);
        }
        if (nodeCount < totalCount) value.append(",...");
        return value.append(']').toString();
    }

    private record VisibleSectionPublication(
            long[] sectionNodes,
            boolean[] drawableByNode,
            int sectionCount,
            long residentRayCoverageRevision,
            boolean bootstrapPending
    ) {
        private VisibleSectionPublication {
            if (sectionCount < 0 || sectionCount > sectionNodes.length || sectionCount > drawableByNode.length) {
                throw new IllegalArgumentException("section publication profile count is out of bounds");
            }
            sectionNodes = Arrays.copyOf(sectionNodes, sectionCount);
            drawableByNode = Arrays.copyOf(drawableByNode, sectionCount);
        }

        private static VisibleSectionPublication empty() {
            return new VisibleSectionPublication(new long[0], new boolean[0], 0, Long.MIN_VALUE, true);
        }

        private boolean matches(List<?> sections, long residentRevision, boolean bootstrap) {
            if (!sameAuthorityEpoch(residentRayCoverageRevision, bootstrapPending, residentRevision, bootstrap)
                    || sections.size() != sectionCount) return false;
            for (int index = 0; index < sectionCount; index++) {
                Object candidate = sections.get(index);
                if (!(candidate instanceof SectionRenderDispatcher.RenderSection section)
                        || section.getSectionNode() != sectionNodes[index]) return false;
                SectionMesh mesh = section.getSectionMesh();
                boolean drawable = mesh != CompiledSectionMesh.UNCOMPILED
                        && mesh != CompiledSectionMesh.EMPTY && mesh.hasRenderableLayers();
                if (drawable != drawableByNode[index]) return false;
            }
            return true;
        }

        private boolean hasSameProfile(VisibleSectionPublication other) {
            return sameAuthorityEpoch(
                    residentRayCoverageRevision, bootstrapPending,
                    other.residentRayCoverageRevision, other.bootstrapPending
            ) && sameSectionProfile(sectionNodes, drawableByNode, other.sectionNodes, other.drawableByNode);
        }
    }
}

package top.ceroxe.mcvulkanrt.renderer;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.SemanticPackagePublication;

/**
 * Offline, bounded admission gate used before a Minecraft smoke run.
 *
 * <p>This class only reads sealed G2 packages and runs the CPU-side RT and graphics admission
 * checks. It never submits resources or commands. A package is executable when either lane is
 * admissible; a blocker is reported only when both lanes reject the same package.</p>
 */
public final class G3Preflight {
    private static final int MAX_PACKAGES = 4096;

    private G3Preflight() {
    }

    public static Report inspect(Collection<SemanticFramePackage> packages) {
        Objects.requireNonNull(packages, "packages");
        if (packages.size() > MAX_PACKAGES) {
            throw new IllegalArgumentException("preflight package count exceeds bound: " + packages.size());
        }
        ArrayList<Finding> findings = new ArrayList<>();
        for (SemanticFramePackage source : packages) {
            if (source == null) {
                findings.add(new Finding(0L, 0L, "G2", "PACKAGE_INVALID", "package is null"));
                continue;
            }
            if (!source.complete()) {
                String detail = source.firstRejectionReason();
                findings.add(finding(source, "G2", detail));
                continue;
            }
            G3FullDrawPackageAdmission.Admission rt = G3FullDrawPackageAdmission.admit(source);
            G3GraphicsPackageAdmission.Admission graphics = G3GraphicsPackageAdmission.admit(source,
                    G3FullDrawPackageAdmission.DEFAULT_LIMITS,
                    new RendererApiResourceTable(G3FullDrawPackageAdmission.DEFAULT_LIMITS.maxResources()));
            if (!rt.accepted() && !graphics.accepted()) {
                findings.add(finding(source, "RT", rt.rejection()));
                findings.add(finding(source, "GRAPHICS", graphics.rejection()));
            }
        }
        findings.sort(Comparator.comparingLong(Finding::packageId)
                .thenComparingLong(Finding::submitIndex)
                .thenComparing(Finding::lane)
                .thenComparing(Finding::reasonCode)
                .thenComparing(Finding::detail));
        Map<String, Finding> unique = new LinkedHashMap<>();
        for (Finding finding : findings) unique.putIfAbsent(finding.key(), finding);
        return new Report(packages.size(), List.copyOf(unique.values()));
    }

    /** Reads complete publication artifacts without involving the runtime or GPU. */
    public static Report inspectPublications(Collection<Path> publications) throws IOException {
        Objects.requireNonNull(publications, "publications");
        if (publications.size() > MAX_PACKAGES) {
            throw new IllegalArgumentException("preflight publication count exceeds bound: " + publications.size());
        }
        ArrayList<SemanticFramePackage> packages = new ArrayList<>(publications.size());
        ArrayList<Finding> readFailures = new ArrayList<>();
        for (Path path : publications) {
            if (path == null) {
                readFailures.add(new Finding(0L, 0L, "PUBLICATION", "PACKAGE_INVALID", "publication path is null"));
                continue;
            }
            try {
                packages.add(SemanticPackagePublication.readPackage(path));
            } catch (IOException | RuntimeException failure) {
                readFailures.add(new Finding(0L, 0L, "PUBLICATION", "PUBLICATION_INVALID",
                        path.toAbsolutePath() + ": " + String.valueOf(failure.getMessage())));
            }
        }
        Report inspected = inspect(packages);
        if (readFailures.isEmpty()) return inspected;
        ArrayList<Finding> combined = new ArrayList<>(inspected.blockers());
        combined.addAll(readFailures);
        combined.sort(Comparator.comparingLong(Finding::packageId).thenComparing(Finding::lane)
                .thenComparing(Finding::reasonCode).thenComparing(Finding::detail));
        return new Report(publications.size(), List.copyOf(combined));
    }

    private static Finding finding(SemanticFramePackage source, String lane, String detail) {
        String safeDetail = detail == null || detail.isBlank() ? "unspecified admission rejection" : detail;
        return new Finding(source.packageId(), source.submitIndex(), lane, classify(safeDetail), safeDetail);
    }

    private static String classify(String detail) {
        String text = detail.toLowerCase(Locale.ROOT);
        if (text.contains("uniform") || text.contains("ownership") || text.contains("descriptor")) {
            return "UNIFORM_OWNERSHIP_UNPROVEN";
        }
        if (text.contains("attachment") || text.contains("content") || text.contains("resolve")
                || text.contains("present")) {
            return "ATTACHMENT_CONTENT_UNPROVEN";
        }
        if (text.contains("varying") || text.contains("shader") || text.contains("linkage")) {
            return "USER_VARYING_LINKAGE_UNPROVEN";
        }
        if (text.contains("vertex") || text.contains("position") || text.contains("format")
                || text.contains("attribute")) {
            return "VERTEX_FORMAT_ABI_UNPROVEN";
        }
        return "GENERAL_ADMISSION_BLOCKER";
    }

    public record Finding(long packageId, long submitIndex, String lane, String reasonCode, String detail) {
        public Finding {
            if (packageId < 0L || submitIndex < 0L || lane == null || lane.isBlank()
                    || reasonCode == null || reasonCode.isBlank() || detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("invalid preflight finding");
            }
        }

        private String key() {
            return packageId + "|" + submitIndex + "|" + lane + "|" + reasonCode + "|" + detail;
        }

        @Override
        public String toString() {
            return "package=" + packageId + " submit=" + submitIndex + " lane=" + lane
                    + " code=" + reasonCode + " detail=" + detail;
        }
    }

    public record Report(int packageCount, List<Finding> blockers) {
        public Report {
            if (packageCount < 0 || blockers == null) throw new IllegalArgumentException("invalid preflight report");
            blockers = List.copyOf(blockers);
        }

        public boolean clear() {
            return blockers.isEmpty();
        }

        public String format() {
            if (clear()) return "G3_PREFLIGHT_CLEAR packages=" + packageCount + " blockers=0";
            StringBuilder result = new StringBuilder("G3_PREFLIGHT_BLOCKED packages=")
                    .append(packageCount).append(" blockers=").append(blockers.size());
            for (Finding finding : blockers) result.append(" | ").append(finding);
            return result.toString();
        }
    }
}

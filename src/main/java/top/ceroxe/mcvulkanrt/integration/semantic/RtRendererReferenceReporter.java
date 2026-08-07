package top.ceroxe.mcvulkanrt.integration.semantic;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.rt.renderer.spi.RayTracingBackendProvider;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.Set;

/** G0 runtime proof for the packaged build identity and published renderer API/SPI boundary. */
public final class RtRendererReferenceReporter {
    public static final String RUNTIME_MARKER = "MCVulkanRT G0 reference audit installed:";

    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G0");
    private static final String BUILD_METADATA = "/mcvulkanrt-build.properties";

    private RtRendererReferenceReporter() {
    }

    public static void reportInstalled() {
        AuditSnapshot snapshot = auditProduction();
        LOGGER.info(
                "{} verdict={}, build=version:{}/revision:{}/epochMillis:{}, "
                        + "apiVersion={}, apiProbe={}, capabilities=known:{}/supported:{}/unsupported:{}/unknown:{}/supportedMask:0x{}/unsupportedMask:0x{}, "
                        + "providerSpi=discovered:{}/apiMajorCompatible:{}/duplicateIds:{}/invalidDescriptors:{}/fingerprint:{}, "
                        + "providerBoundary=PUBLIC_API_SPI_ONLY, failure={}",
                RUNTIME_MARKER, snapshot.passed() ? "PASS" : "FAIL",
                snapshot.modVersion(), snapshot.revision(), snapshot.epochMillis(),
                snapshot.matrix().apiVersion(), snapshot.matrix().probeStatus(),
                snapshot.knownCapabilities(), snapshot.supportedCapabilities(),
                snapshot.blockedCapabilities(), snapshot.unknownCapabilities(),
                Long.toUnsignedString(snapshot.matrix().supportedMask(), 16),
                Long.toUnsignedString(snapshot.matrix().unsupportedMask(), 16),
                snapshot.discoveredProviders(), snapshot.apiMajorCompatibleProviders(),
                snapshot.duplicateProviderIds(), snapshot.invalidProviderDescriptors(),
                Long.toUnsignedString(snapshot.providerFingerprint(), 16), snapshot.failure());
        if (!snapshot.passed()) {
            throw new IllegalStateException("G0 reference audit failed: " + snapshot.failure());
        }
    }

    static AuditSnapshot auditProduction() {
        Properties metadata = new Properties();
        try (InputStream stream = RtRendererReferenceReporter.class.getResourceAsStream(BUILD_METADATA)) {
            if (stream == null) {
                return audit(metadata, RtRendererPublicApiProbe.probeProduction(),
                        ProviderInventory.unavailable(), Failure.METADATA_MISSING);
            }
            metadata.load(stream);
        } catch (IOException | SecurityException failure) {
            return audit(metadata, RtRendererPublicApiProbe.probeProduction(),
                    ProviderInventory.unavailable(), Failure.METADATA_UNREADABLE);
        }
        return audit(metadata, RtRendererPublicApiProbe.probeProduction(), discoverProviders(), Failure.NONE);
    }

    static AuditSnapshot audit(
            Properties metadata,
            RtRendererCapabilityMatrix matrix,
            ProviderInventory providers,
            Failure initialFailure
    ) {
        String modVersion = property(metadata, "version");
        String revision = property(metadata, "revision");
        String epochMillis = property(metadata, "epochMillis");
        String metadataApiVersion = property(metadata, "rendererApiVersion");
        int known = RtRendererCapability.values().length;
        int supported = Long.bitCount(matrix.supportedMask());
        int blocked = Long.bitCount(matrix.unsupportedMask());
        int unknown = matrix.unknownCount();

        Failure failure = initialFailure;
        if (failure == Failure.NONE && (!present(modVersion) || !present(revision)
                || "unknown".equals(revision) || !positiveLong(epochMillis)
                || !present(metadataApiVersion))) {
            failure = Failure.BUILD_IDENTITY_INVALID;
        }
        if (failure == Failure.NONE
                && !metadataApiVersion.equals(RtRendererCapabilityMatrix.AUDITED_API_VERSION)) {
            failure = Failure.API_VERSION_MISMATCH;
        }
        if (failure == Failure.NONE
                && matrix.probeStatus() != RtRendererCapabilityMatrix.ProbeStatus.PASSED) {
            failure = Failure.API_PROBE_FAILED;
        }
        if (failure == Failure.NONE && !metadataApiVersion.equals(matrix.apiVersion())) {
            failure = Failure.API_VERSION_MISMATCH;
        }
        if (failure == Failure.NONE && (unknown != 0 || supported < 0 || blocked < 0
                || supported + blocked != known)) {
            failure = Failure.CAPABILITY_ACCOUNTING_INVALID;
        }
        if (failure == Failure.NONE && providers.discoveryFailed()) {
            failure = Failure.PROVIDER_DISCOVERY_FAILED;
        }
        if (failure == Failure.NONE && (providers.discovered() == 0
                || providers.apiMajorCompatible() == 0)) {
            failure = Failure.PROVIDER_MISSING;
        }
        if (failure == Failure.NONE && (providers.duplicateIds() != 0
                || providers.invalidDescriptors() != 0)) {
            failure = Failure.PROVIDER_DESCRIPTOR_INVALID;
        }
        return new AuditSnapshot(
                modVersion, revision, epochMillis, matrix, known, supported, blocked, unknown,
                providers.discovered(), providers.apiMajorCompatible(), providers.duplicateIds(),
                providers.invalidDescriptors(), providers.fingerprint(), failure);
    }

    private static ProviderInventory discoverProviders() {
        List<ProviderDescriptor> descriptors = new ArrayList<>();
        try {
            ServiceLoader.load(
                    RayTracingBackendProvider.class,
                    RtRendererReferenceReporter.class.getClassLoader()
            ).forEach(provider -> {
                RayTracingBackendProvider.Descriptor descriptor = provider.descriptor();
                descriptors.add(descriptor == null
                        ? ProviderDescriptor.invalid()
                        : new ProviderDescriptor(
                        descriptor.id(), descriptor.priority(), descriptor.apiMajor(), descriptor.apiMinor()));
            });
        } catch (RuntimeException | LinkageError | ServiceConfigurationError failure) {
            return ProviderInventory.unavailable();
        }

        descriptors.sort(Comparator
                .comparingInt(ProviderDescriptor::priority).reversed()
                .thenComparing(ProviderDescriptor::id, Comparator.nullsLast(String::compareTo)));
        Set<String> ids = new HashSet<>();
        int compatible = 0;
        int duplicateIds = 0;
        int invalid = 0;
        long fingerprint = 0xcbf29ce484222325L;
        for (ProviderDescriptor descriptor : descriptors) {
            if (!descriptor.valid()) {
                invalid++;
                continue;
            }
            if (!ids.add(descriptor.id())) duplicateIds++;
            if (descriptor.apiMajor() == RayTracingBackendProvider.API_MAJOR) compatible++;
            fingerprint = mix(fingerprint, descriptor.id().hashCode());
            fingerprint = mix(fingerprint, descriptor.priority());
            fingerprint = mix(fingerprint, descriptor.apiMajor());
            fingerprint = mix(fingerprint, descriptor.apiMinor());
        }
        return new ProviderInventory(
                descriptors.size(), compatible, duplicateIds, invalid, fingerprint, false);
    }

    private static String property(Properties metadata, String key) {
        String value = metadata.getProperty(key);
        return value == null ? "missing" : value.trim();
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank() && !"missing".equals(value);
    }

    private static boolean positiveLong(String value) {
        try {
            return Long.parseLong(value) > 0L;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private static long mix(long current, long value) {
        return (current ^ value) * 0x100000001b3L;
    }

    enum Failure {
        NONE,
        METADATA_MISSING,
        METADATA_UNREADABLE,
        BUILD_IDENTITY_INVALID,
        API_VERSION_MISMATCH,
        API_PROBE_FAILED,
        CAPABILITY_ACCOUNTING_INVALID,
        PROVIDER_DISCOVERY_FAILED,
        PROVIDER_MISSING,
        PROVIDER_DESCRIPTOR_INVALID
    }

    record AuditSnapshot(
            String modVersion,
            String revision,
            String epochMillis,
            RtRendererCapabilityMatrix matrix,
            int knownCapabilities,
            int supportedCapabilities,
            int blockedCapabilities,
            int unknownCapabilities,
            int discoveredProviders,
            int apiMajorCompatibleProviders,
            int duplicateProviderIds,
            int invalidProviderDescriptors,
            long providerFingerprint,
            Failure failure
    ) {
        boolean passed() {
            return failure == Failure.NONE;
        }
    }

    record ProviderInventory(
            int discovered,
            int apiMajorCompatible,
            int duplicateIds,
            int invalidDescriptors,
            long fingerprint,
            boolean discoveryFailed
    ) {
        static ProviderInventory unavailable() {
            return new ProviderInventory(0, 0, 0, 0, 0L, true);
        }
    }

    private record ProviderDescriptor(String id, int priority, int apiMajor, int apiMinor) {
        static ProviderDescriptor invalid() {
            return new ProviderDescriptor(null, 0, 0, 0);
        }

        boolean valid() {
            return id != null && !id.isBlank() && priority >= 0 && apiMajor >= 0 && apiMinor >= 0;
        }
    }
}

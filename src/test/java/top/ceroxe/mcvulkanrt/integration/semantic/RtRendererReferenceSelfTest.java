package top.ceroxe.mcvulkanrt.integration.semantic;

import top.ceroxe.mcvulkanrt.RtClientRuntimeProfile;

import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

/** G0 build-metadata, public API/SPI, and fail-closed capability audit. */
public final class RtRendererReferenceSelfTest {
    private RtRendererReferenceSelfTest() {
    }

    public static void main(String[] args) {
        runtimeProfilesAreFailClosedAndIsolated();
        RtSemanticContractSelfTestCases.publishedMatrixAndPublicProbeAreExact();
        RtRendererReferenceReporter.AuditSnapshot production =
                RtRendererReferenceReporter.auditProduction();
        check(production.passed(), "production G0 reference audit failed: " + production.failure());
        check(production.unknownCapabilities() == 0
                        && production.supportedCapabilities() + production.blockedCapabilities()
                        == production.knownCapabilities(),
                "production capability inventory is not closed");
        check(production.discoveredProviders() >= production.apiMajorCompatibleProviders()
                        && production.apiMajorCompatibleProviders() > 0,
                "published runtime has no API-major-compatible Provider");

        Properties missing = new Properties();
        RtRendererReferenceReporter.AuditSnapshot missingIdentity =
                RtRendererReferenceReporter.audit(
                        missing,
                        RtRendererCapabilityMatrix.audited052(),
                        productionProviders(production),
                        RtRendererReferenceReporter.Failure.NONE);
        check(missingIdentity.failure()
                        == RtRendererReferenceReporter.Failure.BUILD_IDENTITY_INVALID,
                "missing build identity did not fail closed");

        Properties mismatch = validMetadata();
        mismatch.setProperty("rendererApiVersion", "0.5.1");
        RtRendererReferenceReporter.AuditSnapshot versionMismatch =
                RtRendererReferenceReporter.audit(
                        mismatch,
                        RtRendererCapabilityMatrix.audited052(),
                        productionProviders(production),
                        RtRendererReferenceReporter.Failure.NONE);
        check(versionMismatch.failure()
                        == RtRendererReferenceReporter.Failure.API_VERSION_MISMATCH,
                "metadata/API version mismatch did not fail closed");

        RtRendererReferenceReporter.AuditSnapshot noProvider =
                RtRendererReferenceReporter.audit(
                        validMetadata(),
                        RtRendererCapabilityMatrix.audited052(),
                        new RtRendererReferenceReporter.ProviderInventory(0, 0, 0, 0, 0L, false),
                        RtRendererReferenceReporter.Failure.NONE);
        check(noProvider.failure() == RtRendererReferenceReporter.Failure.PROVIDER_MISSING,
                "missing public SPI Provider did not fail closed");

        System.out.printf(
                "G0_HOST_PASS apiVersion=%s apiProbe=%s capabilities=%d/%d/%d/unknown:%d "
                        + "providers=%d/compatible:%d/duplicates:%d/invalid:%d fingerprint=%s%n",
                production.matrix().apiVersion(), production.matrix().probeStatus(),
                production.knownCapabilities(), production.supportedCapabilities(),
                production.blockedCapabilities(), production.unknownCapabilities(),
                production.discoveredProviders(), production.apiMajorCompatibleProviders(),
                production.duplicateProviderIds(), production.invalidProviderDescriptors(),
                Long.toUnsignedString(production.providerFingerprint(), 16));
    }

    private static void runtimeProfilesAreFailClosedAndIsolated() {
        String property = RtClientRuntimeProfile.SMOKE_GATE_STAGE_PROPERTY;
        String previous = System.getProperty(property);
        try {
            System.clearProperty(property);
            check(RtClientRuntimeProfile.current() == RtClientRuntimeProfile.PRODUCTION,
                    "an absent smoke stage did not preserve production startup");

            System.setProperty(property, "g0");
            check(RtClientRuntimeProfile.current() == RtClientRuntimeProfile.G0_REFERENCE_ONLY,
                    "the explicit G0 stage did not select the isolated runtime");
            check(!RtClientRuntimeProfile.current().installsDownstreamOwners(),
                    "the G0 profile allowed downstream Mixin/runtime owners");

            AtomicInteger referenceAudits = new AtomicInteger();
            AtomicInteger downstreamStarts = new AtomicInteger();
            RtClientRuntimeProfile.G0_REFERENCE_ONLY.initialize(
                    referenceAudits::incrementAndGet,
                    downstreamStarts::incrementAndGet);
            check(referenceAudits.get() == 1 && downstreamStarts.get() == 0,
                    "G0 initialized a downstream runtime owner");

            RtClientRuntimeProfile.PRODUCTION.initialize(
                    referenceAudits::incrementAndGet,
                    downstreamStarts::incrementAndGet);
            check(referenceAudits.get() == 2 && downstreamStarts.get() == 1,
                    "production startup did not retain the complete initialization path");
            check(RtClientRuntimeProfile.PRODUCTION.installsDownstreamOwners(),
                    "the production profile disabled downstream Mixin/runtime owners");

            for (String invalid : new String[]{"", "G0", "g1", "production"}) {
                System.setProperty(property, invalid);
                try {
                    RtClientRuntimeProfile.current();
                    throw new AssertionError("invalid smoke stage was accepted: " + invalid);
                } catch (IllegalArgumentException expected) {
                    // Explicit unknown stages must stop before any downstream owner is opened.
                }
            }
        } finally {
            if (previous == null) System.clearProperty(property);
            else System.setProperty(property, previous);
        }
    }

    private static Properties validMetadata() {
        Properties properties = new Properties();
        properties.setProperty("version", "test");
        properties.setProperty("revision", "0123456789ab");
        properties.setProperty("epochMillis", "1");
        properties.setProperty("rendererApiVersion", "0.5.2");
        return properties;
    }

    private static RtRendererReferenceReporter.ProviderInventory productionProviders(
            RtRendererReferenceReporter.AuditSnapshot snapshot
    ) {
        return new RtRendererReferenceReporter.ProviderInventory(
                snapshot.discoveredProviders(), snapshot.apiMajorCompatibleProviders(),
                snapshot.duplicateProviderIds(), snapshot.invalidProviderDescriptors(),
                snapshot.providerFingerprint(), false);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

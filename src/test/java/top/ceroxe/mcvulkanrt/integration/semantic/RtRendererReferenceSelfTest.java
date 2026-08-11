package top.ceroxe.mcvulkanrt.integration.semantic;

import java.util.Properties;
import top.ceroxe.mcvulkanrt.RtClientRuntimeProfile;

/** G0 build metadata, public API/SPI, and capture-first profile isolation audit. */
public final class RtRendererReferenceSelfTest {
    private RtRendererReferenceSelfTest() { }

    public static void main(String[] args) {
        RtSemanticContractSelfTestCases.publishedMatrixAndPublicProbeAreExact();
        RtRendererReferenceReporter.AuditSnapshot production =
                RtRendererReferenceReporter.auditProduction();
        check(production.passed(), "production G0 reference audit failed: " + production.failure());
        check(production.unknownCapabilities() == 0
                        && production.supportedCapabilities() + production.blockedCapabilities()
                        == production.knownCapabilities(), "capability inventory is not closed");
        check(production.discoveredProviders() >= production.apiMajorCompatibleProviders()
                        && production.apiMajorCompatibleProviders() > 0,
                "published runtime has no API-major-compatible Provider");
        Properties missing = new Properties();
        check(RtRendererReferenceReporter.audit(missing, RtRendererCapabilityMatrix.audited102(),
                productionProviders(production), RtRendererReferenceReporter.Failure.NONE).failure()
                == RtRendererReferenceReporter.Failure.BUILD_IDENTITY_INVALID,
                "missing build identity did not fail closed");
        Properties mismatch = validMetadata();
        mismatch.setProperty("rendererApiVersion", "1.0.1");
        check(RtRendererReferenceReporter.audit(mismatch, RtRendererCapabilityMatrix.audited102(),
                productionProviders(production), RtRendererReferenceReporter.Failure.NONE).failure()
                == RtRendererReferenceReporter.Failure.API_VERSION_MISMATCH,
                "API version mismatch did not fail closed");
        check(RtRendererReferenceReporter.audit(validMetadata(), RtRendererCapabilityMatrix.audited102(),
                new RtRendererReferenceReporter.ProviderInventory(0, 0, 0, 0, 0L, false),
                RtRendererReferenceReporter.Failure.NONE).failure()
                == RtRendererReferenceReporter.Failure.PROVIDER_MISSING,
                "missing Provider did not fail closed");
        profileContract();
        System.out.printf("G0_HOST_PASS apiVersion=%s capabilities=%d/%d/%d/unknown:%d "
                        + "providers=%d/compatible:%d/duplicates:%d/invalid:%d fingerprint=%s%n",
                production.matrix().apiVersion(), production.knownCapabilities(),
                production.supportedCapabilities(), production.blockedCapabilities(),
                production.unknownCapabilities(), production.discoveredProviders(),
                production.apiMajorCompatibleProviders(), production.duplicateProviderIds(),
                production.invalidProviderDescriptors(),
                Long.toUnsignedString(production.providerFingerprint(), 16));
    }

    private static void profileContract() {
        String property = RtClientRuntimeProfile.SMOKE_GATE_STAGE_PROPERTY;
        String previous = System.getProperty(property);
        try {
            System.clearProperty(property);
            check(RtClientRuntimeProfile.current() == RtClientRuntimeProfile.G6_WORLD_COMPOSITION,
                    "absent stage did not select complete runtime");
            for (String stage : new String[]{"g0", "g1", "g2", "g3", "g4"}) {
                System.setProperty(property, stage);
                check(RtClientRuntimeProfile.current() == RtClientRuntimeProfile.CAPTURE_ONLY,
                        stage + " revived a retired owner profile");
            }
            System.setProperty(property, "g5");
            check(RtClientRuntimeProfile.current() == RtClientRuntimeProfile.G5_PROVIDER_ONLY,
                    "g5 did not select Provider-only profile");
            System.setProperty(property, "g6");
            check(RtClientRuntimeProfile.current() == RtClientRuntimeProfile.G6_WORLD_COMPOSITION,
                    "g6 did not select world composition profile");
            for (String invalid : new String[]{"", "G0", "production", "g7"}) {
                System.setProperty(property, invalid);
                try {
                    RtClientRuntimeProfile.current();
                    throw new AssertionError("invalid stage was accepted: " + invalid);
                } catch (IllegalArgumentException expected) { }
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
        properties.setProperty("rendererApiVersion", "1.0.2");
        return properties;
    }

    private static RtRendererReferenceReporter.ProviderInventory productionProviders(
            RtRendererReferenceReporter.AuditSnapshot snapshot) {
        return new RtRendererReferenceReporter.ProviderInventory(snapshot.discoveredProviders(),
                snapshot.apiMajorCompatibleProviders(), snapshot.duplicateProviderIds(),
                snapshot.invalidProviderDescriptors(), snapshot.providerFingerprint(), false);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

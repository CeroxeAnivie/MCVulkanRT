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
            check(!RtClientRuntimeProfile.current().installsAuthorityHooks(),
                    "the G0 profile allowed Minecraft Mixins");

            AtomicInteger referenceAudits = new AtomicInteger();
            AtomicInteger lifecycleStarts = new AtomicInteger();
            AtomicInteger authorityStarts = new AtomicInteger();
            AtomicInteger registryStarts = new AtomicInteger();
            AtomicInteger contentDependencyStarts = new AtomicInteger();
            AtomicInteger snapshotStarts = new AtomicInteger();
            AtomicInteger semanticStarts = new AtomicInteger();
            AtomicInteger downstreamStarts = new AtomicInteger();
            RtClientRuntimeProfile.G0_REFERENCE_ONLY.initialize(
                    referenceAudits::incrementAndGet,
                    lifecycleStarts::incrementAndGet,
                    authorityStarts::incrementAndGet,
                    registryStarts::incrementAndGet,
                    contentDependencyStarts::incrementAndGet,
                    snapshotStarts::incrementAndGet,
                    semanticStarts::incrementAndGet,
                    downstreamStarts::incrementAndGet);
            check(referenceAudits.get() == 1 && lifecycleStarts.get() == 0
                            && authorityStarts.get() == 0 && registryStarts.get() == 0
                            && contentDependencyStarts.get() == 0
                            && snapshotStarts.get() == 0
                            && semanticStarts.get() == 0
                            && downstreamStarts.get() == 0,
                    "G0 initialized a downstream runtime owner");

            System.setProperty(property, "g1");
            check(RtClientRuntimeProfile.current() == RtClientRuntimeProfile.G1_LIFECYCLE_ONLY,
                    "the explicit G1 stage did not select the lifecycle-only runtime");
            check(!RtClientRuntimeProfile.current().installsAuthorityHooks(),
                    "the G1 profile allowed G2+ Minecraft Mixins");
            RtClientRuntimeProfile.G1_LIFECYCLE_ONLY.initialize(
                    referenceAudits::incrementAndGet,
                    lifecycleStarts::incrementAndGet,
                    authorityStarts::incrementAndGet,
                    registryStarts::incrementAndGet,
                    contentDependencyStarts::incrementAndGet,
                    snapshotStarts::incrementAndGet,
                    semanticStarts::incrementAndGet,
                    downstreamStarts::incrementAndGet);
            check(referenceAudits.get() == 2 && lifecycleStarts.get() == 1
                            && authorityStarts.get() == 0 && registryStarts.get() == 0
                            && contentDependencyStarts.get() == 0
                            && snapshotStarts.get() == 0
                            && semanticStarts.get() == 0
                            && downstreamStarts.get() == 0,
                    "G1 did not isolate the lifecycle owner from production downstream owners");

            System.setProperty(property, "g2");
            check(RtClientRuntimeProfile.current() == RtClientRuntimeProfile.G2_AUTHORITY_ONLY,
                    "the explicit G2 stage did not select the authority-only runtime");
            check(RtClientRuntimeProfile.current().installsAuthorityHooks()
                            && !RtClientRuntimeProfile.current().installsProductionHooks(),
                    "the G2 profile did not isolate raw authority hooks from production hooks");
            RtClientRuntimeProfile.G2_AUTHORITY_ONLY.initialize(
                    referenceAudits::incrementAndGet,
                    lifecycleStarts::incrementAndGet,
                    authorityStarts::incrementAndGet,
                    registryStarts::incrementAndGet,
                    contentDependencyStarts::incrementAndGet,
                    snapshotStarts::incrementAndGet,
                    semanticStarts::incrementAndGet,
                    downstreamStarts::incrementAndGet);
            check(referenceAudits.get() == 3 && lifecycleStarts.get() == 1
                            && authorityStarts.get() == 1 && registryStarts.get() == 0
                            && contentDependencyStarts.get() == 0
                            && snapshotStarts.get() == 0
                            && semanticStarts.get() == 0
                            && downstreamStarts.get() == 0,
                    "G2 did not isolate authority observers from G3+ owners");

            System.setProperty(property, "g3");
            check(RtClientRuntimeProfile.current() == RtClientRuntimeProfile.G3_REGISTRY_ONLY,
                    "the explicit G3 stage did not select the registry-only runtime");
            check(RtClientRuntimeProfile.current().installsAuthorityHooks()
                            && !RtClientRuntimeProfile.current().installsProductionHooks(),
                    "the G3 profile did not retain authority hooks without production hooks");
            RtClientRuntimeProfile.G3_REGISTRY_ONLY.initialize(
                    referenceAudits::incrementAndGet,
                    lifecycleStarts::incrementAndGet,
                    authorityStarts::incrementAndGet,
                    registryStarts::incrementAndGet,
                    contentDependencyStarts::incrementAndGet,
                    snapshotStarts::incrementAndGet,
                    semanticStarts::incrementAndGet,
                    downstreamStarts::incrementAndGet);
            check(referenceAudits.get() == 4 && lifecycleStarts.get() == 1
                            && authorityStarts.get() == 1 && registryStarts.get() == 1
                            && contentDependencyStarts.get() == 0
                            && snapshotStarts.get() == 0
                            && semanticStarts.get() == 0
                            && downstreamStarts.get() == 0,
                    "G3 did not isolate registry ownership from G4+ owners");

            System.setProperty(property, "g4");
            check(RtClientRuntimeProfile.current() == RtClientRuntimeProfile.G4_CONTENT_DEPENDENCY_ONLY,
                    "the explicit G4 stage did not select the content-dependency runtime");
            RtClientRuntimeProfile.G4_CONTENT_DEPENDENCY_ONLY.initialize(
                    referenceAudits::incrementAndGet,
                    lifecycleStarts::incrementAndGet,
                    authorityStarts::incrementAndGet,
                    registryStarts::incrementAndGet,
                    contentDependencyStarts::incrementAndGet,
                    snapshotStarts::incrementAndGet,
                    semanticStarts::incrementAndGet,
                    downstreamStarts::incrementAndGet);
            check(referenceAudits.get() == 5 && lifecycleStarts.get() == 1
                            && authorityStarts.get() == 1 && registryStarts.get() == 1
                            && contentDependencyStarts.get() == 1 && snapshotStarts.get() == 0
                            && semanticStarts.get() == 0
                            && downstreamStarts.get() == 0,
                    "G4 did not isolate content ownership from G5+ owners");

            System.setProperty(property, "g5");
            check(RtClientRuntimeProfile.current() == RtClientRuntimeProfile.G5_SNAPSHOT_ONLY,
                    "the explicit G5 stage did not select the snapshot-only runtime");
            RtClientRuntimeProfile.G5_SNAPSHOT_ONLY.initialize(
                    referenceAudits::incrementAndGet,
                    lifecycleStarts::incrementAndGet,
                    authorityStarts::incrementAndGet,
                    registryStarts::incrementAndGet,
                    contentDependencyStarts::incrementAndGet,
                    snapshotStarts::incrementAndGet,
                    semanticStarts::incrementAndGet,
                    downstreamStarts::incrementAndGet);
            check(referenceAudits.get() == 6 && lifecycleStarts.get() == 1
                            && authorityStarts.get() == 1 && registryStarts.get() == 1
                            && contentDependencyStarts.get() == 1 && snapshotStarts.get() == 1
                            && semanticStarts.get() == 0
                            && downstreamStarts.get() == 0,
                    "G5 did not isolate snapshot ownership from G6+ owners");

            System.setProperty(property, "g6");
            check(RtClientRuntimeProfile.current() == RtClientRuntimeProfile.G6_SEMANTIC_ONLY,
                    "the explicit G6 stage did not select the semantic-only runtime");
            RtClientRuntimeProfile.G6_SEMANTIC_ONLY.initialize(
                    referenceAudits::incrementAndGet,
                    lifecycleStarts::incrementAndGet,
                    authorityStarts::incrementAndGet,
                    registryStarts::incrementAndGet,
                    contentDependencyStarts::incrementAndGet,
                    snapshotStarts::incrementAndGet,
                    semanticStarts::incrementAndGet,
                    downstreamStarts::incrementAndGet);
            check(referenceAudits.get() == 7 && lifecycleStarts.get() == 1
                            && authorityStarts.get() == 1 && registryStarts.get() == 1
                            && contentDependencyStarts.get() == 1 && snapshotStarts.get() == 1
                            && semanticStarts.get() == 1 && downstreamStarts.get() == 0,
                    "G6 did not isolate semantic classification from G7+ owners");

            RtClientRuntimeProfile.PRODUCTION.initialize(
                    referenceAudits::incrementAndGet,
                    lifecycleStarts::incrementAndGet,
                    authorityStarts::incrementAndGet,
                    registryStarts::incrementAndGet,
                    contentDependencyStarts::incrementAndGet,
                    snapshotStarts::incrementAndGet,
                    semanticStarts::incrementAndGet,
                    downstreamStarts::incrementAndGet);
            check(referenceAudits.get() == 8 && lifecycleStarts.get() == 1
                            && authorityStarts.get() == 1 && registryStarts.get() == 1
                            && contentDependencyStarts.get() == 1
                            && snapshotStarts.get() == 1
                            && semanticStarts.get() == 1
                            && downstreamStarts.get() == 1,
                    "production startup did not retain the complete initialization path");
            check(RtClientRuntimeProfile.PRODUCTION.installsAuthorityHooks()
                            && RtClientRuntimeProfile.PRODUCTION.installsProductionHooks(),
                    "the production profile disabled Minecraft Mixins");

            for (String invalid : new String[]{"", "G0", "G1", "G2", "production"}) {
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

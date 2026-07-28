package top.ceroxe.mcvulkanrt.integration.semantic;

import java.util.Objects;

/** Immutable G0 capability evidence consumed by G6. */
public record RtRendererCapabilityMatrix(
        String apiVersion,
        long capabilityMask,
        ProbeStatus probeStatus
) {
    public static final String AUDITED_API_VERSION = "0.3.1";
    private static final long AUDITED_031_CAPABILITIES = RtRendererCapability.mask(
            RtRendererCapability.TEXTURE_ASSET,
            RtRendererCapability.MATERIAL_ASSET,
            RtRendererCapability.MATERIAL_BLEND_MODES,
            RtRendererCapability.MATERIAL_EMISSIVE,
            RtRendererCapability.MATERIAL_TRANSMISSION_IOR,
            RtRendererCapability.MESH_GEOMETRY,
            RtRendererCapability.MESH_VERTEX_ATTRIBUTES,
            RtRendererCapability.MESH_TRIANGLE_MATERIALS,
            RtRendererCapability.SCENE_INSTANCE,
            RtRendererCapability.INSTANCE_PACKED_LIGHT,
            RtRendererCapability.SCENE_LIGHT,
            RtRendererCapability.FRAME_LIGHTMAP,
            RtRendererCapability.FRAME_FOG,
            RtRendererCapability.FRAME_ENVIRONMENT,
            RtRendererCapability.CAMERA_MEDIUM,
            RtRendererCapability.MESH_ATTRIBUTE_PATCH_WITHOUT_BLAS,
            RtRendererCapability.DELTA_REFERENCE_VALIDATION,
            RtRendererCapability.DELTA_ACCELERATION_ACTIVE_MAP
    );

    public RtRendererCapabilityMatrix {
        Objects.requireNonNull(apiVersion, "apiVersion");
        Objects.requireNonNull(probeStatus, "probeStatus");
        if ((capabilityMask & ~RtRendererCapability.knownMask()) != 0L) {
            throw new IllegalArgumentException("capability mask contains unknown bits");
        }
        if (probeStatus != ProbeStatus.PASSED && capabilityMask != 0L) {
            throw new IllegalArgumentException("an unverified API baseline cannot expose capabilities");
        }
    }

    public static RtRendererCapabilityMatrix audited031() {
        return new RtRendererCapabilityMatrix(
                AUDITED_API_VERSION,
                AUDITED_031_CAPABILITIES,
                ProbeStatus.PASSED
        );
    }

    static RtRendererCapabilityMatrix unavailable(String version, ProbeStatus status) {
        if (status == ProbeStatus.PASSED) {
            throw new IllegalArgumentException("unavailable matrix cannot be PASSED");
        }
        return new RtRendererCapabilityMatrix(version == null ? "missing" : version, 0L, status);
    }

    public boolean supports(RtRendererCapability capability) {
        Objects.requireNonNull(capability, "capability");
        return (capabilityMask & capability.bit()) != 0L;
    }

    /** Test/audit hook for conservative capability-loss fault injection. */
    public RtRendererCapabilityMatrix without(RtRendererCapability capability) {
        Objects.requireNonNull(capability, "capability");
        return new RtRendererCapabilityMatrix(apiVersion, capabilityMask & ~capability.bit(), probeStatus);
    }

    public enum ProbeStatus {
        PASSED,
        METADATA_MISSING,
        BASELINE_MISMATCH,
        LINKAGE_FAILURE,
        CONTRACT_FAILURE
    }
}

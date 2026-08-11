package top.ceroxe.mcvulkanrt.integration.semantic;

import java.util.Objects;

/** Immutable G0 capability evidence consumed by G6. */
public record RtRendererCapabilityMatrix(
        String apiVersion,
        long supportedMask,
        long unsupportedMask,
        ProbeStatus probeStatus
) {
    public static final String AUDITED_API_VERSION = "1.0.2";
    private static final long AUDITED_102_CAPABILITIES = RtRendererCapability.mask(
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
            RtRendererCapability.FRAME_PRIMITIVE_BATCH,
            RtRendererCapability.INSTANCE_RENDER_STATE,
            RtRendererCapability.SURFACE_OVERLAY_DEPTH,
            RtRendererCapability.SURFACE_OVERLAY_MULTIPLY,
            RtRendererCapability.INSTANCE_DIRECTIONAL_DIFFUSE_LIGHTING,
            RtRendererCapability.INSTANCE_DOMINANT_AXIS_LIGHTING,
            RtRendererCapability.VULKAN_FRAME_INTEROP_EXTENSION,
            RtRendererCapability.TRANSIENT_BATCH
    );
    private static final long AUDITED_102_UNSUPPORTED = RtRendererCapability.mask(
            RtRendererCapability.TEXTURE_SUBRESOURCE_PATCH,
            RtRendererCapability.SPRITE_ANIMATION_INDIRECTION,
            RtRendererCapability.INSTANCE_CUSTOM_PAYLOAD,
            RtRendererCapability.SKINNING_BUFFER
    );

    public RtRendererCapabilityMatrix {
        Objects.requireNonNull(apiVersion, "apiVersion");
        Objects.requireNonNull(probeStatus, "probeStatus");
        long knownMask = RtRendererCapability.knownMask();
        if (((supportedMask | unsupportedMask) & ~knownMask) != 0L) {
            throw new IllegalArgumentException("capability classification contains unknown bits");
        }
        if ((supportedMask & unsupportedMask) != 0L) {
            throw new IllegalArgumentException("capability cannot be both supported and unsupported");
        }
        if (probeStatus != ProbeStatus.PASSED && (supportedMask != 0L || unsupportedMask != 0L)) {
            throw new IllegalArgumentException("an unverified API baseline cannot classify capabilities");
        }
    }

    public static RtRendererCapabilityMatrix audited102() {
        return new RtRendererCapabilityMatrix(
                AUDITED_API_VERSION,
                AUDITED_102_CAPABILITIES,
                AUDITED_102_UNSUPPORTED,
                ProbeStatus.PASSED
        );
    }

    /** Legacy call-site alias while the inactive pre-capture route is removed. */
    @Deprecated(forRemoval = true)
    public static RtRendererCapabilityMatrix audited052() {
        return audited102();
    }

    static RtRendererCapabilityMatrix unavailable(String version, ProbeStatus status) {
        if (status == ProbeStatus.PASSED) {
            throw new IllegalArgumentException("unavailable matrix cannot be PASSED");
        }
        return new RtRendererCapabilityMatrix(version == null ? "missing" : version, 0L, 0L, status);
    }

    public boolean supports(RtRendererCapability capability) {
        Objects.requireNonNull(capability, "capability");
        return (supportedMask & capability.bit()) != 0L;
    }

    public CapabilityState state(RtRendererCapability capability) {
        Objects.requireNonNull(capability, "capability");
        if ((supportedMask & capability.bit()) != 0L) return CapabilityState.SUPPORTED;
        if ((unsupportedMask & capability.bit()) != 0L) return CapabilityState.UNSUPPORTED;
        return CapabilityState.UNKNOWN;
    }

    public long unknownMask() {
        return RtRendererCapability.knownMask() & ~(supportedMask | unsupportedMask);
    }

    public int unknownCount() {
        return Long.bitCount(unknownMask());
    }

    /** Compatibility name for diagnostics that historically exposed the supported bit set. */
    public long capabilityMask() {
        return supportedMask;
    }

    /** Test/audit hook for conservative capability-loss fault injection. */
    public RtRendererCapabilityMatrix without(RtRendererCapability capability) {
        Objects.requireNonNull(capability, "capability");
        return new RtRendererCapabilityMatrix(
                apiVersion,
                supportedMask & ~capability.bit(),
                unsupportedMask | capability.bit(),
                probeStatus);
    }

    /** Test/audit hook proving that unclassified public capability evidence fails closed. */
    RtRendererCapabilityMatrix withUnknown(RtRendererCapability capability) {
        Objects.requireNonNull(capability, "capability");
        return new RtRendererCapabilityMatrix(
                apiVersion,
                supportedMask & ~capability.bit(),
                unsupportedMask & ~capability.bit(),
                probeStatus);
    }

    public enum CapabilityState { SUPPORTED, UNSUPPORTED, UNKNOWN }

    public enum ProbeStatus {
        PASSED,
        METADATA_MISSING,
        BASELINE_MISMATCH,
        LINKAGE_FAILURE,
        CONTRACT_FAILURE
    }
}

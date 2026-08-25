package top.ceroxe.mcvulkanrt.renderer;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.Locale;
import top.ceroxe.rt.renderer.api.BindingKey;
import top.ceroxe.rt.renderer.api.FrameOutputFormat;
import top.ceroxe.rt.renderer.api.RendererPreset;

/**
 * Explicit property-backed host adapter for the real shader-pack/provider boundary.
 *
 * <p>This class is intentionally strict. It only supplies wiring and bounded configuration; it
 * never manufactures SPIR-V, geometry, transforms, materials, or fixed bindings. A missing
 * property leaves the runtime dormant instead of turning a partial pack into a visible frame.</p>
 */
public final class RendererApiConfiguredRuntimeProvider implements RendererApiRuntimeProvider {
    private final RendererApiRtRuntimeProvider delegate;

    public RendererApiConfiguredRuntimeProvider() {
        String manifest = required("mcvulkanrt.renderer.shaderPackManifest");
        String transformName = required("mcvulkanrt.renderer.transform.uniform");
        RendererApiRtCapturedResolvers.TransformSpec transform = new RendererApiRtCapturedResolvers.TransformSpec(
                transformName,
                nonNegativeLong("mcvulkanrt.renderer.transform.offset", 0L),
                enumValue(RendererApiRtCapturedResolvers.MatrixEncoding.class,
                        "mcvulkanrt.renderer.transform.encoding", RendererApiRtCapturedResolvers.MatrixEncoding.COLUMN_MAJOR_4X4),
                enumValue(RendererApiRtCapturedResolvers.ByteOrderMode.class,
                        "mcvulkanrt.renderer.transform.byteOrder", RendererApiRtCapturedResolvers.ByteOrderMode.LITTLE_ENDIAN),
                integer("mcvulkanrt.renderer.transform.visibilityMask", 0xff, 0, 0xff),
                integer("mcvulkanrt.renderer.transform.sbtOffset", 0, 0, Integer.MAX_VALUE),
                bool("mcvulkanrt.renderer.transform.forceOpaque", false),
                bool("mcvulkanrt.renderer.transform.forceNoOpaque", false));

        String frameBinding = required("mcvulkanrt.renderer.frameData.binding");
        RendererApiRtCapturedResolvers.FrameDataSpec frameData = new RendererApiRtCapturedResolvers.FrameDataSpec(
                parseBinding(frameBinding, "mcvulkanrt.renderer.frameData.binding"),
                nonNegativeLong("mcvulkanrt.renderer.frameData.resourceBaseId", Long.MAX_VALUE - 1_000_000L),
                integer("mcvulkanrt.renderer.frameData.byteSize",
                        RendererApiRtFramePayloads.CAMERA_STATE_V3_BYTES, 1, 1 << 20),
                frameEncoder(required("mcvulkanrt.renderer.frameData.encoding")));
        RendererApiRtCapturedResolvers.GeometryDataSpec geometryData =
                new RendererApiRtCapturedResolvers.GeometryDataSpec(
                        parseBinding(required("mcvulkanrt.renderer.geometry.metadata.binding"),
                                "mcvulkanrt.renderer.geometry.metadata.binding"),
                        nonNegativeLong("mcvulkanrt.renderer.geometry.metadata.resourceBaseId",
                                Long.MAX_VALUE - 4_000_000L),
                        integer("mcvulkanrt.renderer.geometry.metadata.maximumRecords", 131_072, 1, 1 << 18));
        RendererApiRtCapturedResolvers.FrameSpec frame = new RendererApiRtCapturedResolvers.FrameSpec(
                nonNegativeLong("mcvulkanrt.renderer.outputResourceBaseId", Long.MAX_VALUE - 2_000_000L),
                integer("mcvulkanrt.renderer.outputRingSize", 3, 2, 8),
                enumValue(FrameOutputFormat.class, "mcvulkanrt.renderer.outputFormat", FrameOutputFormat.SDR_RGBA8),
                Map.of(), () -> true, Optional.of(frameData), Optional.of(geometryData));
        RendererPreset preset = enumValue(RendererPreset.class, "mcvulkanrt.renderer.preset",
                RendererPreset.MANAGED_GPU_PRESENTATION);
        try {
            delegate = RendererApiRtRuntimeProvider.fromManifest(Path.of(manifest), preset, transform, frame,
                    new RendererApiOpenGlFrameConsumer(), integer("mcvulkanrt.renderer.maximumResources", 262_144,
                            1, Integer.MAX_VALUE), integer("mcvulkanrt.renderer.maximumBlasEntries", 131_072,
                            1, Integer.MAX_VALUE), nonNegativeLong("mcvulkanrt.renderer.tlasResourceId",
                            Long.MAX_VALUE - 3_000_000L));
        } catch (IOException | RuntimeException failure) {
            throw new IllegalStateException("configured RT shader-pack provider could not be created", failure);
        }
    }

    @Override
    public RuntimePlan create() {
        return delegate.create();
    }

    private static RendererApiRtCapturedResolvers.FrameDataEncoder frameEncoder(String value) {
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if (!"CAMERA_STATE_V3".equals(normalized)) {
            throw new IllegalArgumentException("unsupported RT frame-data encoding: " + value);
        }
        return RendererApiRtFramePayloads::cameraStateV3;
    }

    private static BindingKey parseBinding(String value, String property) {
        String[] parts = value.trim().split(":", -1);
        if (parts.length != 2) throw new IllegalArgumentException(property + " must be group:binding");
        return new BindingKey(integerValue(parts[0], property), integerValue(parts[1], property));
    }

    private static String required(String property) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("missing required property: " + property);
        return value;
    }

    private static long nonNegativeLong(String property, long fallback) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) return fallback;
        long parsed = Long.parseLong(value);
        if (parsed < 0L) throw new IllegalArgumentException(property + " must be non-negative");
        return parsed;
    }

    private static int integer(String property, int fallback, int minimum, int maximum) {
        String value = System.getProperty(property);
        int parsed = value == null || value.isBlank() ? fallback : Integer.parseInt(value);
        if (parsed < minimum || parsed > maximum) throw new IllegalArgumentException(property + " is outside its bound");
        return parsed;
    }

    private static int integerValue(String value, String property) {
        int parsed = Integer.parseInt(value);
        if (parsed < 0) throw new IllegalArgumentException(property + " contains a negative binding");
        return parsed;
    }

    private static boolean bool(String property, boolean fallback) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) return fallback;
        if (!"true".equalsIgnoreCase(value) && !"false".equalsIgnoreCase(value)) {
            throw new IllegalArgumentException(property + " must be true or false");
        }
        return Boolean.parseBoolean(value);
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, String property, E fallback) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) return fallback;
        return Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT));
    }
}

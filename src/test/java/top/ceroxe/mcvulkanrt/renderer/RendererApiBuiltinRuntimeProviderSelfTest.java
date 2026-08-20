package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import top.ceroxe.rt.renderer.api.BufferUsage;

/** Reverse construction check for the bundled RT shader ABI. */
public final class RendererApiBuiltinRuntimeProviderSelfTest {
    private RendererApiBuiltinRuntimeProviderSelfTest() {
    }

    public static void main(String[] args) {
        verifyCloudFaceRecordAbi();
        verifyGeneratedGeometryCopyContract();
        RendererApiBuiltinRuntimeProvider provider = new RendererApiBuiltinRuntimeProvider();
        if (provider.create() == null) throw new AssertionError("built-in provider did not create a runtime plan");
        System.out.println("RendererApiBuiltinRuntimeProviderSelfTest passed");
    }

    /**
     * Verifies the consumer-facing contract, not merely provider construction: generated vertices
     * are uploaded into their ring and then copied byte-for-byte into the stable geometry arena.
     * Both transfer directions must therefore remain declared on the generated resource.
     */
    private static void verifyGeneratedGeometryCopyContract() {
        if (!RendererApiBuiltinGeneratedGeometry.GENERATED_VERTEX_USAGES.contains(BufferUsage.COPY_DESTINATION)) {
            throw new AssertionError("generated geometry ring cannot receive generated vertex bytes");
        }
        if (!RendererApiBuiltinGeneratedGeometry.GENERATED_VERTEX_USAGES.contains(BufferUsage.COPY_SOURCE)) {
            throw new AssertionError("generated geometry ring cannot feed the stable geometry arena");
        }
    }

    private static void verifyCloudFaceRecordAbi() {
        ByteBuffer bytes = ByteBuffer.wrap(new byte[] {(byte)-7, (byte)9, (byte)(5 | 16 | 64 | 128)});
        RendererApiBuiltinGeneratedGeometry.FaceRecord record =
                RendererApiBuiltinGeneratedGeometry.decodeFace(bytes);
        if (record.cellX() != -7 || record.cellZ() != 9 || record.flags() != 213 || bytes.remaining() != 0) {
            throw new AssertionError("CloudFaces three-byte R8 record was decoded incorrectly");
        }
    }
}

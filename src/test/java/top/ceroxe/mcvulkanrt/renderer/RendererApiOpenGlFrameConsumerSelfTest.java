package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.rt.renderer.api.interop.ExternalHandleState;
import top.ceroxe.rt.renderer.api.interop.ExternalHandleTransport;
import top.ceroxe.rt.renderer.api.interop.ExternalMemoryHandleType;

/** Verifies negotiated external-memory contracts by value, without opening a native GL context. */
public final class RendererApiOpenGlFrameConsumerSelfTest {
    private RendererApiOpenGlFrameConsumerSelfTest() {
    }

    public static void main(String[] args) {
        ExternalMemoryHandleType equivalent = new ExternalMemoryHandleType(
                ExternalHandleTransport.WINDOWS_HANDLE, "vulkan", "opaque-win32-memory-0x2");
        if (!RendererApiOpenGlFrameConsumer.matchesMemoryContract(equivalent, ExternalHandleState.EXPORTED)) {
            throw new AssertionError("equivalent value-object handle was rejected");
        }
        if (RendererApiOpenGlFrameConsumer.matchesMemoryContract(equivalent, ExternalHandleState.IMPORTED)) {
            throw new AssertionError("imported handle was accepted as an exported handle");
        }
        ExternalMemoryHandleType wrongType = new ExternalMemoryHandleType(
                ExternalHandleTransport.WINDOWS_HANDLE, "vulkan", "opaque-win32-memory-wrong");
        if (RendererApiOpenGlFrameConsumer.matchesMemoryContract(wrongType, ExternalHandleState.EXPORTED)) {
            throw new AssertionError("different handle contract was accepted");
        }
        System.out.println("OPENGL_EXTERNAL_MEMORY_CONTRACT_OK valueEquality=true");
    }
}

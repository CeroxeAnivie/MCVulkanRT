package top.ceroxe.mcvulkanrt.integration.presentation;

import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.windows.Kernel32;
import org.lwjgl.system.windows.WinBase;

import java.nio.IntBuffer;

/** Minimal owner-side Win32 handle operations for public Vulkan interop handles. */
final class RtWin32Handle {
    private static final long CLOSE_HANDLE = Kernel32.getLibrary().getFunctionAddress("CloseHandle");
    private static final long GET_HANDLE_INFORMATION =
            Kernel32.getLibrary().getFunctionAddress("GetHandleInformation");

    private RtWin32Handle() {
    }

    static boolean valid(long handle) {
        if (handle == 0L || GET_HANDLE_INFORMATION == 0L) return false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer flags = stack.mallocInt(1);
            return JNI.invokePPI(handle, MemoryUtil.memAddress(flags), GET_HANDLE_INFORMATION) != 0;
        }
    }

    static void close(long handle, String owner) {
        if (handle == 0L) return;
        if (CLOSE_HANDLE == 0L || JNI.invokePI(handle, CLOSE_HANDLE) == 0) {
            throw new IllegalStateException(
                    "CloseHandle failed for " + owner + ", error=" + WinBase.GetLastError()
            );
        }
    }
}

package top.ceroxe.mcvulkanrt.renderer.presentation.interop;

import top.ceroxe.mcvulkanrt.renderer.rt.device.interop.VulkanWin32ExternalSemaphoreProbe;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import org.lwjgl.opengl.EXTSemaphore;
import org.lwjgl.opengl.EXTSemaphoreWin32;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;

import java.util.Objects;

/**
 * Validates importing a Vulkan-exported semaphore into Minecraft's OpenGL context.
 *
 * <p>The production bridge must not sample a shared RT image until GL has waited
 * on a semaphore signaled by Vulkan. This probe intentionally stops at import:
 * it proves object compatibility without introducing cross-API waits into the
 * visible frame while the bridge is still guarded.</p>
 */
public final class OpenGlVulkanExternalSemaphoreProbe {
    private OpenGlVulkanExternalSemaphoreProbe() {
    }

    public static RtCore.OpenGlExternalSemaphoreInteropProbe importExternalSemaphore(
            VulkanWin32ExternalSemaphoreProbe.ExportedSemaphore semaphore
    ) {
        Objects.requireNonNull(semaphore, "semaphore");
        if (GL.getCapabilities() == null) {
            return failure("glCapabilitiesUnavailable", semaphore, false, false, false, 0);
        }
        if (!GL.getCapabilities().GL_EXT_semaphore || !GL.getCapabilities().GL_EXT_semaphore_win32) {
            return failure("requiredOpenGlExternalSemaphoreExtensionsUnavailable", semaphore, false, false, false, 0);
        }

        int glSemaphore = 0;
        boolean semaphoreCreated = false;
        boolean semaphoreImported = false;
        try {
            drainGlErrors();

            glSemaphore = EXTSemaphore.glGenSemaphoresEXT();
            semaphoreCreated = glSemaphore != 0;
            if (!semaphoreCreated) {
                return failure("glGenSemaphoresEXTReturnedZero", semaphore, false, false, false, GL11C.glGetError());
            }

            EXTSemaphoreWin32.glImportSemaphoreWin32HandleEXT(
                    glSemaphore,
                    EXTSemaphoreWin32.GL_HANDLE_TYPE_OPAQUE_WIN32_EXT,
                    semaphore.win32Handle()
            );
            int importError = GL11C.glGetError();
            semaphoreImported = importError == GL11C.GL_NO_ERROR;
            boolean handleClosed = semaphore.closeWin32Handle();
            if (!semaphoreImported || !handleClosed) {
                return failure(
                        semaphoreImported ? "importedSemaphoreHandleCloseFailed" : "glImportSemaphoreWin32HandleEXTFailed",
                        semaphore,
                        semaphoreCreated,
                        semaphoreImported,
                        handleClosed,
                        importError
                );
            }

            return RtCore.OpenGlExternalSemaphoreInteropProbe.success(semaphore.handleType());
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            return failure(
                    ex.getClass().getSimpleName() + ": " + Objects.toString(ex.getMessage(), ""),
                    semaphore,
                    semaphoreCreated,
                    semaphoreImported,
                    semaphore.handleClosed(),
                    GL11C.glGetError()
            );
        } finally {
            if (glSemaphore != 0) {
                EXTSemaphore.glDeleteSemaphoresEXT(glSemaphore);
            }
        }
    }

    private static RtCore.OpenGlExternalSemaphoreInteropProbe failure(
            String reason,
            VulkanWin32ExternalSemaphoreProbe.ExportedSemaphore semaphore,
            boolean semaphoreCreated,
            boolean semaphoreImported,
            boolean win32HandleClosed,
            int glError
    ) {
        return RtCore.OpenGlExternalSemaphoreInteropProbe.failed(
                reason,
                semaphore.handleType(),
                semaphoreCreated,
                semaphoreImported,
                win32HandleClosed,
                glError
        );
    }

    private static void drainGlErrors() {
        for (int guard = 0; guard < 16 && GL11C.glGetError() != GL11C.GL_NO_ERROR; guard++) {
            // Drain stale context errors so this probe reports only its own calls.
        }
    }
}

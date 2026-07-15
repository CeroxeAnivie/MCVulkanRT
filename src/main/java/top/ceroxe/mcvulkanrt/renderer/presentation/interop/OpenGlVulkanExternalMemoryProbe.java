package top.ceroxe.mcvulkanrt.renderer.presentation.interop;

import top.ceroxe.mcvulkanrt.renderer.rt.device.interop.VulkanWin32ExternalMemoryProbe;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import org.lwjgl.opengl.EXTMemoryObject;
import org.lwjgl.opengl.EXTMemoryObjectWin32;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL45C;

import java.util.Objects;

/**
 * Validates the OpenGL half of the future zero-copy RT presentation path.
 *
 * <p>This probe must run on Minecraft's render thread while the OpenGL context
 * is current. It imports a throw-away Vulkan external-memory handle into a GL
 * memory object, binds that memory to a throw-away texture, then destroys the GL
 * objects and closes the Win32 NT handle. It deliberately does not sample or
 * present the texture yet; synchronization and visible presentation are the next
 * layer after import/storage ownership is proven.</p>
 */
public final class OpenGlVulkanExternalMemoryProbe {
    private OpenGlVulkanExternalMemoryProbe() {
    }

    public static RtCore.OpenGlExternalMemoryInteropProbe importExternalImage(
            VulkanWin32ExternalMemoryProbe.ExportedImage image
    ) {
        Objects.requireNonNull(image, "image");
        if (GL.getCapabilities() == null) {
            return failure("glCapabilitiesUnavailable", image, false, false, false, false, false, 0);
        }
        if (!GL.getCapabilities().GL_EXT_memory_object || !GL.getCapabilities().GL_EXT_memory_object_win32) {
            return failure("requiredOpenGlExternalMemoryExtensionsUnavailable", image, false, false, false, false, false, 0);
        }

        int memoryObject = 0;
        int texture = 0;
        boolean memoryObjectCreated = false;
        boolean memoryImported = false;
        boolean textureCreated = false;
        boolean textureStorageCreated = false;
        try {
            drainGlErrors();

            memoryObject = EXTMemoryObject.glCreateMemoryObjectsEXT();
            memoryObjectCreated = memoryObject != 0;
            if (!memoryObjectCreated) {
                return failure("glCreateMemoryObjectsEXTReturnedZero", image, false, false, false, false, false, GL11C.glGetError());
            }
            EXTMemoryObject.glMemoryObjectParameteriEXT(
                    memoryObject,
                    EXTMemoryObject.GL_DEDICATED_MEMORY_OBJECT_EXT,
                    image.dedicatedAllocation() ? GL11C.GL_TRUE : GL11C.GL_FALSE
            );
            EXTMemoryObjectWin32.glImportMemoryWin32HandleEXT(
                    memoryObject,
                    image.allocationSize(),
                    EXTMemoryObjectWin32.GL_HANDLE_TYPE_OPAQUE_WIN32_EXT,
                    image.win32Handle()
            );
            int importError = GL11C.glGetError();
            memoryImported = importError == GL11C.GL_NO_ERROR;
            boolean handleClosed = image.closeWin32Handle();
            if (!memoryImported || !handleClosed) {
                return failure(
                        memoryImported ? "importedHandleCloseFailed" : "glImportMemoryWin32HandleEXTFailed",
                        image,
                        memoryObjectCreated,
                        memoryImported,
                        handleClosed,
                        false,
                        false,
                        importError
                );
            }

            texture = GL45C.glCreateTextures(GL11C.GL_TEXTURE_2D);
            textureCreated = texture != 0;
            if (!textureCreated) {
                return failure("glCreateTexturesReturnedZero", image, true, true, true, false, false, GL11C.glGetError());
            }
            GL45C.glTextureParameteri(texture, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
            GL45C.glTextureParameteri(texture, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
            EXTMemoryObject.glTextureStorageMem2DEXT(
                    texture,
                    1,
                    image.glInternalFormat(),
                    image.width(),
                    image.height(),
                    memoryObject,
                    0L
            );
            int storageError = GL11C.glGetError();
            textureStorageCreated = storageError == GL11C.GL_NO_ERROR;
            if (!textureStorageCreated) {
                return failure(
                        "glTextureStorageMem2DEXTFailed",
                        image,
                        true,
                        true,
                        true,
                        true,
                        false,
                        storageError
                );
            }

            return RtCore.OpenGlExternalMemoryInteropProbe.success(
                    image.width(),
                    image.height(),
                    image.vulkanFormat(),
                    image.glInternalFormat(),
                    image.allocationSize(),
                    image.memoryTypeIndex(),
                    image.dedicatedAllocation()
            );
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            return failure(
                    ex.getClass().getSimpleName() + ": " + Objects.toString(ex.getMessage(), ""),
                    image,
                    memoryObjectCreated,
                    memoryImported,
                    image.handleClosed(),
                    textureCreated,
                    textureStorageCreated,
                    GL11C.glGetError()
            );
        } finally {
            if (texture != 0) {
                GL11C.glDeleteTextures(texture);
            }
            if (memoryObject != 0) {
                EXTMemoryObject.glDeleteMemoryObjectsEXT(memoryObject);
            }
        }
    }

    private static RtCore.OpenGlExternalMemoryInteropProbe failure(
            String reason,
            VulkanWin32ExternalMemoryProbe.ExportedImage image,
            boolean memoryObjectCreated,
            boolean memoryImported,
            boolean win32HandleClosed,
            boolean textureCreated,
            boolean textureStorageCreated,
            int glError
    ) {
        return RtCore.OpenGlExternalMemoryInteropProbe.failed(
                reason,
                image.width(),
                image.height(),
                image.vulkanFormat(),
                image.glInternalFormat(),
                image.allocationSize(),
                image.memoryTypeIndex(),
                image.dedicatedAllocation(),
                memoryObjectCreated,
                memoryImported,
                win32HandleClosed,
                textureCreated,
                textureStorageCreated,
                glError
        );
    }

    private static void drainGlErrors() {
        for (int guard = 0; guard < 16 && GL11C.glGetError() != GL11C.GL_NO_ERROR; guard++) {
            // Drain stale context errors so this probe reports only its own calls.
        }
    }
}

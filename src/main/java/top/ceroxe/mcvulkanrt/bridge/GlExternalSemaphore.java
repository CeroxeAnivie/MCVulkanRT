package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.util.Arrays;
import org.lwjgl.PointerBuffer;
import org.lwjgl.opengl.EXTMemoryObject;
import org.lwjgl.opengl.EXTSemaphore;
import org.lwjgl.opengl.EXTSemaphoreWin32;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.windows.Kernel32;
import org.lwjgl.vulkan.*;

/** Creates one shared synchronization primitive, without another renderer or GPU queue loop. */
final class GlExternalSemaphore {
    private GlExternalSemaphore() {}

    static byte[] deviceUuid() {
        try (var stack = MemoryStack.stackPush()) {
            if (org.lwjgl.opengl.GL11.glGetInteger(EXTMemoryObject.GL_NUM_DEVICE_UUIDS_EXT) != 1)
                throw new IllegalStateException("External GL context must identify exactly one GPU");
            ByteBuffer uuid = stack.malloc(16);
            EXTMemoryObject.glGetUnsignedBytei_vEXT(EXTMemoryObject.GL_DEVICE_UUID_EXT, 0, uuid);
            byte[] result = new byte[16]; uuid.get(result); return result;
        }
    }

    static int create(byte[] glUuid) {
        VkInstance instance = null;
        VkDevice device = null;
        long semaphore = 0, handle = 0;
        int imported = 0;
        try (var stack = MemoryStack.stackPush()) {
            var app = VkApplicationInfo.calloc(stack).sType$Default().apiVersion(VK11.VK_API_VERSION_1_1);
            var info = VkInstanceCreateInfo.calloc(stack).sType$Default().pApplicationInfo(app);
            PointerBuffer pointer = stack.mallocPointer(1);
            check(VK10.vkCreateInstance(info, null, pointer), "create interop instance");
            instance = new VkInstance(pointer.get(0), info);
            var count = stack.mallocInt(1);
            check(VK10.vkEnumeratePhysicalDevices(instance, count, null), "count interop devices");
            var devices = stack.mallocPointer(count.get(0));
            check(VK10.vkEnumeratePhysicalDevices(instance, count, devices), "enumerate interop devices");
            VkPhysicalDevice selected = null;
            for (int i = 0; i < devices.remaining(); i++) {
                var physical = new VkPhysicalDevice(devices.get(i), instance);
                var id = VkPhysicalDeviceIDProperties.calloc(stack).sType$Default();
                var properties = VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(id);
                VK11.vkGetPhysicalDeviceProperties2(physical, properties);
                byte[] uuid = new byte[16]; id.deviceUUID().get(uuid);
                if (Arrays.equals(uuid, glUuid)) { selected = physical; break; }
            }
            if (selected == null) throw new IllegalStateException("GL/Vulkan device UUID mismatch");
            VK10.vkGetPhysicalDeviceQueueFamilyProperties(selected, count, null);
            var families = VkQueueFamilyProperties.calloc(count.get(0), stack);
            VK10.vkGetPhysicalDeviceQueueFamilyProperties(selected, count, families);
            int family = -1;
            for (int i = 0; i < count.get(0); i++) if (families.get(i).queueCount() > 0) { family = i; break; }
            if (family < 0) throw new IllegalStateException("No interop device queue family");
            var queues = VkDeviceQueueCreateInfo.calloc(1, stack);
            queues.get(0).sType$Default().queueFamilyIndex(family).pQueuePriorities(stack.floats(1f));
            var deviceInfo = VkDeviceCreateInfo.calloc(stack).sType$Default().pQueueCreateInfos(queues)
                    .ppEnabledExtensionNames(stack.pointers(stack.UTF8(KHRExternalSemaphoreWin32.VK_KHR_EXTERNAL_SEMAPHORE_WIN32_EXTENSION_NAME)));
            check(VK10.vkCreateDevice(selected, deviceInfo, null, pointer), "create interop semaphore device");
            device = new VkDevice(pointer.get(0), selected, deviceInfo);
            var export = VkExportSemaphoreCreateInfo.calloc(stack).sType$Default()
                    .handleTypes(VK11.VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT);
            var semaphoreInfo = VkSemaphoreCreateInfo.calloc(stack).sType$Default().pNext(export);
            var value = stack.mallocLong(1);
            check(VK10.vkCreateSemaphore(device, semaphoreInfo, null, value), "create interop semaphore");
            semaphore = value.get(0);
            var handleInfo = VkSemaphoreGetWin32HandleInfoKHR.calloc(stack).sType$Default().semaphore(semaphore)
                    .handleType(VK11.VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT);
            check(KHRExternalSemaphoreWin32.vkGetSemaphoreWin32HandleKHR(device, handleInfo, pointer), "export interop semaphore");
            handle = pointer.get(0);
            imported = EXTSemaphore.glGenSemaphoresEXT();
            EXTSemaphoreWin32.glImportSemaphoreWin32HandleEXT(imported, EXTSemaphoreWin32.GL_HANDLE_TYPE_OPAQUE_WIN32_EXT, handle);
            GpuFrameCopy.checkGl("import external semaphore");
            // GL retains the external payload; Vulkan objects and the NT handle can now retire.
            int result = imported; imported = 0; return result;
        } finally {
            if (imported != 0) EXTSemaphore.glDeleteSemaphoresEXT(imported);
            if (handle != 0 && org.lwjgl.system.JNI.invokePI(handle,
                    Kernel32.getLibrary().getFunctionAddress("CloseHandle")) == 0)
                throw new IllegalStateException("CloseHandle(semaphore) failed");
            if (device != null) {
                if (semaphore != 0) VK10.vkDestroySemaphore(device, semaphore, null);
                VK10.vkDestroyDevice(device, null);
            }
            if (instance != null) VK10.vkDestroyInstance(instance, null);
        }
    }

    private static void check(int code, String operation) {
        if (code != VK10.VK_SUCCESS) throw new IllegalStateException(operation + ": VkResult=" + code);
    }
}

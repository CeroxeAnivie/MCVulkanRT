package top.ceroxe.mcvulkanrt.diagnostics;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.EXTDebugUtils;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCallbackDataEXT;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCallbackEXT;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCreateInfoEXT;
import org.lwjgl.vulkan.VkDebugUtilsObjectNameInfoEXT;
import org.lwjgl.vulkan.VkExtensionProperties;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkLayerProperties;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Optional Vulkan validation callback that persists structured JSONL diagnostics.
 *
 * <p>The callback never performs file I/O. Validation messages are copied into a
 * bounded queue and a single writer thread owns the file, so enabling diagnostics
 * cannot make a validation callback wait on disk or on another renderer thread.</p>
 */
public final class VulkanValidationFileLogger implements AutoCloseable {
    public static final String ENABLED_PROPERTY = "mcvulkanrt.validation.enabled";
    public static final String LOG_PATH_PROPERTY = "mcvulkanrt.validation.logPath";
    private static final String VALIDATION_LAYER = "VK_LAYER_KHRONOS_validation";
    private static final int QUEUE_CAPACITY = 2048;
    private static final int MAX_MESSAGE_CHARS = 64 * 1024;
    private static final int MAX_OBJECTS_PER_MESSAGE = 64;
    private static final DateTimeFormatter FILE_TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss.SSS")
            .withZone(ZoneOffset.UTC);

    private final ArrayBlockingQueue<String> messages = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final AtomicLong droppedMessages = new AtomicLong();
    private final BufferedWriter writer;
    private final Path logPath;
    private final Thread writerThread;
    private final VkDebugUtilsMessengerCallbackEXT callback;
    private volatile boolean closed;
    private long messengerHandle;

    private VulkanValidationFileLogger(Path logPath) throws IOException {
        this.logPath = logPath;
        Path parent = logPath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        this.writer = Files.newBufferedWriter(
                logPath,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.APPEND
        );
        writer.write("{\"event\":\"opened\",\"time\":\""
                + jsonEscape(Instant.now().toString())
                + "\",\"path\":\""
                + jsonEscape(logPath.toString())
                + "\"}\n");
        writer.flush();
        this.callback = new VkDebugUtilsMessengerCallbackEXT() {
            @Override
            public int invoke(int messageSeverity, int messageType, long callbackDataAddress, long userData) {
                return enqueue(messageSeverity, messageType, callbackDataAddress);
            }
        };
        this.writerThread = new Thread(this::drainMessages, "mcvulkanrt-vulkan-validation-writer");
        this.writerThread.setDaemon(true);
        this.writerThread.start();
    }

    /**
     * Opens the logger only when explicitly requested. A missing layer or
     * extension is reported as a hard setup error instead of silently disabling
     * a requested validation run.
     */
    public static VulkanValidationFileLogger openIfEnabled() {
        if (!Boolean.getBoolean(ENABLED_PROPERTY)) {
            return null;
        }
        requireAvailable(VALIDATION_LAYER, EXTDebugUtils.VK_EXT_DEBUG_UTILS_EXTENSION_NAME);
        try {
            return new VulkanValidationFileLogger(resolveLogPath());
        } catch (IOException ex) {
            throw new IllegalStateException("unable to open Vulkan validation log", ex);
        }
    }

    /**
     * Adds the validation layer, debug-utils extension and creation callback to
     * the caller's instance create info. All native structures are stack-owned
     * and are valid for the enclosing vkCreateInstance call.
     */
    public void configureInstanceCreateInfo(MemoryStack stack, VkInstanceCreateInfo createInfo) {
        PointerBuffer layerNames = stack.mallocPointer(1)
                .put(stack.UTF8(VALIDATION_LAYER))
                .flip();
        PointerBuffer extensionNames = stack.mallocPointer(1)
                .put(stack.UTF8(EXTDebugUtils.VK_EXT_DEBUG_UTILS_EXTENSION_NAME))
                .flip();
        VkDebugUtilsMessengerCreateInfoEXT callbackInfo = callbackCreateInfo(stack);
        callbackInfo.pNext(createInfo.pNext());
        createInfo
                .ppEnabledLayerNames(layerNames)
                .ppEnabledExtensionNames(extensionNames)
                .pNext(callbackInfo.address());
    }

    /** Creates the post-instance messenger and keeps its native callback alive. */
    public void createMessenger(MemoryStack stack, VkInstance instance) {
        VkDebugUtilsMessengerCreateInfoEXT callbackInfo = callbackCreateInfo(stack);
        LongBuffer handle = stack.longs(VK10.VK_NULL_HANDLE);
        int result = EXTDebugUtils.vkCreateDebugUtilsMessengerEXT(instance, callbackInfo, null, handle);
        if (result != VK10.VK_SUCCESS) {
            throw new IllegalStateException("vkCreateDebugUtilsMessengerEXT failed with result " + result);
        }
        messengerHandle = handle.get(0);
    }

    /** Destroys the messenger before the owning Vulkan instance is destroyed. */
    public void destroyMessenger(VkInstance instance) {
        long handle = messengerHandle;
        messengerHandle = VK10.VK_NULL_HANDLE;
        if (handle != VK10.VK_NULL_HANDLE) {
            EXTDebugUtils.vkDestroyDebugUtilsMessengerEXT(instance, handle, null);
        }
    }

    public Path logPath() {
        return logPath;
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        writerThread.interrupt();
        try {
            writerThread.join(TimeUnit.SECONDS.toMillis(2));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        try {
            writer.write("{\"event\":\"closed\",\"droppedMessages\":"
                    + droppedMessages.get() + "}\n");
            writer.flush();
            writer.close();
        } catch (IOException ignored) {
            /* Validation must never mask renderer shutdown. */
        }
    }

    private int enqueue(int messageSeverity, int messageType, long callbackDataAddress) {
        VkDebugUtilsMessengerCallbackDataEXT callbackData =
                VkDebugUtilsMessengerCallbackDataEXT.create(callbackDataAddress);
        String line = jsonLine(
                messageSeverity,
                messageType,
                callbackData.messageIdNumber(),
                callbackData.pMessageIdNameString(),
                truncate(callbackData.pMessageString(), MAX_MESSAGE_CHARS),
                objectsJson(callbackData.pObjects())
        );
        if (!messages.offer(line)) {
            droppedMessages.incrementAndGet();
        }
        return VK10.VK_FALSE;
    }

    private void drainMessages() {
        try {
            while (!closed || !messages.isEmpty()) {
                String line = messages.poll(100L, TimeUnit.MILLISECONDS);
                if (line == null) {
                    continue;
                }
                writer.write(line);
                writer.newLine();
            }
            writer.flush();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            drainRemainingMessages();
        } catch (IOException ignored) {
            /* The callback remains non-fatal when the diagnostic disk path fails. */
        }
    }

    private void drainRemainingMessages() {
        String line;
        try {
            while ((line = messages.poll()) != null) {
                writer.write(line);
                writer.newLine();
            }
            writer.flush();
        } catch (IOException ignored) {
            /* Best-effort shutdown only. */
        }
    }

    private VkDebugUtilsMessengerCreateInfoEXT callbackCreateInfo(MemoryStack stack) {
        return VkDebugUtilsMessengerCreateInfoEXT.calloc(stack)
                .sType(EXTDebugUtils.VK_STRUCTURE_TYPE_DEBUG_UTILS_MESSENGER_CREATE_INFO_EXT)
                .messageSeverity(
                        EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT
                                | EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT
                                | EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_INFO_BIT_EXT
                )
                .messageType(
                        EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_GENERAL_BIT_EXT
                                | EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT
                                | EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_PERFORMANCE_BIT_EXT
                )
                .pfnUserCallback(callback);
    }

    private static Path resolveLogPath() {
        String configured = System.getProperty(LOG_PATH_PROPERTY);
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured.trim()).toAbsolutePath().normalize();
        }
        Path base = Path.of(System.getProperty("user.home", "."), ".mcvulkanrt", "logs");
        return base.resolve("vulkan-validation-" + FILE_TIMESTAMP.format(Instant.now()) + ".jsonl");
    }

    private static void requireAvailable(String layerName, String extensionName) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer layerCount = stack.ints(0);
            checkVk(VK10.vkEnumerateInstanceLayerProperties(layerCount, null), "vkEnumerateInstanceLayerProperties.count");
            VkLayerProperties.Buffer layers = VkLayerProperties.malloc(layerCount.get(0), stack);
            checkVk(VK10.vkEnumerateInstanceLayerProperties(layerCount, layers), "vkEnumerateInstanceLayerProperties.values");
            boolean layerFound = false;
            for (int index = 0; index < layers.capacity(); index++) {
                if (layerName.equals(layers.get(index).layerNameString())) {
                    layerFound = true;
                    break;
                }
            }
            if (!layerFound) {
                throw new IllegalStateException("requested Vulkan validation layer is unavailable: " + layerName);
            }

            IntBuffer extensionCount = stack.ints(0);
            checkVk(VK10.vkEnumerateInstanceExtensionProperties((String) null, extensionCount, null),
                    "vkEnumerateInstanceExtensionProperties.count");
            VkExtensionProperties.Buffer extensions = VkExtensionProperties.malloc(extensionCount.get(0), stack);
            checkVk(VK10.vkEnumerateInstanceExtensionProperties((String) null, extensionCount, extensions),
                    "vkEnumerateInstanceExtensionProperties.values");
            for (int index = 0; index < extensions.capacity(); index++) {
                if (extensionName.equals(extensions.get(index).extensionNameString())) {
                    return;
                }
            }
            throw new IllegalStateException("requested Vulkan instance extension is unavailable: " + extensionName);
        }
    }

    private static void checkVk(int result, String operation) {
        if (result != VK10.VK_SUCCESS) {
            throw new IllegalStateException(operation + " failed with result " + result);
        }
    }

    private static String jsonLine(
            int messageSeverity,
            int messageType,
            int messageIdNumber,
            String messageIdName,
            String message,
            String objectsJson
    ) {
        return "{\"event\":\"validation\",\"time\":\""
                + jsonEscape(Instant.now().toString())
                + "\",\"severity\":\""
                + severityName(messageSeverity)
                + "\",\"severityBits\":"
                + messageSeverity
                + ",\"type\":\""
                + typeName(messageType)
                + "\",\"typeBits\":"
                + messageType
                + ",\"messageIdNumber\":"
                + messageIdNumber
                + ",\"messageIdName\":\""
                + jsonEscape(messageIdName)
                + "\",\"message\":\""
                + jsonEscape(message)
                + "\",\"objects\":"
                + objectsJson
                + "}";
    }

    private static String severityName(int severity) {
        if ((severity & EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT) != 0) {
            return "ERROR";
        }
        if ((severity & EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT) != 0) {
            return "WARNING";
        }
        if ((severity & EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_INFO_BIT_EXT) != 0) {
            return "INFO";
        }
        return "VERBOSE";
    }

    private static String typeName(int type) {
        StringBuilder names = new StringBuilder();
        appendTypeName(names, type, EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_GENERAL_BIT_EXT, "GENERAL");
        appendTypeName(names, type, EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT, "VALIDATION");
        appendTypeName(names, type, EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_PERFORMANCE_BIT_EXT, "PERFORMANCE");
        return names.isEmpty() ? "UNKNOWN" : names.toString();
    }

    private static void appendTypeName(StringBuilder names, int type, int bit, String name) {
        if ((type & bit) == 0) {
            return;
        }
        if (!names.isEmpty()) {
            names.append('|');
        }
        names.append(name);
    }

    private static String objectsJson(VkDebugUtilsObjectNameInfoEXT.Buffer objects) {
        if (objects == null || objects.capacity() == 0) {
            return "[]";
        }
        int objectCount = Math.min(objects.capacity(), MAX_OBJECTS_PER_MESSAGE);
        StringBuilder result = new StringBuilder(objectCount * 80).append('[');
        for (int index = 0; index < objectCount; index++) {
            VkDebugUtilsObjectNameInfoEXT object = objects.get(index);
            if (index > 0) {
                result.append(',');
            }
            result.append("{\"type\":")
                    .append(object.objectType())
                    .append(",\"handle\":\"0x")
                    .append(Long.toUnsignedString(object.objectHandle(), 16))
                    .append("\",\"name\":\"")
                    .append(jsonEscape(object.pObjectNameString()))
                    .append("\"}");
        }
        return result.append(']').toString();
    }

    private static String truncate(String value, int maxChars) {
        if (value == null || value.length() <= maxChars) {
            return value;
        }
        return value.substring(0, maxChars) + "...[truncated]";
    }

    private static String jsonEscape(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder escaped = new StringBuilder(value.length() + 16);
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            switch (character) {
                case '\\' -> escaped.append("\\\\");
                case '"' -> escaped.append("\\\"");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (character < 0x20) {
                        escaped.append(String.format("\\u%04x", (int) character));
                    } else {
                        escaped.append(character);
                    }
                }
            }
        }
        return escaped.toString();
    }
}

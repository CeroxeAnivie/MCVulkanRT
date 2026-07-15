package top.ceroxe.mcvulkanrt.diagnostics;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.DeviceInfo;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Runtime-only, read-only probe for Mojang's active GPU backend.
 *
 * <p>The long-term fast path must either share Mojang's Vulkan device/queue or
 * use explicit external-memory synchronization. Guessing here is dangerous:
 * a wrong handle assumption can deadlock the render thread or corrupt GPU
 * resources. This probe records the facts needed for that design without
 * allocating textures, queues, command buffers, or native objects.</p>
 */
public final class MinecraftGpuInteropProbe {
    private MinecraftGpuInteropProbe() {
    }

    public static Result capture() {
        return capture(null);
    }

    public static Result capture(RenderTarget mainRenderTarget) {
        try {
            GpuDevice device = RenderSystem.tryGetDevice();
            if (device == null) {
                return Result.unavailable("renderSystemDeviceUnavailable");
            }
            DeviceInfo info = device.getDeviceInfo();
            Object backend = backend(device);
            if (backend == null) {
                BackendInfo backendInfo = BackendInfo.from(info, "", "", 0L, 0L, -1);
                RenderTargetInfo targetInfo = RenderTargetInfo.capture(mainRenderTarget);
                ExtensionSupport extensions = ExtensionSupport.capture(info.underlyingExtensions());
                return Result.available(
                        backendInfo,
                        targetInfo,
                        extensions,
                        PresentationPath.evaluate(backendInfo, targetInfo, extensions),
                        "gpuDeviceBackendFieldUnavailable"
                );
            }

            Object vkDevice = invokeNoArg(backend, "vkDevice");
            Object graphicsQueue = invokeNoArg(backend, "graphicsQueue");
            BackendInfo backendInfo = BackendInfo.from(
                    info,
                    backend.getClass().getName(),
                    vkDevice == null ? "" : vkDevice.getClass().getName(),
                    address(vkDevice),
                    queueAddress(graphicsQueue),
                    queueFamilyIndex(graphicsQueue)
            );
            RenderTargetInfo targetInfo = RenderTargetInfo.capture(mainRenderTarget);
            ExtensionSupport extensions = ExtensionSupport.capture(info.underlyingExtensions());
            return Result.available(
                    backendInfo,
                    targetInfo,
                    extensions,
                    PresentationPath.evaluate(backendInfo, targetInfo, extensions),
                    ""
            );
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            return Result.failed("captureActiveMinecraftGpuBackend", ex);
        }
    }

    private static Object backend(GpuDevice device) throws ReflectiveOperationException {
        Field field = GpuDevice.class.getDeclaredField("backend");
        field.setAccessible(true);
        return field.get(device);
    }

    private static Object invokeNoArg(Object target, String methodName) throws ReflectiveOperationException {
        if (target == null) {
            return null;
        }
        Method method = findNoArgMethod(target.getClass(), methodName);
        if (method == null) {
            return null;
        }
        method.setAccessible(true);
        return method.invoke(target);
    }

    private static Object tryInvokeNoArg(Object target, String methodName) {
        try {
            return invokeNoArg(target, methodName);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static Method findNoArgMethod(Class<?> type, String methodName) {
        Class<?> current = type;
        while (current != null) {
            try {
                return current.getDeclaredMethod(methodName);
            } catch (NoSuchMethodException ignored) {
                current = current.getSuperclass();
            }
        }
        try {
            return type.getMethod(methodName);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private static long queueAddress(Object graphicsQueue) throws ReflectiveOperationException {
        Object vkQueue = invokeNoArg(graphicsQueue, "vkQueue");
        return address(vkQueue);
    }

    private static int queueFamilyIndex(Object graphicsQueue) throws ReflectiveOperationException {
        Object result = invokeNoArg(graphicsQueue, "queueFamilyIndex");
        return result instanceof Number number ? number.intValue() : -1;
    }

    private static long address(Object handle) throws ReflectiveOperationException {
        if (handle == null) {
            return 0L;
        }
        Method address = findNoArgMethod(handle.getClass(), "address");
        if (address == null) {
            return 0L;
        }
        address.setAccessible(true);
        Object result = address.invoke(handle);
        return result instanceof Number number ? number.longValue() : 0L;
    }

    private static long nativeLong(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private static String nullSafeMessage(Throwable throwable) {
        return Objects.toString(throwable.getMessage(), "");
    }

    private static boolean containsIgnoreCase(String value, String needle) {
        return value.toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT));
    }

    public record BackendInfo(
            String backendName,
            String deviceName,
            String vendorName,
            String driverInfo,
            String deviceType,
            String backendClass,
            String rawDeviceClass,
            long rawDeviceHandle,
            long graphicsQueueHandle,
            int graphicsQueueFamily
    ) {
        public BackendInfo {
            backendName = backendName == null ? "" : backendName;
            deviceName = deviceName == null ? "" : deviceName;
            vendorName = vendorName == null ? "" : vendorName;
            driverInfo = driverInfo == null ? "" : driverInfo;
            deviceType = deviceType == null ? "" : deviceType;
            backendClass = backendClass == null ? "" : backendClass;
            rawDeviceClass = rawDeviceClass == null ? "" : rawDeviceClass;
        }

        static BackendInfo from(
                DeviceInfo info,
                String backendClass,
                String rawDeviceClass,
                long rawDeviceHandle,
                long graphicsQueueHandle,
                int graphicsQueueFamily
        ) {
            return new BackendInfo(
                    info.backendName(),
                    info.name(),
                    info.vendorName(),
                    info.driverInfo(),
                    Objects.toString(info.type(), ""),
                    backendClass,
                    rawDeviceClass,
                    rawDeviceHandle,
                    graphicsQueueHandle,
                    graphicsQueueFamily
            );
        }

        boolean vulkanBackend() {
            return containsIgnoreCase(backendName, "vulkan") || containsIgnoreCase(backendClass, ".vulkan.");
        }

        boolean openGlBackend() {
            return containsIgnoreCase(backendName, "opengl") || containsIgnoreCase(backendClass, ".opengl.");
        }

        String summary() {
            return "backendName=" + backendName
                    + ", device=" + deviceName
                    + ", vendor=" + vendorName
                    + ", deviceType=" + deviceType
                    + ", backendClass=" + backendClass
                    + ", rawDeviceClass=" + rawDeviceClass
                    + ", rawDevice=0x" + Long.toHexString(rawDeviceHandle)
                    + ", graphicsQueue=0x" + Long.toHexString(graphicsQueueHandle)
                    + ", graphicsQueueFamily=" + graphicsQueueFamily;
        }
    }

    public record RenderTargetInfo(
            boolean available,
            int width,
            int height,
            boolean useDepth,
            TextureInfo colorTexture,
            TextureInfo depthTexture,
            String unavailableReason
    ) {
        public RenderTargetInfo {
            colorTexture = colorTexture == null ? TextureInfo.unavailable("colorTextureNotCaptured") : colorTexture;
            depthTexture = depthTexture == null ? TextureInfo.unavailable("depthTextureNotCaptured") : depthTexture;
            unavailableReason = unavailableReason == null ? "" : unavailableReason;
        }

        static RenderTargetInfo capture(RenderTarget target) {
            if (target == null) {
                return new RenderTargetInfo(
                        false,
                        0,
                        0,
                        false,
                        TextureInfo.unavailable("mainRenderTargetUnavailable"),
                        TextureInfo.unavailable("mainRenderTargetUnavailable"),
                        "mainRenderTargetUnavailable"
                );
            }
            try {
                return new RenderTargetInfo(
                        true,
                        target.width,
                        target.height,
                        target.useDepth,
                        TextureInfo.capture(target.getColorTexture(), target.getColorTextureView()),
                        TextureInfo.capture(target.getDepthTexture(), target.getDepthTextureView()),
                        ""
                );
            } catch (RuntimeException | LinkageError ex) {
                return new RenderTargetInfo(
                        false,
                        target.width,
                        target.height,
                        target.useDepth,
                        TextureInfo.unavailable("captureFailed"),
                        TextureInfo.unavailable("captureFailed"),
                        ex.getClass().getSimpleName() + ": " + nullSafeMessage(ex)
                );
            }
        }

        String summary() {
            if (!available) {
                return "mainRenderTarget{available=false, reason=" + unavailableReason + "}";
            }
            return "mainRenderTarget{available=true"
                    + ", size=" + width + "x" + height
                    + ", useDepth=" + useDepth
                    + ", color=" + colorTexture.summary()
                    + ", depth=" + depthTexture.summary()
                    + "}";
        }
    }

    public record TextureInfo(
            boolean available,
            String textureClass,
            String viewClass,
            String label,
            String format,
            int width,
            int height,
            int depthOrLayers,
            int mipLevels,
            int usage,
            boolean closed,
            String nativeKind,
            long nativeHandle,
            long nativeViewHandle,
            String unavailableReason
    ) {
        private static final String NATIVE_VULKAN_IMAGE = "vulkanImage";
        private static final String NATIVE_OPENGL_TEXTURE = "openGlTexture";
        private static final String NATIVE_NONE = "none";

        public TextureInfo {
            textureClass = textureClass == null ? "" : textureClass;
            viewClass = viewClass == null ? "" : viewClass;
            label = label == null ? "" : label;
            format = format == null ? "" : format;
            nativeKind = nativeKind == null ? NATIVE_NONE : nativeKind;
            unavailableReason = unavailableReason == null ? "" : unavailableReason;
        }

        static TextureInfo unavailable(String reason) {
            return new TextureInfo(false, "", "", "", "", 0, 0, 0, 0, 0, false, NATIVE_NONE, 0L, 0L, reason);
        }

        static TextureInfo capture(GpuTexture texture, GpuTextureView view) {
            if (texture == null) {
                return unavailable("textureUnavailable");
            }
            NativeHandle textureHandle = nativeHandle(texture);
            NativeHandle viewHandle = nativeHandle(view);
            return new TextureInfo(
                    true,
                    texture.getClass().getName(),
                    view == null ? "" : view.getClass().getName(),
                    texture.getLabel(),
                    Objects.toString(texture.getFormat(), ""),
                    texture.getWidth(0),
                    texture.getHeight(0),
                    texture.getDepthOrLayers(),
                    texture.getMipLevels(),
                    texture.usage(),
                    texture.isClosed(),
                    textureHandle.kind(),
                    textureHandle.handle(),
                    viewHandle.handle(),
                    ""
            );
        }

        boolean vulkanImage() {
            return NATIVE_VULKAN_IMAGE.equals(nativeKind) && nativeHandle != 0L;
        }

        boolean openGlTexture() {
            return NATIVE_OPENGL_TEXTURE.equals(nativeKind) && nativeHandle != 0L;
        }

        String summary() {
            if (!available) {
                return "texture{available=false, reason=" + unavailableReason + "}";
            }
            return "texture{class=" + textureClass
                    + ", viewClass=" + viewClass
                    + ", label=" + label
                    + ", format=" + format
                    + ", size=" + width + "x" + height
                    + ", layers=" + depthOrLayers
                    + ", mips=" + mipLevels
                    + ", usage=0x" + Integer.toHexString(usage)
                    + ", closed=" + closed
                    + ", nativeKind=" + nativeKind
                    + ", nativeHandle=0x" + Long.toHexString(nativeHandle)
                    + ", nativeView=0x" + Long.toHexString(nativeViewHandle)
                    + "}";
        }

        private static NativeHandle nativeHandle(Object target) {
            if (target == null) {
                return NativeHandle.NONE;
            }
            Object vkImage = tryInvokeNoArg(target, "vkImage");
            if (vkImage instanceof Number) {
                return new NativeHandle(NATIVE_VULKAN_IMAGE, nativeLong(vkImage));
            }
            Object vkImageView = tryInvokeNoArg(target, "vkImageView");
            if (vkImageView instanceof Number) {
                return new NativeHandle(NATIVE_VULKAN_IMAGE, nativeLong(vkImageView));
            }
            Object glId = tryInvokeNoArg(target, "glId");
            if (glId instanceof Number) {
                return new NativeHandle(NATIVE_OPENGL_TEXTURE, nativeLong(glId));
            }
            return NativeHandle.NONE;
        }

        private record NativeHandle(String kind, long handle) {
            private static final NativeHandle NONE = new NativeHandle(NATIVE_NONE, 0L);
        }
    }

    public record ExtensionSupport(
            int reportedExtensions,
            boolean glCapabilitiesAvailable,
            boolean glMemoryObject,
            boolean glMemoryObjectWin32,
            boolean glSemaphore,
            boolean glSemaphoreWin32
    ) {
        static ExtensionSupport capture(Set<String> extensions) {
            Set<String> safeExtensions = extensions == null ? Set.of() : extensions;
            GlCapabilityFlags glCapabilities = GlCapabilityFlags.capture();
            return new ExtensionSupport(
                    safeExtensions.size(),
                    glCapabilities.available(),
                    safeExtensions.contains("GL_EXT_memory_object") || glCapabilities.memoryObject(),
                    safeExtensions.contains("GL_EXT_memory_object_win32") || glCapabilities.memoryObjectWin32(),
                    safeExtensions.contains("GL_EXT_semaphore") || glCapabilities.semaphore(),
                    safeExtensions.contains("GL_EXT_semaphore_win32") || glCapabilities.semaphoreWin32()
            );
        }

        static ExtensionSupport empty() {
            return new ExtensionSupport(0, false, false, false, false, false);
        }

        boolean openGlWin32ExternalInteropCandidate() {
            return glMemoryObject && glMemoryObjectWin32 && glSemaphore && glSemaphoreWin32;
        }

        String summary() {
            return "interopExtensions{reported=" + reportedExtensions
                    + ", glCapabilitiesAvailable=" + glCapabilitiesAvailable
                    + ", glMemoryObject=" + glMemoryObject
                    + ", glMemoryObjectWin32=" + glMemoryObjectWin32
                    + ", glSemaphore=" + glSemaphore
                    + ", glSemaphoreWin32=" + glSemaphoreWin32
                    + "}";
        }
    }

    private record GlCapabilityFlags(
            boolean available,
            boolean memoryObject,
            boolean memoryObjectWin32,
            boolean semaphore,
            boolean semaphoreWin32
    ) {
        static GlCapabilityFlags capture() {
            try {
                Class<?> glClass = Class.forName("org.lwjgl.opengl.GL");
                Method getCapabilities = glClass.getMethod("getCapabilities");
                Object capabilities = getCapabilities.invoke(null);
                if (capabilities == null) {
                    return unavailable();
                }
                return new GlCapabilityFlags(
                        true,
                        booleanField(capabilities, "GL_EXT_memory_object"),
                        booleanField(capabilities, "GL_EXT_memory_object_win32"),
                        booleanField(capabilities, "GL_EXT_semaphore"),
                        booleanField(capabilities, "GL_EXT_semaphore_win32")
                );
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return unavailable();
            }
        }

        private static GlCapabilityFlags unavailable() {
            return new GlCapabilityFlags(false, false, false, false, false);
        }

        private static boolean booleanField(Object target, String fieldName) throws ReflectiveOperationException {
            Field field = target.getClass().getField(fieldName);
            Object value = field.get(target);
            return value instanceof Boolean supported && supported;
        }
    }

    public record PresentationPath(
            String name,
            boolean directVulkanImageCandidate,
            boolean openGlExternalMemoryCandidate,
            boolean cpuUploadFallbackExpected,
            String reason
    ) {
        public PresentationPath {
            name = name == null ? "" : name;
            reason = reason == null ? "" : reason;
        }

        static PresentationPath evaluate(
                BackendInfo backend,
                RenderTargetInfo target,
                ExtensionSupport extensions
        ) {
            Objects.requireNonNull(backend, "backend");
            Objects.requireNonNull(target, "target");
            Objects.requireNonNull(extensions, "extensions");
            if (!target.available()) {
                return new PresentationPath(
                        "awaitMainRenderTarget",
                        false,
                        false,
                        true,
                        target.unavailableReason()
                );
            }

            TextureInfo color = target.colorTexture();
            if (backend.vulkanBackend()) {
                boolean candidate = color.vulkanImage()
                        && backend.rawDeviceHandle() != 0L
                        && backend.graphicsQueueHandle() != 0L;
                return new PresentationPath(
                        candidate ? "mojangVulkanNativeImage" : "mojangVulkanNeedsNativeTextureFacts",
                        candidate,
                        false,
                        !candidate,
                        candidate ? "sameBackendVulkanTextureVisible" : "missingVulkanTextureOrQueueHandle"
                );
            }
            if (backend.openGlBackend()) {
                boolean candidate = color.openGlTexture() && extensions.openGlWin32ExternalInteropCandidate();
                return new PresentationPath(
                        candidate ? "openGlVulkanExternalMemoryCandidate" : "cpuUploadFallbackRequired",
                        false,
                        candidate,
                        true,
                        candidate
                                ? "requiresVK_KHR_external_memory_win32_and_GL_EXT_memory_object_win32_implementation"
                                : "activeMinecraftBackendIsOpenGLWithoutCompleteExternalMemoryFacts"
                );
            }
            return new PresentationPath(
                    "unsupportedMinecraftBackend",
                    false,
                    false,
                    true,
                    "unknownBackend"
            );
        }

        String summary() {
            return "presentationPath{name=" + name
                    + ", directVulkanImageCandidate=" + directVulkanImageCandidate
                    + ", openGlExternalMemoryCandidate=" + openGlExternalMemoryCandidate
                    + ", cpuUploadFallbackExpected=" + cpuUploadFallbackExpected
                    + ", reason=" + reason
                    + "}";
        }
    }

    public record Result(
            boolean available,
            BackendInfo backend,
            RenderTargetInfo renderTarget,
            ExtensionSupport extensionSupport,
            PresentationPath presentationPath,
            String unavailableReason,
            CaptureStatus captureStatus
    ) {
        public Result(
                boolean available,
                BackendInfo backend,
                RenderTargetInfo renderTarget,
                ExtensionSupport extensionSupport,
                PresentationPath presentationPath,
                String unavailableReason
        ) {
            this(
                    available,
                    backend,
                    renderTarget,
                    extensionSupport,
                    presentationPath,
                    unavailableReason,
                    CaptureStatus.fromLegacy(available, unavailableReason)
            );
        }

        public Result {
            backend = backend == null
                    ? new BackendInfo("", "", "", "", "", "", "", 0L, 0L, -1)
                    : backend;
            renderTarget = renderTarget == null
                    ? RenderTargetInfo.capture(null)
                    : renderTarget;
            extensionSupport = extensionSupport == null
                    ? ExtensionSupport.empty()
                    : extensionSupport;
            presentationPath = presentationPath == null
                    ? PresentationPath.evaluate(backend, renderTarget, extensionSupport)
                    : presentationPath;
            unavailableReason = unavailableReason == null ? "" : unavailableReason;
            captureStatus = captureStatus == null
                    ? CaptureStatus.fromLegacy(available, unavailableReason)
                    : captureStatus;
        }

        static Result unavailable(String reason) {
            BackendInfo backend = new BackendInfo("", "", "", "", "", "", "", 0L, 0L, -1);
            RenderTargetInfo renderTarget = RenderTargetInfo.capture(null);
            ExtensionSupport extensions = ExtensionSupport.empty();
            return new Result(
                    false,
                    backend,
                    renderTarget,
                    extensions,
                    PresentationPath.evaluate(backend, renderTarget, extensions),
                    reason,
                    CaptureStatus.unavailable("renderSystem", reason)
            );
        }

        static Result failed(String operation, Throwable failure) {
            BackendInfo backend = new BackendInfo("", "", "", "", "", "", "", 0L, 0L, -1);
            RenderTargetInfo renderTarget = RenderTargetInfo.capture(null);
            ExtensionSupport extensions = ExtensionSupport.empty();
            return new Result(
                    false,
                    backend,
                    renderTarget,
                    extensions,
                    PresentationPath.evaluate(backend, renderTarget, extensions),
                    failure.getClass().getName() + ": " + nullSafeMessage(failure),
                    CaptureStatus.failed(operation, failure)
            );
        }

        static Result available(
                BackendInfo backend,
                RenderTargetInfo renderTarget,
                ExtensionSupport extensionSupport,
                PresentationPath presentationPath,
                String unavailableReason
        ) {
            return new Result(
                    true,
                    backend,
                    renderTarget,
                    extensionSupport,
                    presentationPath,
                    unavailableReason,
                    unavailableReason == null || unavailableReason.isBlank()
                            ? CaptureStatus.available()
                            : CaptureStatus.partial("captureActiveMinecraftGpuBackend", unavailableReason)
            );
        }

        public String summary() {
            if (!available) {
                return "minecraftGpuInterop{available=false, status=" + captureStatus.asLogFragment()
                        + ", reason=" + unavailableReason + "}";
            }
            return "minecraftGpuInterop{available=true"
                    + ", " + backend.summary()
                    + ", " + renderTarget.summary()
                    + ", " + extensionSupport.summary()
                    + ", " + presentationPath.summary()
                    + ", captureStatus=" + captureStatus.asLogFragment()
                    + (unavailableReason.isBlank() ? "" : ", note=" + unavailableReason)
                    + "}";
        }
    }

    /**
     * The boolean availability contract remains useful to the presentation
     * path.  This status preserves whether a false value is an expected absent
     * render device or an actual reflective/linkage failure that needs action.
     */
    public record CaptureStatus(State state, String operation, String failureClass, String failureMessage) {
        public CaptureStatus {
            state = state == null ? State.UNAVAILABLE : state;
            operation = operation == null ? "" : operation;
            failureClass = failureClass == null ? "" : failureClass;
            failureMessage = failureMessage == null ? "" : failureMessage;
        }

        private static CaptureStatus available() {
            return new CaptureStatus(State.AVAILABLE, "capture", "", "");
        }

        private static CaptureStatus partial(String operation, String reason) {
            return new CaptureStatus(State.PARTIAL, operation, "", reason);
        }

        private static CaptureStatus unavailable(String operation, String reason) {
            return new CaptureStatus(State.UNAVAILABLE, operation, "", reason);
        }

        private static CaptureStatus failed(String operation, Throwable failure) {
            return new CaptureStatus(
                    State.FAILED,
                    operation,
                    failure.getClass().getName(),
                    nullSafeMessage(failure)
            );
        }

        private static CaptureStatus fromLegacy(boolean available, String reason) {
            if (available) {
                return reason == null || reason.isBlank() ? available() : partial("legacyResult", reason);
            }
            return unavailable("legacyResult", reason);
        }

        public boolean failed() {
            return state == State.FAILED;
        }

        public String asLogFragment() {
            return "state=" + state
                    + ", operation=" + operation
                    + (failureClass.isBlank() ? "" : ", failure=" + failureClass + ":" + failureMessage);
        }
    }

    public enum State {
        AVAILABLE,
        PARTIAL,
        UNAVAILABLE,
        FAILED
    }
}

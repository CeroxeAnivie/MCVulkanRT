package top.ceroxe.mcvulkanrt.integration.capture;

import java.lang.reflect.Proxy;
import net.minecraft.server.packs.resources.ResourceManager;

/** Verifies fail-closed world invalidation and monotonic atlas publication. */
public final class RtCaptureFirstResourceGenerationSelfTest {
    private RtCaptureFirstResourceGenerationSelfTest() {
    }

    public static void main(String[] args) {
        RtCaptureFirstResourceGeneration.invalidate();
        check(RtCaptureFirstResourceGeneration.current() == 0L,
                "invalidated capture-first generation remained available");
        long first = RtCaptureFirstResourceGeneration.publishAfterBlockAtlasUpload();
        check(first > 0L && RtCaptureFirstResourceGeneration.current() == first,
                "first atlas publication did not become current");
        ResourceManager resources = (ResourceManager) Proxy.newProxyInstance(
                ResourceManager.class.getClassLoader(),
                new Class<?>[]{ResourceManager.class},
                (proxy, method, methodArguments) -> {
                    throw new UnsupportedOperationException(method.getName());
                }
        );
        RtCaptureFirstExternalTextureResources.publish(first, resources);
        check(RtCaptureFirstExternalTextureResources.current(first) != null
                        && RtCaptureFirstExternalTextureResources.current(first).available(),
                "matching standalone texture generation was not published");
        RtCaptureFirstResourceGeneration.invalidate();
        RtCaptureFirstExternalTextureResources.invalidate();
        check(RtCaptureFirstResourceGeneration.current() == 0L,
                "second world admitted capture before its atlas publication");
        check(RtCaptureFirstExternalTextureResources.current(first) == null,
                "invalidated standalone texture generation remained available");
        long second = RtCaptureFirstResourceGeneration.publishAfterBlockAtlasUpload();
        check(second > first && RtCaptureFirstResourceGeneration.current() == second,
                "resource generation regressed across world publication");
        RtCaptureFirstExternalTextureResources.publish(second, resources);
        check(RtCaptureFirstExternalTextureResources.current(first) == null
                        && RtCaptureFirstExternalTextureResources.current(second) != null,
                "standalone texture source crossed resource generations");
        System.out.println("CAPTURE_FIRST_RESOURCE_GENERATION_PASS monotonic=true invalidation=true "
                + "standaloneTextures=true");
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}

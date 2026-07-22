package top.ceroxe.mcvulkanrt;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.bridge.MinecraftBridge;
import top.ceroxe.mcvulkanrt.bridge.RendererClientLifecycle;
import top.ceroxe.mcvulkanrt.diagnostics.HookSignatureAudit;
import top.ceroxe.mcvulkanrt.diagnostics.HookSignatureReport;
import top.ceroxe.mcvulkanrt.diagnostics.RuntimeProbe;
import top.ceroxe.mcvulkanrt.renderer.RendererCore;
import top.ceroxe.mcvulkanrt.renderer.RendererDiagnosticsPort;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameObservationPort;
import top.ceroxe.mcvulkanrt.renderer.RendererObservationFacade;
import top.ceroxe.mcvulkanrt.renderer.RendererPresentationPort;
import top.ceroxe.mcvulkanrt.renderer.RendererQueryPort;
import top.ceroxe.mcvulkanrt.renderer.RendererSceneObservationPort;
import top.ceroxe.mcvulkanrt.renderer.RendererRtDiagnostics;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.ProductionRtDiagnostics;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Minecraft 26.2 的 Loader-only 入口。
 *
 * <p>这里刻意不依赖 Fabric API 的客户端生命周期事件。26.x 当前映射状态比较特殊，
 * 最稳妥的启动层应该只依赖 Fabric Loader，以及我们已经从本地 26.2 client jar
 * 验证过的 named Minecraft symbol。</p>
 */
public final class MCVulkanRT implements ModInitializer, ClientModInitializer {
    public static final String MOD_ID = "mcvulkanrt";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    /*
     * RtTextureCatalog is a process-wide Minecraft material store. Its
     * telemetry scope therefore belongs to this composition root, not to each
     * RendererCore instance. Direct renderer instances used by tests and
     * diagnostics remain isolated and cannot steal the production owner.
     */
    private static final RendererRtDiagnostics RT_DIAGNOSTICS = ProductionRtDiagnostics.create();
    private static final RtTextureCatalog.TelemetryScope TEXTURE_CATALOG_TELEMETRY =
            RtTextureCatalog.installMaterialTelemetry(RT_DIAGNOSTICS.materials());
    private static final RendererCore RENDERER = new RendererCore();
    private static final RendererObservationFacade OBSERVATIONS = new RendererObservationFacade(RENDERER);
    private static final String BUILD_IDENTITY = loadBuildIdentity();
    private static final AtomicBoolean CLIENT_SHUTDOWN = new AtomicBoolean();
    private static MinecraftBridge BRIDGE;

    @Override
    public void onInitialize() {
        LOGGER.info("mcvulkanrt runtime identity: build={}, codeSource={}", BUILD_IDENTITY, codeSource());
        Path configDir = FabricLoader.getInstance().getConfigDir().resolve(MOD_ID);
        RuntimeProbe probe = RuntimeProbe.capture();
        HookSignatureReport hookSignatures = HookSignatureAudit.capture();
        MinecraftBridge bridge = new MinecraftBridge(configDir, probe);
        BRIDGE = bridge;
        RendererClientLifecycle.install(bridge);

        RENDERER.bootstrap(bridge);
        LOGGER.info("{} 已进入 discovery mode: {}", MOD_ID, probe.summary());
        if (hookSignatures.allPresent()) {
            LOGGER.info("{} hook signature audit passed: {}", MOD_ID, hookSignatures.summary());
        } else {
            LOGGER.warn("{} hook signature audit has missing targets: {}", MOD_ID, hookSignatures.summary());
        }
    }

    @Override
    public void onInitializeClient() {
        /*
         * 第一阶段只做可靠生命周期观测，不抢占 Minecraft 原渲染路径。
         * 真正的 frame/chunk hook 必须等目标 bytecode signature 固化后，
         * 再通过显式 Mixin 分阶段接入。
         */
        RENDERER.markClientEntrypointReady();
        LOGGER.info("{} client entrypoint ready; Vulkan RT backend 在 capability audit 通过前保持禁用", MOD_ID);
    }

    /** Internal implementation owner; platform code must use observation or diagnostics ports. */
    static RendererCore renderer() {
        return RENDERER;
    }

    public static RendererFrameObservationPort frameObservations() {
        return OBSERVATIONS;
    }

    public static RendererSceneObservationPort sceneObservations() {
        return OBSERVATIONS;
    }

    public static RendererPresentationPort presentation() {
        return OBSERVATIONS;
    }

    public static RendererQueryPort rendererQueries() {
        return OBSERVATIONS;
    }

    /** Exposes renderer diagnostics without granting access to mutable renderer owners. */
    public static RendererDiagnosticsPort diagnostics() {
        return RENDERER;
    }

    /**
     * Releases renderer-owned client and device generations before Minecraft
     * destroys its Vulkan surface and backend. The guard makes duplicate close
     * hooks harmless while preserving Minecraft's own shutdown if RT cleanup
     * encounters an isolated failure.
     */
    public static void shutdownClient() {
        if (!CLIENT_SHUTDOWN.compareAndSet(false, true)) {
            return;
        }
        try {
            RendererClientLifecycle.resetClient();
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.error("failed to reset renderer client lifecycle during shutdown", exception);
        }
        try {
            try {
                RENDERER.close();
            } catch (RuntimeException | LinkageError exception) {
                LOGGER.error("failed to close renderer resources during shutdown", exception);
            }
        } finally {
            try {
                TEXTURE_CATALOG_TELEMETRY.close();
            } catch (RuntimeException | LinkageError exception) {
                LOGGER.error("failed to close texture catalog telemetry during shutdown", exception);
            }
        }
    }

    private static String loadBuildIdentity() {
        Properties properties = new Properties();
        try (InputStream stream = MCVulkanRT.class.getResourceAsStream("/mcvulkanrt-build.properties")) {
            if (stream == null) {
                return "missing-build-resource";
            }
            properties.load(stream);
            return "version=" + properties.getProperty("version", "unknown")
                    + ", revision=" + properties.getProperty("revision", "unknown")
                    + ", epochMillis=" + properties.getProperty("epochMillis", "unknown");
        } catch (IOException ex) {
            return "unreadable-build-resource=" + ex.getClass().getSimpleName();
        }
    }

    private static String codeSource() {
        if (MCVulkanRT.class.getProtectionDomain().getCodeSource() == null
                || MCVulkanRT.class.getProtectionDomain().getCodeSource().getLocation() == null) {
            return "unknown";
        }
        return MCVulkanRT.class.getProtectionDomain().getCodeSource().getLocation().toExternalForm();
    }
}

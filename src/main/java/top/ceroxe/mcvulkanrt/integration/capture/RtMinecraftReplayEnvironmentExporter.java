package top.ceroxe.mcvulkanrt.integration.capture;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Vector3fc;
import top.ceroxe.mcvulkanrt.integration.capture.RtTerrainCaptureRuntime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** One-shot export of the exact same environment used by the vanilla terrain shader. */
public final class RtMinecraftReplayEnvironmentExporter {
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/CaptureFirst");
    private static final Path TARGET = resolveTarget();
    private static final AtomicBoolean STARTED = new AtomicBoolean();

    private RtMinecraftReplayEnvironmentExporter() {
    }

    public static boolean enabled() {
        return TARGET != null && !STARTED.get();
    }

    public static void dumpIfConfigured(GameRenderState game) {
        if (game == null || !RtTerrainCaptureRuntime.imageCaptureReady()
                || !enabled() || !STARTED.compareAndSet(false, true)) return;
        final RtMinecraftReplayEnvironment environment;
        try {
            environment = read(game);
        } catch (RuntimeException invalid) {
            STARTED.set(false);
            LOGGER.error("MCVulkanRT replay environment export rejected: {}", detail(invalid));
            return;
        }
        Thread writer = new Thread(() -> write(environment.encode()), "mcvulkanrt-capture-environment");
        writer.setDaemon(true);
        writer.start();
    }

    private static RtMinecraftReplayEnvironment read(GameRenderState game) {
        CameraRenderState camera = game.levelRenderState.cameraRenderState;
        if (!camera.initialized || camera.pos == null) {
            throw new IllegalArgumentException("camera state is incomplete");
        }
        FogData fog = camera.fogData;
        if (fog == null || fog.color == null) {
            throw new IllegalArgumentException("fog state is incomplete");
        }
        LightmapRenderState lightmap = game.lightmapRenderState;
        Vector3fc blockTint = lightmap.blockLightTint;
        Vector3fc skyColor = lightmap.skyLightColor;
        Vector3fc ambient = lightmap.ambientColor;
        Vector3fc nightVision = lightmap.nightVisionColor;
        if (blockTint == null || skyColor == null || ambient == null || nightVision == null) {
            throw new IllegalArgumentException("lightmap state is incomplete");
        }
        return new RtMinecraftReplayEnvironment(
                camera.blockPos.getX(), camera.blockPos.getY(), camera.blockPos.getZ(),
                (float) (camera.pos.x - camera.blockPos.getX()),
                (float) (camera.pos.y - camera.blockPos.getY()),
                (float) (camera.pos.z - camera.blockPos.getZ()),
                fog.color.x(), fog.color.y(), fog.color.z(), fog.color.w(),
                fog.environmentalStart, fog.environmentalEnd,
                fog.renderDistanceStart, fog.renderDistanceEnd,
                lightmap.blockFactor, lightmap.skyFactor,
                blockTint.x(), blockTint.y(), blockTint.z(),
                skyColor.x(), skyColor.y(), skyColor.z(),
                ambient.x(), ambient.y(), ambient.z(),
                lightmap.brightness, lightmap.darknessEffectScale,
                lightmap.nightVisionEffectIntensity,
                nightVision.x(), nightVision.y(), nightVision.z(),
                lightmap.bossOverlayWorldDarkening
        );
    }

    private static void write(byte[] encoded) {
        Path temporary = null;
        try {
            Path parent = TARGET.getParent();
            if (parent != null) Files.createDirectories(parent);
            temporary = Files.createTempFile(parent, TARGET.getFileName().toString(), ".tmp");
            Files.write(temporary, encoded);
            try {
                Files.move(temporary, TARGET, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, TARGET, StandardCopyOption.REPLACE_EXISTING);
            }
            LOGGER.info("MCVulkanRT replay environment written: path={}, bytes={}", TARGET,
                    encoded.length);
        } catch (IOException failure) {
            STARTED.set(false);
            LOGGER.error("MCVulkanRT replay environment write failed: path={}, reason={}", TARGET,
                    detail(failure));
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    LOGGER.warn("MCVulkanRT replay environment temporary cleanup failed: path={}",
                            temporary);
                }
            }
        }
    }

    private static Path resolveTarget() {
        String configured = System.getProperty(RtRenderIrDiagnosticExporter.PATH_PROPERTY);
        if (configured == null || configured.isBlank()) return null;
        try {
            Path ir = Path.of(configured).toAbsolutePath().normalize();
            Path target = Path.of(ir.toString() + ".env");
            return target.isAbsolute() && target.getFileName() != null ? target : null;
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private static String detail(Exception failure) {
        return failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
    }
}

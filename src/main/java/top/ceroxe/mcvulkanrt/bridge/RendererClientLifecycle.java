package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.multiplayer.ClientLevel;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor;
import top.ceroxe.mcvulkanrt.bridge.runtime.CompiledSectionTracker;
import top.ceroxe.mcvulkanrt.renderer.presentation.wsi.VulkanSurfaceFrameTransaction;
import top.ceroxe.mcvulkanrt.renderer.api.SubmissionRejectedException;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/** Single client/world lifecycle boundary for bridge-owned renderer staging state. */
public final class RendererClientLifecycle {
    private static MinecraftBridge installedBridge;
    private static final AtomicLong INCOMPLETE_SECTION_GENERATIONS = new AtomicLong();

    private RendererClientLifecycle() {
    }

    /** Installs the composition-root bridge before any world hooks are allowed to reset it. */
    public static synchronized void install(MinecraftBridge bridge) {
        MinecraftBridge checked = Objects.requireNonNull(bridge, "bridge");
        if (installedBridge != null && installedBridge != checked) {
            throw new IllegalStateException("a different Minecraft bridge is already installed");
        }
        installedBridge = checked;
    }

    public static void resetWorld(ClientLevel level) {
        CompactSectionRenderRegion.worldChanged(Objects.requireNonNull(level, "level"));
        VanillaMaterialExtractor.resetWorldCaches();
        MinecraftBridge bridge;
        synchronized (RendererClientLifecycle.class) {
            bridge = installedBridge;
        }
        if (bridge != null) {
            bridge.resetRendererSceneIfOpened();
        }
    }

    public static void resetClient() {
        CompactSectionRenderRegion.clientLevelCleared();
        VanillaMaterialExtractor.resetClientCaches();
        VulkanSurfaceFrameTransaction.resetClientLifecycle();
        MinecraftBridge bridge;
        synchronized (RendererClientLifecycle.class) {
            bridge = installedBridge;
            installedBridge = null;
        }
        if (bridge != null) {
            bridge.closeRenderer();
        }
    }

    /** Reserves a bridge generation at the actual vanilla compiler invocation boundary. */
    public static SectionCompilation beginSectionCompilation(int sectionX, int sectionY, int sectionZ) {
        MinecraftBridge bridge;
        synchronized (RendererClientLifecycle.class) {
            bridge = installedBridge;
        }
        if (bridge == null) {
            return null;
        }
        return new SectionCompilation(
                bridge,
                bridge.requestSectionCompilation(sectionX, sectionY, sectionZ)
        );
    }

    /** Commits only a CompileTask generation whose final CFR result was SUCCESSFUL. */
    public static CompiledSectionTracker.Outcome completeSectionCompilation(
            SectionCompilation compilation,
            SectionRenderTrace trace
    ) {
        SectionCompilation checked = Objects.requireNonNull(compilation, "compilation");
        try {
            return checked.owner.observeCompiledSection(
                    checked.ticket,
                    Objects.requireNonNull(trace, "trace")
            );
        } catch (MinecraftCompiledSectionDecoder.IncompleteSectionException incomplete) {
            long count = INCOMPLETE_SECTION_GENERATIONS.incrementAndGet();
            if ((count & (count - 1L)) == 0L) {
                MCVulkanRT.LOGGER.warn(
                        "renderer-api rejected incomplete compiled section: coordinate={}, reason={}, count={}",
                        checked.ticket.coordinate(),
                        incomplete.getMessage(),
                        count
                );
            }
            return CompiledSectionTracker.Outcome.STALE;
        }
    }

    /** Stages animation replacements without assigning a renderer revision on the tick thread. */
    public static int observeTextureGenerations(int[] vanillaTextureIds) {
        MinecraftBridge bridge;
        synchronized (RendererClientLifecycle.class) {
            bridge = installedBridge;
        }
        return bridge == null ? 0 : bridge.observeTextureGenerations(vanillaTextureIds);
    }

    public static int removeChunk(int chunkX, int chunkZ) {
        MinecraftBridge bridge;
        synchronized (RendererClientLifecycle.class) {
            bridge = installedBridge;
        }
        return bridge == null ? 0 : bridge.observeChunkRemoved(chunkX, chunkZ);
    }

    /**
     * Publishes the immutable scene facts collected for the current render-thread boundary.
     * Capacity backpressure is deliberately non-fatal: the accumulator retains the exact batch,
     * so the next LevelRenderer frame can retry without losing a section or material update.
     */
    public static synchronized boolean publishPendingScene() {
        if (installedBridge == null) {
            return false;
        }
        try {
            // -1 is the explicit no-provider/no-publication sentinel. Do not report a successful
            // frame publication when the client has not produced any scene facts yet.
            return installedBridge.publishPendingScene() >= 0L;
        } catch (SubmissionRejectedException backpressure) {
            return false;
        }
    }

    /** Couples an async compiler ticket to the exact composition-root bridge that issued it. */
    public record SectionCompilation(
            MinecraftBridge owner,
            CompiledSectionTracker.Ticket ticket
    ) {
        public SectionCompilation {
            owner = Objects.requireNonNull(owner, "owner");
            ticket = Objects.requireNonNull(ticket, "ticket");
        }
    }
}

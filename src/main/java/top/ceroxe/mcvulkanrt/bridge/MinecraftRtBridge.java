package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.SectionUpdateRenderState;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Static Mixin boundary around one renderer owner.
 *
 * <p>Mixins are deliberately kept free of scene policy. This facade also makes
 * accidental use before Fabric initialization fail immediately instead of
 * silently leaving vanilla rendering active.</p>
 */
public final class MinecraftRtBridge {
    private static final AtomicReference<RendererHost> HOST = new AtomicReference<>();

    private MinecraftRtBridge() {
    }

    public static void initialize() {
        RendererHost created = new RendererHost();
        if (!HOST.compareAndSet(null, created)) {
            created.close();
            throw new IllegalStateException("MCVulkanRT client bridge was initialized twice");
        }
    }

    public static void beginLevelTransition(ClientLevel nextLevel) {
        host().beginLevelTransition(nextLevel);
    }

    public static void endLevelTransition() {
        host().endLevelTransition();
    }

    public static void onAllChanged() {
        host().onAllChanged();
    }

    public static void scheduleSectionUpdates(
            List<SectionUpdateRenderState> updates,
            SectionCompiler compiler,
            CameraRenderState camera,
            ViewArea viewArea
    ) {
        host().scheduleSectionUpdates(
                Objects.requireNonNull(updates, "updates"),
                Objects.requireNonNull(compiler, "compiler"),
                Objects.requireNonNull(camera, "camera"),
                Objects.requireNonNull(viewArea, "viewArea")
        );
    }

    public static void invalidateSection(long sectionNode) {
        RendererHost result = HOST.get();
        if (result != null) {
            result.invalidateSection(sectionNode);
        }
    }

    public static void beginFrame() {
        host().beginFrame();
    }

    public static void submitFrame(CameraRenderState camera, int width, int height) {
        host().submitFrame(Objects.requireNonNull(camera, "camera"), width, height);
    }

    public static void presentLatestFrame(RenderTarget target) {
        host().presentLatestFrame(Objects.requireNonNull(target, "target"));
    }

    public static void close() {
        RendererHost owned = HOST.getAndSet(null);
        if (owned != null) {
            owned.close();
        }
    }

    private static RendererHost host() {
        RendererHost result = HOST.get();
        if (result == null) {
            throw new IllegalStateException("MCVulkanRT bridge is not initialized");
        }
        return result;
    }
}

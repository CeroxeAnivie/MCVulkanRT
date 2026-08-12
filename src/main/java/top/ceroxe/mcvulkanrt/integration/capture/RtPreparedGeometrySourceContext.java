package top.ceroxe.mcvulkanrt.integration.capture;

import net.minecraft.client.renderer.feature.BlockModelFeatureRenderer;
import net.minecraft.client.renderer.feature.CustomFeatureRenderer;
import net.minecraft.client.renderer.feature.FeatureRendererType;
import net.minecraft.client.renderer.feature.FlameFeatureRenderer;
import net.minecraft.client.renderer.feature.GizmoFeatureRenderer;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.feature.LeashFeatureRenderer;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.feature.MovingBlockFeatureRenderer;
import net.minecraft.client.renderer.feature.NameTagFeatureRenderer;
import net.minecraft.client.renderer.feature.QuadParticleFeatureRenderer;
import net.minecraft.client.renderer.feature.ShadowFeatureRenderer;
import net.minecraft.client.renderer.feature.ShapeOutlineFeatureRenderer;
import net.minecraft.client.renderer.feature.TextFeatureRenderer;

/** Render-thread context that freezes the real vanilla feature source onto each prepared draw. */
public final class RtPreparedGeometrySourceContext {
    private static long ownerThreadId;
    private static RtMinecraftContentSource current = RtMinecraftContentSource.UNKNOWN;

    private RtPreparedGeometrySourceContext() { }

    public static void begin(FeatureRendererType<?> type) {
        requireOwnerThread();
        current = classify(type);
    }

    public static void end() {
        requireOwnerThread();
        current = RtMinecraftContentSource.UNKNOWN;
    }

    static RtMinecraftContentSource current() {
        requireOwnerThread();
        return current;
    }

    public static void resetFrame() {
        requireOwnerThread();
        current = RtMinecraftContentSource.UNKNOWN;
    }

    private static RtMinecraftContentSource classify(FeatureRendererType<?> type) {
        if (type == ModelFeatureRenderer.TYPE) return RtMinecraftContentSource.FEATURE_MODEL;
        if (type == BlockModelFeatureRenderer.TYPE) {
            return RtMinecraftContentSource.FEATURE_BLOCK_MODEL;
        }
        if (type == ItemFeatureRenderer.TYPE) return RtMinecraftContentSource.FEATURE_ITEM;
        if (type == CustomFeatureRenderer.TYPE) return RtMinecraftContentSource.FEATURE_CUSTOM;
        if (type == TextFeatureRenderer.TYPE) return RtMinecraftContentSource.FEATURE_TEXT;
        if (type == QuadParticleFeatureRenderer.TYPE) return RtMinecraftContentSource.PARTICLE;
        if (type == FlameFeatureRenderer.TYPE) return RtMinecraftContentSource.FIRE;
        if (type == ShadowFeatureRenderer.TYPE) return RtMinecraftContentSource.SHADOW;
        if (type == ShapeOutlineFeatureRenderer.TYPE) return RtMinecraftContentSource.OUTLINE;
        if (type == NameTagFeatureRenderer.TYPE) return RtMinecraftContentSource.NAME_TAG;
        if (type == MovingBlockFeatureRenderer.TYPE) return RtMinecraftContentSource.MOVING_BLOCK;
        if (type == LeashFeatureRenderer.TYPE) return RtMinecraftContentSource.LEASH;
        if (type == GizmoFeatureRenderer.TYPE) return RtMinecraftContentSource.DEBUG_GIZMO;
        return RtMinecraftContentSource.UNKNOWN;
    }

    private static void requireOwnerThread() {
        long thread = Thread.currentThread().threadId();
        if (ownerThreadId == 0L) ownerThreadId = thread;
        if (ownerThreadId != thread) {
            throw new IllegalStateException("prepared source context crossed render threads");
        }
    }
}

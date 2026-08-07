package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.feature.FeatureRendererMap;
import net.minecraft.client.renderer.feature.ShapeOutlineFeatureRenderer;
import net.minecraft.client.renderer.feature.phase.FeatureRenderPhase;
import net.minecraft.client.renderer.feature.submit.SubmitNode;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import top.ceroxe.mcvulkanrt.integration.presentation.RtPostWorldPresentationFrame;
import top.ceroxe.mcvulkanrt.integration.presentation.RtPreparedFeatureGroup;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Restores the vanilla display-space phases that an RT color composition necessarily overwrites.
 * World geometry phases are deliberately absent: replaying them would turn the vanilla renderer
 * into a hidden fallback and double-render particles, actors, fluids, or breaking overlays.
 */
@Mixin(FeatureRenderDispatcher.PreparedFrame.class)
abstract class FeaturePreparedFrameMixin implements RtPostWorldPresentationFrame {
    @Shadow private @Nullable FeatureFrameContext context;
    @Shadow private @Nullable SubmitNodeStorage submitNodeStorage;
    @Shadow @Final private FeatureRenderDispatcher this$0;
    @Shadow @Final private List<SubmitNode> allSubmits;
    @Shadow @Final private Map<FeatureRenderPhase<?>, List<?>> groupsByPhase;

    @Shadow
    private void executePhase(FeatureRenderPhase<?> phase, FeatureFrameContext context) {
        throw new AssertionError("Mixin shadow");
    }

    @Override
    public void mcvulkanrt$replayPostWorldPresentation() {
        FeatureFrameContext frameContext = Objects.requireNonNull(context, "Frame not in use");
        SubmitNodeStorage storage = Objects.requireNonNull(submitNodeStorage, "Frame not in use");
        for (SubmitNodeCollection collection : storage.getSubmitsPerOrder().values()) {
            executePhase(collection.seeThroughNameTags, frameContext);
            executePhase(collection.nameTags, frameContext);
            executePhase(collection.texts, frameContext);
            executePhase(collection.shapeOutlines, frameContext);
            executePhase(collection.gizmos, frameContext);
        }

        // afterTerrain also carries RT-owned particle groups. Filter at PreparedGroup execution so
        // translucent block outlines retain their exact vanilla depth lane without duplicating
        // particles over the composed RT image.
        FeatureRendererMap featureRenderers =
                ((FeatureRenderDispatcherAccessor) this$0).mcvulkanrt$featureRenderers();
        for (SubmitNodeCollection collection : storage.getSubmitsPerOrder().values()) {
            for (Object group : groupsByPhase.getOrDefault(collection.afterTerrain, List.of())) {
                RtPreparedFeatureGroup prepared = (RtPreparedFeatureGroup) group;
                if (prepared.mcvulkanrt$featureType() == ShapeOutlineFeatureRenderer.TYPE) {
                    prepared.mcvulkanrt$execute(frameContext, featureRenderers, allSubmits);
                }
            }
        }
    }
}

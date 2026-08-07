package top.ceroxe.mcvulkanrt.integration.presentation;

import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.FeatureRendererMap;
import net.minecraft.client.renderer.feature.FeatureRendererType;
import net.minecraft.client.renderer.feature.submit.SubmitNode;

import java.util.List;

/** Narrow duck interface for replaying one already-prepared vanilla feature group. */
public interface RtPreparedFeatureGroup {
    FeatureRendererType<?> mcvulkanrt$featureType();

    void mcvulkanrt$execute(
            FeatureFrameContext context,
            FeatureRendererMap featureRenderers,
            List<SubmitNode> submits
    );
}

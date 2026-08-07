package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.FeatureRendererMap;
import net.minecraft.client.renderer.feature.FeatureRendererType;
import net.minecraft.client.renderer.feature.submit.SubmitNode;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import top.ceroxe.mcvulkanrt.integration.presentation.RtPreparedFeatureGroup;

import java.util.List;

/** Filters the mixed after-terrain phase while the post-RT presentation replay is active. */
@Mixin(targets = "net.minecraft.client.renderer.feature.FeatureRenderDispatcher$PreparedGroup")
abstract class FeaturePreparedGroupMixin implements RtPreparedFeatureGroup {
    @Shadow @Final private FeatureRendererType<?> featureType;

    @Shadow
    public abstract void execute(
            FeatureFrameContext context,
            FeatureRendererMap featureRenderers,
            List<SubmitNode> submits
    );

    @Override
    public FeatureRendererType<?> mcvulkanrt$featureType() {
        return featureType;
    }

    @Override
    public void mcvulkanrt$execute(
            FeatureFrameContext context,
            FeatureRendererMap featureRenderers,
            List<SubmitNode> submits
    ) {
        execute(context, featureRenderers, submits);
    }
}

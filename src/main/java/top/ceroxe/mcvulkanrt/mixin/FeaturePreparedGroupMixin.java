package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.FeatureRendererMap;
import net.minecraft.client.renderer.feature.FeatureRendererType;
import net.minecraft.client.renderer.feature.submit.SubmitNode;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.presentation.RtPreparedFeatureGroup;
import top.ceroxe.mcvulkanrt.integration.capture.RtPreparedGeometrySourceContext;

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

    @Inject(method = "prepare", at = @At("HEAD"))
    private void mcvulkanrt$beginSource(
            FeatureFrameContext context,
            FeatureRendererMap featureRenderers,
            List<SubmitNode> submits,
            CallbackInfo callback
    ) {
        RtPreparedGeometrySourceContext.begin(featureType);
    }

    @Inject(method = "prepare", at = @At("RETURN"))
    private void mcvulkanrt$endSource(
            FeatureFrameContext context,
            FeatureRendererMap featureRenderers,
            List<SubmitNode> submits,
            CallbackInfo callback
    ) {
        RtPreparedGeometrySourceContext.end();
    }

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
        RtPreparedGeometrySourceContext.begin(featureType);
        try {
            execute(context, featureRenderers, submits);
        } finally {
            RtPreparedGeometrySourceContext.end();
        }
    }
}

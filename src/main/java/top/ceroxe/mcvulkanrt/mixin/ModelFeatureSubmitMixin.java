package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.actor.MinecraftActorModelCapture;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorModelOwnerKind;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorModelSubmissionIdentityCarrier;

/** Captures the creator's primitive owner before a vanilla submit leaves its renderer callback. */
@Mixin(ModelFeatureRenderer.Submit.class)
abstract class ModelFeatureSubmitMixin implements RtActorModelSubmissionIdentityCarrier {
    @Unique private RtActorModelOwnerKind mcvulkanrt$ownerKind;
    @Unique private long mcvulkanrt$ownerKey = Long.MIN_VALUE;
    @Unique private int mcvulkanrt$outlineColor;
    @Unique private boolean mcvulkanrt$syntheticOutline;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void mcvulkanrt$afterConstruct(
            RenderType renderType,
            PoseStack.Pose pose,
            Model<?> model,
            Object state,
            int lightCoords,
            int overlayCoords,
            int tintedColor,
            TextureAtlasSprite sprite,
            PoseStack.Pose sheetedDecalPose,
            CallbackInfo callback
    ) {
        MinecraftActorModelCapture.attachSubmissionMetadata(
                this, state, renderType, sheetedDecalPose
        );
    }

    @Override
    public void mcvulkanrt$setActorModelOwner(RtActorModelOwnerKind kind, long ownerKey) {
        if (kind == null || (kind == RtActorModelOwnerKind.ENTITY
                && (ownerKey < 0L || ownerKey > Integer.MAX_VALUE))) {
            throw new IllegalArgumentException("invalid actor model owner");
        }
        mcvulkanrt$ownerKind = kind;
        mcvulkanrt$ownerKey = ownerKey;
    }

    @Override
    public RtActorModelOwnerKind mcvulkanrt$actorModelOwnerKind() {
        return mcvulkanrt$ownerKind;
    }

    @Override
    public long mcvulkanrt$actorModelOwnerKey() {
        return mcvulkanrt$ownerKey;
    }

    @Override
    public void mcvulkanrt$setActorOutlineMetadata(
            int outlineColor,
            boolean syntheticOutline
    ) {
        mcvulkanrt$outlineColor = outlineColor;
        mcvulkanrt$syntheticOutline = syntheticOutline;
    }

    @Override
    public int mcvulkanrt$actorOutlineColor() {
        return mcvulkanrt$outlineColor;
    }

    @Override
    public boolean mcvulkanrt$isSyntheticActorOutline() {
        return mcvulkanrt$syntheticOutline;
    }
}

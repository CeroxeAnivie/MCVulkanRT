package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.level.GameType;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.lighting.EmissionMaterials;
import top.ceroxe.mcvulkanrt.lighting.HeldItemLights;

/** Prepare native hand submissions once, before world lighting; draw them at MC's normal hand stage. */
@Mixin(GameRenderer.class)
abstract class HeldLightFrameMixin {
    @Shadow @Final private Minecraft minecraft;
    @Shadow @Final private ItemInHandRenderer itemInHandRenderer;
    @Shadow @Final private SubmitNodeStorage handAndScreenSubmitNodeStorage;
    @Shadow @Final private GameRenderState gameRenderState;
    @Shadow protected abstract void bobHurt(CameraRenderState camera, PoseStack pose);
    @Shadow protected abstract void bobView(CameraRenderState camera, PoseStack pose);
    @Unique private boolean mcvulkanrt$handsPrepared;
    @Unique private final SubmitNodeStorage mcvulkanrt$hiddenHands = new SubmitNodeStorage();

    @Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V"))
    private void prepareHands(DeltaTracker delta, CallbackInfo ci) {
        var camera = gameRenderState.levelRenderState.cameraRenderState;
        HeldItemLights.begin(camera);
        mcvulkanrt$handsPrepared = false;
        if (Boolean.getBoolean("mcvulkanrt.disabled") || !gameRenderState.optionsRenderState.cameraType.isFirstPerson()
                || camera.isPanoramicMode || camera.entityRenderState.isSleeping
                || minecraft.gameMode.getPlayerMode() == GameType.SPECTATOR) return;
        var player = minecraft.player;
        if (EmissionMaterials.item(player.getMainHandItem(), player).level() == 0
                && EmissionMaterials.item(player.getOffhandItem(), player).level() == 0) return;
        var pose = new PoseStack();
        pose.mulPose(camera.viewRotationMatrix.invert(new Matrix4f()));
        bobHurt(camera, pose);
        if (gameRenderState.optionsRenderState.bobView) bobView(camera, pose);
        boolean hidden = gameRenderState.guiRenderState.isHudHidden;
        var submits = hidden ? mcvulkanrt$hiddenHands : handAndScreenSubmitNodeStorage;
        itemInHandRenderer.submitHandsWithItems(delta.getGameTimeDeltaPartialTick(!minecraft.level.tickRateManager().isEntityFrozen(player)),
                pose, submits, player, minecraft.getEntityRenderDispatcher().getPackedLightCoords(player,
                        delta.getGameTimeDeltaPartialTick(!minecraft.level.tickRateManager().isEntityFrozen(player))));
        if (hidden) submits.getSubmitsPerOrder().clear();
        else mcvulkanrt$handsPrepared = true;
    }

    @Redirect(method = "renderItemInHand", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/ItemInHandRenderer;submitHandsWithItems(FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/player/LocalPlayer;I)V"))
    private void reuseHands(ItemInHandRenderer renderer, float partial, PoseStack pose, SubmitNodeCollector submits, LocalPlayer player, int light) {
        if (!mcvulkanrt$handsPrepared) renderer.submitHandsWithItems(partial, pose, submits, player, light);
        mcvulkanrt$handsPrepared = false;
    }
}

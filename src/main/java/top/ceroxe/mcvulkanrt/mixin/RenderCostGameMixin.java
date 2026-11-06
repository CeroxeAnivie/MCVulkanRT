package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.diagnostics.RenderCosts;
import top.ceroxe.mcvulkanrt.diagnostics.GlCosts;

@Mixin(GameRenderer.class)
abstract class RenderCostGameMixin {
    @Inject(method="extract",at=@At("HEAD"))
    private void clearPreviousEntityStates(CallbackInfo ci) { top.ceroxe.mcvulkanrt.lighting.EntityLightStates.clear(); }
    @Unique private RenderCosts.Scope mcvulkanrt$costGame,mcvulkanrt$costLevel,mcvulkanrt$costHand;
    @Unique private GlCosts.Span mcvulkanrt$gpuGame,mcvulkanrt$gpuLevel;
    @Inject(method="render",at=@At("HEAD"))
    private void costGameBegin(CallbackInfo ci) {if(RenderCosts.AVAILABLE) {mcvulkanrt$costGame=RenderCosts.begin(RenderCosts.Stage.GAME_RENDER);mcvulkanrt$gpuGame=GlCosts.begin(0);}}
    @Inject(method="render",at=@At("RETURN"))
    private void costGameEnd(CallbackInfo ci) {
        top.ceroxe.mcvulkanrt.lighting.EntityLightStates.clear();
        if(RenderCosts.AVAILABLE) {mcvulkanrt$gpuGame.close();mcvulkanrt$costGame.close();}
    }
    @Inject(method="renderLevel",at=@At("HEAD"))
    private void costLevelBegin(CallbackInfo ci) {if(RenderCosts.AVAILABLE) {mcvulkanrt$costLevel=RenderCosts.begin(RenderCosts.Stage.LEVEL_RENDER);mcvulkanrt$gpuLevel=GlCosts.begin(1);}}
    @Inject(method="renderLevel",at=@At("RETURN"))
    private void costLevelEnd(CallbackInfo ci) {if(RenderCosts.AVAILABLE) {mcvulkanrt$gpuLevel.close();mcvulkanrt$costLevel.close();}}
    @Inject(method="renderItemInHand",at=@At("HEAD"))
    private void costHandBegin(CallbackInfo ci) {if(RenderCosts.AVAILABLE) mcvulkanrt$costHand=RenderCosts.begin(RenderCosts.Stage.HAND_RENDER);}
    @Inject(method="renderItemInHand",at=@At("RETURN"))
    private void costHandEnd(CallbackInfo ci) {if(RenderCosts.AVAILABLE) mcvulkanrt$costHand.close();}
}

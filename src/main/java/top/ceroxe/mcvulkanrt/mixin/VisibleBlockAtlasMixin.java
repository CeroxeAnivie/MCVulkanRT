package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.BlockAtlas;
import top.ceroxe.mcvulkanrt.bridge.SpriteAnimation;
import top.ceroxe.mcvulkanrt.bridge.SpritePixels;
import top.ceroxe.mcvulkanrt.bridge.VisibleBlockAnimations;

@Mixin(TextureAtlas.class)
abstract class VisibleBlockAtlasMixin implements VisibleBlockAnimations.Atlas {
    @Shadow private List<TextureAtlasSprite> sprites;
    @Shadow private List<SpriteContents.AnimationState> animatedTexturesStates;
    @Unique private final Map<SpriteAnimation, Long> mcvulkanrt$uploaded = new IdentityHashMap<>();
    @Unique private boolean mcvulkanrt$registered;
    @Unique private final Map<SpriteAnimation, Long> mcvulkanrt$pending = new IdentityHashMap<>();
    @Unique private final List<SpriteContents.AnimationState> mcvulkanrt$selection = new ArrayList<>();
    @Unique private boolean mcvulkanrt$deferredUploads;
    @Unique private boolean mcvulkanrt$demandAll;
    @Unique private @Nullable List<SpriteContents.AnimationState> mcvulkanrt$activeUpload;

    @Invoker("uploadAnimationFrames") protected abstract void mcvulkanrt$uploadAnimations();

    @Inject(method = "clearTextureData", at = @At("HEAD"))
    private void resetAnimationDemand(CallbackInfo ci) {
        mcvulkanrt$pending.clear();
        mcvulkanrt$uploaded.clear();
        mcvulkanrt$selection.clear();
        mcvulkanrt$registered = false;
        mcvulkanrt$deferredUploads = false;
        mcvulkanrt$demandAll = false;
    }

    @WrapOperation(method = "cycleAnimationFrames", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/texture/TextureAtlas;uploadAnimationFrames()V"))
    private void scheduleAtlasUpload(TextureAtlas texture, Operation<Void> upload) {
        if (BlockAtlas.TEXTURE_LOCATION.equals(texture.location())) {
            if (VisibleBlockAnimations.enabled()) {
                mcvulkanrt$deferredUploads = true;
                return;
            }
            if (mcvulkanrt$deferredUploads) {
                mcvulkanrt$flushDemand();
                return;
            }
        }
        upload.call(texture);
    }

    @ModifyExpressionValue(method = "uploadAnimationFrames", at = @At(value = "FIELD", target =
            "Lnet/minecraft/client/renderer/texture/TextureAtlas;animatedTexturesStates:Ljava/util/List;"), require = 2, allow = 2)
    private List<SpriteContents.AnimationState> uploadSelectedStates(List<SpriteContents.AnimationState> all) {
        return mcvulkanrt$activeUpload != null ? mcvulkanrt$activeUpload : all;
    }

    @Override public void mcvulkanrt$demand(SpriteAnimation animation) {
        mcvulkanrt$registerAnimations();
        // Models cached across a reload may still carry the retired animation state.
        if (!mcvulkanrt$uploaded.containsKey(animation)) {
            mcvulkanrt$demandAll = true;
            return;
        }
        // Resolve the revision at upload. A texture tick may occur between extraction and submission.
        mcvulkanrt$pending.putIfAbsent(animation, 0L);
    }

    @Unique private void mcvulkanrt$registerAnimations() {
        if (mcvulkanrt$registered) return;
        for (var sprite : sprites) {
            var animation = ((SpritePixels) sprite.contents()).mcvulkanrt$animation();
            if (animation != null) mcvulkanrt$uploaded.put(animation, null);
        }
        mcvulkanrt$registered = true;
    }

    @Override public void mcvulkanrt$demandAll() { mcvulkanrt$demandAll = true; }

    @Override public void mcvulkanrt$flushDemand() {
        if (!VisibleBlockAnimations.enabled()) {
            if (mcvulkanrt$deferredUploads) {
                for (var state : animatedTexturesStates) ((VisibleBlockAnimations.State) state).mcvulkanrt$redraw();
                mcvulkanrt$uploadAnimations();
                mcvulkanrt$deferredUploads = false;
                mcvulkanrt$uploaded.clear();
                mcvulkanrt$registered = false;
            }
            mcvulkanrt$pending.clear();
            mcvulkanrt$demandAll = false;
            return;
        }
        mcvulkanrt$deferredUploads = true;
        if (mcvulkanrt$demandAll) {
            mcvulkanrt$registerAnimations();
            for (var animation : mcvulkanrt$uploaded.keySet()) mcvulkanrt$pending.putIfAbsent(animation, 0L);
        }
        for (var demand : mcvulkanrt$pending.entrySet()) {
            var animation = demand.getKey();
            long revision = animation.revision();
            demand.setValue(revision);
            var last = mcvulkanrt$uploaded.get(animation);
            if (last != null && last == revision) continue;
            ((VisibleBlockAnimations.State) animation.clock()).mcvulkanrt$redraw();
            mcvulkanrt$selection.add((SpriteContents.AnimationState) animation.clock());
        }
        if (!mcvulkanrt$selection.isEmpty()) {
            mcvulkanrt$activeUpload = mcvulkanrt$selection;
            try {
                mcvulkanrt$uploadAnimations();
                mcvulkanrt$uploaded.putAll(mcvulkanrt$pending);
            } finally {
                mcvulkanrt$activeUpload = null;
                mcvulkanrt$selection.clear();
            }
        }
        mcvulkanrt$pending.clear();
        mcvulkanrt$demandAll = false;
    }
}

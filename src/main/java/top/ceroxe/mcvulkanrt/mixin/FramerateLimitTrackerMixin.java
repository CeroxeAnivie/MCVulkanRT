package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.platform.FramerateLimitTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = FramerateLimitTracker.class, remap = false)
public abstract class FramerateLimitTrackerMixin {
    private static final String SMOKE_FRAME_LIMIT_OVERRIDE_PROPERTY =
            "mcvulkanrt.smoke.frameLimitOverride";
    private static final String FRAME_LIMIT_OVERRIDE_PROPERTY =
            "mcvulkanrt.frameLimitOverride";
    private static final int MAX_REASONABLE_FRAME_LIMIT = 1_000_000;

    @Inject(method = "getFramerateLimit()I", at = @At("HEAD"), cancellable = true, remap = false)
    private void mcvulkanrt$getFramerateLimit(CallbackInfoReturnable<Integer> callbackInfo) {
        int override = frameLimitOverride();
        if (override > 0) {
            callbackInfo.setReturnValue(override);
        }
    }

    private static int frameLimitOverride() {
        int smokeOverride = positiveFrameLimit(System.getProperty(SMOKE_FRAME_LIMIT_OVERRIDE_PROPERTY));
        if (smokeOverride > 0) {
            return smokeOverride;
        }
        return positiveFrameLimit(System.getProperty(FRAME_LIMIT_OVERRIDE_PROPERTY));
    }

    private static int positiveFrameLimit(String value) {
        if (value == null || value.isBlank()) {
            return 0;
        }
        try {
            int parsed = Integer.parseInt(value.trim());
            if (parsed <= 0) {
                return 0;
            }
            return Math.min(parsed, MAX_REASONABLE_FRAME_LIMIT);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}

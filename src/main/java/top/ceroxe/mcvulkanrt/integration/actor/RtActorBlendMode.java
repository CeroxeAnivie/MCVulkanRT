package top.ceroxe.mcvulkanrt.integration.actor;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.platform.BlendFactor;

import java.util.Optional;

/** Exact classification of vanilla blend equations before any public-API capability decision. */
public enum RtActorBlendMode {
    OPAQUE,
    TRANSLUCENT,
    PREMULTIPLIED_ALPHA,
    ADDITIVE,
    LIGHTNING,
    OVERLAY,
    OUTLINE_BLIT,
    INVERT,
    GLINT,
    MULTIPLY,
    UNSUPPORTED;

    private static final BlendFunction MULTIPLY_FUNCTION = new BlendFunction(
            BlendFactor.DST_COLOR,
            BlendFactor.SRC_COLOR,
            BlendFactor.ONE,
            BlendFactor.ZERO
    );

    static RtActorBlendMode classify(Optional<BlendFunction> function) {
        if (function == null || function.isEmpty()) return OPAQUE;
        BlendFunction value = function.get();
        if (BlendFunction.TRANSLUCENT.equals(value)) return TRANSLUCENT;
        if (BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA.equals(value)) {
            return PREMULTIPLIED_ALPHA;
        }
        if (BlendFunction.ADDITIVE.equals(value)) return ADDITIVE;
        if (BlendFunction.LIGHTNING.equals(value)) return LIGHTNING;
        if (BlendFunction.OVERLAY.equals(value)) return OVERLAY;
        if (BlendFunction.ENTITY_OUTLINE_BLIT.equals(value)) return OUTLINE_BLIT;
        if (BlendFunction.INVERT.equals(value)) return INVERT;
        if (BlendFunction.GLINT.equals(value)) return GLINT;
        if (MULTIPLY_FUNCTION.equals(value)) return MULTIPLY;
        return UNSUPPORTED;
    }
}

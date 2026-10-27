package top.ceroxe.mcvulkanrt.lighting;

import com.mojang.math.Transformation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.blockentity.AbstractSignRenderer;
import net.minecraft.client.renderer.blockentity.HangingSignRenderer;
import net.minecraft.client.renderer.blockentity.StandingSignRenderer;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import org.joml.Vector3f;

/** Borrow native front/back text transforms, so wall, standing and hanging signs stay aligned. */
final class SignLights {
    private SignLights() {}
    static void capture(SignBlockEntity sign, DynamicLightBuffer lights) {
        var state=sign.getBlockState();
        var transforms=state.getBlock() instanceof WallHangingSignBlock
                ? HangingSignRenderer.TRANSFORMATIONS.wallTransformation(state.getValue(WallHangingSignBlock.FACING))
                : state.getBlock() instanceof CeilingHangingSignBlock
                ? HangingSignRenderer.TRANSFORMATIONS.freeTransformations(state.getValue(CeilingHangingSignBlock.ROTATION))
                : state.getBlock() instanceof WallSignBlock
                ? StandingSignRenderer.TRANSFORMATIONS.wallTransformation(state.getValue(WallSignBlock.FACING))
                : StandingSignRenderer.TRANSFORMATIONS.freeTransformations(state.getValue(StandingSignBlock.ROTATION));
        capture(sign,sign.getFrontText(),transforms.frontText(),true,lights);
        capture(sign,sign.getBackText(),transforms.backText(),false,lights);
    }
    private static void capture(SignBlockEntity sign, SignText text, Transformation transform, boolean front, DynamicLightBuffer lights) {
        boolean visible=false;
        if(text.hasGlowingText()) for(var line:text.getMessages(Minecraft.getInstance().isTextFilteringEnabled()))
            if(!line.getString().isBlank()) { visible=true; break; }
        int color=text.getColor()==DyeColor.BLACK ? AbstractSignRenderer.getDarkColor(text)&0xffffff : text.getColor().getTextColor();
        var p=transform.getMatrix().transformPosition(new Vector3f(0,-4,1));
        var origin=sign.getBlockPos();
        // Fullbright text has no native emitted-light level. Eight is an explicit visual calibration,
        // not a claim that Minecraft assigns a physical power or block emission to glowing ink.
        lights.addChanging(new DynamicLightBuffer.Source(sign,front),origin.getX()+p.x,origin.getY()+p.y,origin.getZ()+p.z,
                visible?8:0,color,.01f);
    }
}

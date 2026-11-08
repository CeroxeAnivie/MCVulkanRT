package top.ceroxe.mcvulkanrt.mixin;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import top.ceroxe.mcvulkanrt.bridge.OffscreenTerrain;

/** Reuse the exact same native RenderRegionCache and scheduling path as visible sections. */
@Mixin(LevelExtractor.class)
abstract class OffscreenCompileCandidatesMixin {
    @Shadow private ClientLevel level;
    @Shadow private SectionUpdateTracker sectionUpdateTracker;

    @Redirect(method="extract",at=@At(value="INVOKE",target="Lnet/minecraft/client/renderer/LevelRenderer;visibleSections()Lit/unimi/dsi/fastutil/objects/ObjectArrayList;"))
    private ObjectArrayList<RenderSection> candidates(LevelRenderer renderer) {
        return OffscreenTerrain.compilationCandidates(renderer.visibleSections(),level,sectionUpdateTracker);
    }
}

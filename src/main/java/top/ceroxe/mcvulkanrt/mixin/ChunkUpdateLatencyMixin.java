package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.ArrayList;
import net.minecraft.client.PrioritizeChunkUpdates;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.RenderSettings;
import top.ceroxe.mcvulkanrt.terrain.ChunkUpdateDeadline;
import top.ceroxe.mcvulkanrt.terrain.ChunkUpdateLatency;

@Mixin(LevelRenderer.class)
abstract class ChunkUpdateLatencyMixin {
    @Shadow private SectionRenderDispatcher sectionRenderDispatcher;
    @Shadow protected abstract void compileSections(CameraRenderState camera);
    @Shadow protected abstract void scheduleTranslucentSectionResort(Vec3 camera);

    @Unique private ChunkUpdateLatency mcvulkanrt$latency = ChunkUpdateLatency.VANILLA;
    @Unique private final ArrayList<Runnable> mcvulkanrt$lateUpdates = new ArrayList<>();

    @Inject(method = "render", at = @At(value = "INVOKE", shift = At.Shift.AFTER, target =
            "Lnet/minecraft/client/renderer/LevelRenderer;repositionCamera(Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"))
    private void startDeadlineBuilds(CallbackInfo ci, @Local(argsOnly = true) CameraRenderState camera) {
        mcvulkanrt$latency = RenderSettings.chunkUpdateLatency();
        if (!mcvulkanrt$latency.hasFrameDeadline()) return;
        compileSections(camera);
        if (mcvulkanrt$latency == ChunkUpdateLatency.IMMEDIATE) {
            ((ChunkUpdateDeadline.Dispatcher) sectionRenderDispatcher).mcvulkanrt$finishDeadlineBuilds();
        }
    }

    @WrapOperation(method = "render", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/LevelRenderer;compileSections(Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"))
    private void finishFrameBuilds(LevelRenderer renderer, CameraRenderState camera, Operation<Void> vanilla) {
        if (!mcvulkanrt$latency.hasFrameDeadline()) {
            vanilla.call(renderer, camera);
            return;
        }
        if (mcvulkanrt$latency == ChunkUpdateLatency.SOON) {
            ((ChunkUpdateDeadline.Dispatcher) sectionRenderDispatcher).mcvulkanrt$finishDeadlineBuilds();
        }
        for (var build : mcvulkanrt$lateUpdates) build.run();
        mcvulkanrt$lateUpdates.clear();
        scheduleTranslucentSectionResort(camera.pos);
    }

    @ModifyExpressionValue(method = "compileSections", at = @At(value = "FIELD", target =
            "Lnet/minecraft/client/renderer/state/OptionsRenderState;prioritizeChunkUpdates:Lnet/minecraft/client/PrioritizeChunkUpdates;"))
    private PrioritizeChunkUpdates choosePriority(PrioritizeChunkUpdates vanilla) {
        return mcvulkanrt$latency.hasFrameDeadline() ? PrioritizeChunkUpdates.NEARBY : vanilla;
    }

    @WrapOperation(method = "compileSections", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;compileSync(Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;)V"))
    private void chooseBuildLatency(RenderSection section, RenderSectionRegion region, Operation<Void> compile) {
        switch (mcvulkanrt$latency) {
            case VANILLA -> compile.call(section, region);
            case DEFERRED -> section.compileAsync(region);
            case IMMEDIATE, SOON -> ((ChunkUpdateDeadline.Dispatcher) sectionRenderDispatcher)
                    .mcvulkanrt$scheduleDeadlineBuild(section, region);
        }
    }

    @WrapOperation(method = "compileSections", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;compileAsync(Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;)V"))
    private void keepBackgroundBuildsAtFrameEnd(RenderSection section, RenderSectionRegion region, Operation<Void> compile) {
        if (mcvulkanrt$latency.hasFrameDeadline()) mcvulkanrt$lateUpdates.add(() -> section.compileAsync(region));
        else compile.call(section, region);
    }

    @WrapOperation(method = "compileSections", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/LevelRenderer;scheduleTranslucentSectionResort(Lnet/minecraft/world/phys/Vec3;)V"))
    private void keepResortsAtFrameEnd(LevelRenderer renderer, Vec3 camera, Operation<Void> schedule) {
        if (!mcvulkanrt$latency.hasFrameDeadline()) schedule.call(renderer, camera);
    }

}

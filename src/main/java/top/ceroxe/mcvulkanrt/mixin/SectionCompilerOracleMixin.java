package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;
import top.ceroxe.mcvulkanrt.bridge.LiveVanillaSectionTraceCapture;
import top.ceroxe.mcvulkanrt.bridge.ChunkSectionExtractor;
import top.ceroxe.mcvulkanrt.mixin.accessor.FluidRendererAccessor;

import java.util.EnumMap;
import java.util.function.Consumer;

/**
 * Opt-in owner observation at the final SectionCompiler emission boundaries.
 *
 * <p>The lower priority is part of the compatibility contract. Fabric Renderer
 * API first replaces vanilla block tessellation, then this mixin observes the
 * two stable public API calls in the merged bytecode. It wraps the consumer
 * passed to {@code Renderer.quadEmitter} and therefore receives each mutable
 * quad after Fabric transforms but immediately before the original consumer
 * writes it to the layer builder. The AltModel call is wrapped only to bind the
 * exact source block owner for that emission interval.</p>
 *
 * <p>Both Fabric injection points are optional so the same mixin retains the
 * vanilla and fluid capture paths when Fabric Renderer API is absent. The
 * mixin configuration plugin omits this class entirely when Oracle observation
 * is disabled, leaving no per-block observer branch in production bytecode.</p>
 */
@Mixin(targets = "net.minecraft.client.renderer.chunk.SectionCompiler", priority = 900, remap = false)
public abstract class SectionCompilerOracleMixin {
    @Shadow @Final private boolean cutoutLeaves;

    @ModifyArg(
            method = "*",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/fabricmc/fabric/api/client/renderer/v1/Renderer;quadEmitter(Ljava/util/function/Consumer;)Lnet/fabricmc/fabric/api/client/renderer/v1/mesh/QuadEmitter;"
            ),
            index = 0,
            require = 0,
            remap = false
    )
    private Consumer<?> mcvulkanrt$observeFinalFabricConsumer(Consumer<?> consumer) {
        return LiveVanillaSectionTraceCapture.wrapFabricConsumer(consumer);
    }

    @WrapOperation(
            method = "*",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/fabricmc/fabric/api/client/renderer/v1/render/AltModelBlockRenderer;tesselateBlock(Lnet/fabricmc/fabric/api/client/renderer/v1/mesh/QuadEmitter;FFFLnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)V"
            ),
            require = 0,
            remap = false
    )
    private void mcvulkanrt$bindFabricBlockOwner(
            @Coerce Object renderer,
            @Coerce Object output,
            float x,
            float y,
            float z,
            BlockAndTintGetter level,
            BlockPos position,
            BlockState state,
            BlockStateModel model,
            long seed,
            Operation<Void> original
    ) {
        int localX = floorLocal(x);
        int localY = floorLocal(y);
        int localZ = floorLocal(z);
        int blockStateId = Block.getId(state);
        LiveVanillaSectionTraceCapture.bindBlockOwner(localX, localY, localZ, blockStateId);
        try {
            original.call(renderer, output, x, y, z, level, position, state, model, seed);
        } finally {
            LiveVanillaSectionTraceCapture.clearBlockOwner();
        }
    }

    @WrapOperation(
            method = "compile",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/block/ModelBlockRenderer;tesselateBlock(Lnet/minecraft/client/renderer/block/BlockQuadOutput;FFFLnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)V"
            ),
            require = 0,
            remap = false
    )
    private void mcvulkanrt$captureVanillaBlock(
            ModelBlockRenderer renderer,
            BlockQuadOutput output,
            float x,
            float y,
            float z,
            BlockAndTintGetter level,
            BlockPos position,
            BlockState state,
            BlockStateModel model,
            long seed,
            Operation<Void> original
    ) {
        int localX = floorLocal(x);
        int localY = floorLocal(y);
        int localZ = floorLocal(z);
        int blockStateId = Block.getId(state);
        ChunkSectionLayer forcedLayer = ModelBlockRenderer.forceOpaque(this.cutoutLeaves, state)
                ? ChunkSectionLayer.SOLID
                : null;
        BlockQuadOutput capturing = (offsetX, offsetY, offsetZ, quad, instance) -> {
            LiveVanillaSectionTraceCapture.recordBlock(
                    localX,
                    localY,
                    localZ,
                    blockStateId,
                    forcedLayer != null ? forcedLayer : quad.materialInfo().layer(),
                    quad,
                    instance,
                    offsetX,
                    offsetY,
                    offsetZ
            );
            output.put(offsetX, offsetY, offsetZ, quad, instance);
        };
        LiveVanillaSectionTraceCapture.bindBlockOwner(localX, localY, localZ, blockStateId);
        try {
            original.call(renderer, capturing, x, y, z, level, position, state, model, seed);
        } finally {
            LiveVanillaSectionTraceCapture.clearBlockOwner();
        }
    }

    @Redirect(
            method = "compile",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/block/FluidRenderer;tesselate(Lnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/client/renderer/block/FluidRenderer$Output;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;)V"
            ),
            remap = false
    )
    private void mcvulkanrt$captureFluid(
            FluidRenderer renderer,
            BlockAndTintGetter level,
            BlockPos position,
            FluidRenderer.Output output,
            BlockState state,
            FluidState fluidState
    ) {
        if (!LiveVanillaSectionTraceCapture.active()) {
            renderer.tesselate(level, position, output, state, fluidState);
            return;
        }
        FluidModel model = ((FluidRendererAccessor) renderer).mcvulkanrt$getFluidModels().get(fluidState);
        net.minecraft.world.phys.Vec3 flow = fluidState.getFlow(level, position);
        int tintArgb = model.tintSource() == null
                ? 0xffff_ffff
                : model.tintSource().colorInWorld(state, level, position) | 0xff00_0000;
        EnumMap<ChunkSectionLayer, VertexConsumer> consumers = new EnumMap<>(ChunkSectionLayer.class);
        FluidRenderer.Output capturing = layer -> consumers.computeIfAbsent(
                layer,
                requestedLayer -> LiveVanillaSectionTraceCapture.wrapFluid(
                        output.getBuilder(requestedLayer), position, Block.getId(state), requestedLayer, model,
                        ChunkSectionExtractor.fluidTypeFamilyId(fluidState.getType()),
                        fluidState.getAmount(),
                        ChunkSectionExtractor.quantizeFluidFlow(flow == null ? 0.0D : flow.x),
                        ChunkSectionExtractor.quantizeFluidFlow(flow == null ? 0.0D : flow.z),
                        tintArgb
                )
        );
        renderer.tesselate(level, position, capturing, state, fluidState);
    }

    private static int floorLocal(float value) {
        int coordinate = (int) Math.floor(value);
        if (coordinate < 0 || coordinate >= 16) {
            throw new IllegalArgumentException("section-local block coordinate outside [0, 15]: " + value);
        }
        return coordinate;
    }
}

package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import top.ceroxe.mcvulkanrt.bridge.BiomeZoomCache;

@Mixin(BiomeManager.class)
abstract class BiomeZoomMixin {
    @Shadow @Final private BiomeManager.NoiseBiomeSource noiseBiomeSource;
    @Shadow @Final private long biomeZoomSeed;

    /**
     * @author MCVulkanRT
     * @reason Reuse exact zoom lattice work across local queries on chunk workers.
     */
    @Overwrite
    public Holder<Biome> getBiome(BlockPos position) {
        return BiomeZoomCache.sample(noiseBiomeSource, biomeZoomSeed, position.getX(), position.getY(), position.getZ());
    }
}

package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.monster.Guardian;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import top.ceroxe.mcvulkanrt.RenderSettings;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.mcvulkanrt.terrain.TerrainVisibility;

@Mixin(LevelExtractor.class)
abstract class EntityOcclusionMixin {
    @Shadow @Final private Minecraft minecraft;
    @Shadow @Final private LevelRenderer levelRenderer;
    @Unique private final BlockPos.MutableBlockPos mcvulkanrt$sectionOrigin = new BlockPos.MutableBlockPos();

    @WrapOperation(method = "extractVisibleEntities", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/extract/LevelExtractor;isEntityVisible(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDD)Z"))
    private boolean skipOccludedEntity(LevelExtractor extractor, Entity entity, Frustum frustum,
                                       double x, double y, double z, Operation<Boolean> visible) {
        if (!visible.call(extractor, entity, frustum, x, y, z)) return false;
        if (!RenderSettings.ENTITY_OCCLUSION.enabled() || !mcvulkanrt$isOccluded(entity, x, y, z)) return true;
        ComponentTiming.count("entity.terrainOcclusion.culled", 1);
        return false;
    }

    @Unique private boolean mcvulkanrt$isOccluded(Entity entity, double x, double y, double z) {
        if (!minecraft.smartCull || entity == minecraft.getCameraEntity() || entity instanceof Player
                || minecraft.shouldEntityAppearGlowing(entity) || entity.hasCustomName() || entity.shouldShowName()
                || entity.isPassenger() || entity.isVehicle()
                || entity instanceof Leashable leash && leash.getLeashHolder() != null
                || entity instanceof Display || entity instanceof EnderDragon || entity instanceof EndCrystal
                || entity instanceof Guardian guardian && guardian.hasActiveAttackTarget()) return false;

        var area = levelRenderer.viewArea();
        var graph = levelRenderer.sectionOcclusionGraph();
        if (area == null || !((TerrainVisibility) graph).mcvulkanrt$matchesCamera(x, y, z)) return false;

        var renderer = levelRenderer.entityRenderDispatcher().getRenderer(entity);
        // A third-party renderer can submit geometry beyond its culling bounds.
        if (!renderer.getClass().getPackageName().equals(EntityRenderer.class.getPackageName())) return false;
        var access = (EntityCullingBoundsAccess) renderer;
        if (!access.mcvulkanrt$affectedByCulling(entity)) return false;
        var bounds = access.mcvulkanrt$cullingBounds(entity);
        if (bounds == null || bounds.hasNaN()) return false;
        // Match vanilla's padding and cover the previous tick as well as the current pose.
        bounds = bounds.inflate(0.5).expandTowards(entity.xOld - entity.getX(), entity.yOld - entity.getY(), entity.zOld - entity.getZ());
        if (bounds.hasNaN() || bounds.getXsize() > 16 || bounds.getYsize() > 16 || bounds.getZsize() > 16) return false;

        int minX = SectionPos.blockToSectionCoord(bounds.minX), maxX = SectionPos.blockToSectionCoord(bounds.maxX);
        int minY = SectionPos.blockToSectionCoord(bounds.minY), maxY = SectionPos.blockToSectionCoord(bounds.maxY);
        int minZ = SectionPos.blockToSectionCoord(bounds.minZ), maxZ = SectionPos.blockToSectionCoord(bounds.maxZ);
        var origin = mcvulkanrt$sectionOrigin;
        for (int sx = minX; sx <= maxX; sx++) {
            for (int sy = minY; sy <= maxY; sy++) {
                for (int sz = minZ; sz <= maxZ; sz++) {
                    var section = area.getRenderSectionAt(origin.set(sx << 4, sy << 4, sz << 4));
                    // Outside the view area is not evidence of terrain occlusion.
                    if (section == null || graph.getNode(section) != null) return false;
                }
            }
        }
        return true;
    }
}

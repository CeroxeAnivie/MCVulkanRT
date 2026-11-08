package top.ceroxe.mcvulkanrt.mixin;
import net.minecraft.world.entity.LightningBolt;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
@Mixin(LightningBolt.class)
public interface LightningAccess {
    @Accessor("life") int mcvulkanrt$flashLife();
}

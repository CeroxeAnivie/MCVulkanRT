package top.ceroxe.mcvulkanrt.mixin.accessor;

import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;
import java.util.Map;

@Mixin(value = ModelPart.class, remap = false)
public interface ModelPartAccessor {
    @Accessor("cubes")
    List<ModelPart.Cube> mcvulkanrt$cubes();

    @Accessor("children")
    Map<String, ModelPart> mcvulkanrt$children();
}

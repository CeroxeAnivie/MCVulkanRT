package top.ceroxe.mcvulkanrt.mixin;

import java.util.List;
import java.util.Map;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Resource-generation-scoped access to immutable cube/child membership. */
@Mixin(ModelPart.class)
public interface ModelPartAccessor {
    @Accessor("cubes") List<ModelPart.Cube> mcvulkanrt$cubes();
    @Accessor("children") Map<String, ModelPart> mcvulkanrt$children();
}

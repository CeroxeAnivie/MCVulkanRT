package top.ceroxe.mcvulkanrt.lighting;

import com.mojang.blaze3d.vertex.PoseStack;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/** Current-frame positions from MC's actual animated item submission, in world coordinates. */
public final class HeldItemLights {
    private record Position(Vec3 center, boolean firstPerson) {}
    private static final IdentityHashMap<Entity, EnumMap<EquipmentSlot, Position>> positions = new IdentityHashMap<>();
    private static Vec3 camera = Vec3.ZERO;
    private HeldItemLights() {}

    public static void begin(CameraRenderState state) { clear(); camera = state.pos; }
    public static void clear() { positions.clear(); camera = Vec3.ZERO; }
    public static Vec3 position(Entity entity, EquipmentSlot slot) {
        var equipment = positions.get(entity);
        var value = equipment == null ? null : equipment.get(slot);
        return value == null ? null : value.center();
    }
    public static void capture(Entity entity, EquipmentSlot slot, ItemStack stack,
            ItemStackRenderState model, PoseStack pose, boolean firstPerson) {
        if (entity == null || EmissionMaterials.item(stack, entity).level() == 0) return;
        var equipment = positions.computeIfAbsent(entity, key -> new EnumMap<>(EquipmentSlot.class));
        var previous = equipment.get(slot);
        // The first-person model is the one the player sees. A supplementary body
        // submission later in this same frame must not replace its hand position.
        if (previous != null && previous.firstPerson() && !firstPerson) return;
        var center = model.getModelBoundingBox().getCenter();
        var transformed = pose.last().pose().transformPosition(new Vector3f((float)center.x, (float)center.y, (float)center.z));
        equipment.put(slot, new Position(camera.add(transformed.x, transformed.y, transformed.z), firstPerson));
    }
}

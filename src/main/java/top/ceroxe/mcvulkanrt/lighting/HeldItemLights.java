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
    private record Position(Vec3 center, float radius, boolean firstPerson) {}
    static final float MIN_RADIUS=.08f;

    static float radius(Entity entity, EquipmentSlot slot) {
        var slots=positions.get(entity);
        var p=slots==null?null:slots.get(slot);
        return p==null?MIN_RADIUS:p.radius();
    }

    // Stop visibility rays before the submitted model, not inside its closed
    // shell. Preserve the old point support for empty/special renderers.
    static float support(double dx,double dy,double dz) {
        double radius=.5*Math.sqrt(dx*dx+dy*dy+dz*dz);
        return Double.isFinite(radius)?Math.clamp((float)radius,MIN_RADIUS,.5f):MIN_RADIUS;
    }
    private static final IdentityHashMap<Entity, EnumMap<EquipmentSlot, Position>> positions = new IdentityHashMap<>();
    private static Vec3 camera = Vec3.ZERO;
    private static Entity submittingOwner;
    private HeldItemLights() {}

    public static void begin(CameraRenderState state) { clear(); camera = state.pos; EquipmentLightCapture.begin(camera); }
    public static Entity submittingOwner(){return submittingOwner;}
    public static Entity owner(Entity entity){var previous=submittingOwner;submittingOwner=entity;return previous;}
    public static void clear() { positions.clear(); camera = Vec3.ZERO; submittingOwner=null; }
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
        var bounds=model.getModelBoundingBox();
        var center=bounds.getCenter();
        var matrix=pose.last().pose();
        var transformed=matrix.getScale(new Vector3f());
        float radius=support(bounds.getXsize()*transformed.x,bounds.getYsize()*transformed.y,bounds.getZsize()*transformed.z);
        matrix.transformPosition(transformed.set((float)center.x,(float)center.y,(float)center.z));
        equipment.put(slot,new Position(camera.add(transformed.x, transformed.y, transformed.z),radius,firstPerson));
    }
    static void capturePosition(Entity entity,EquipmentSlot slot,Vec3 center,float radius,boolean firstPerson){
        var equipment=positions.computeIfAbsent(entity,key->new EnumMap<>(EquipmentSlot.class));
        var previous=equipment.get(slot);if(previous!=null&&previous.firstPerson&&!firstPerson)return;
        equipment.put(slot,new Position(center,radius,firstPerson));
    }
}

package top.ceroxe.mcvulkanrt.lighting;

import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.world.entity.Entity;
import top.ceroxe.mcvulkanrt.RenderControl;
import top.ceroxe.mcvulkanrt.RenderStatus;

/** Only native states extracted for this world frame may serve the lighting query. */
public final class EntityLightStates {
    private static final ThreadLocal<Boolean> QUERY = ThreadLocal.withInitial(() -> false);
    private static final java.util.ArrayList<EntityLightState> captured = new java.util.ArrayList<>();
    private static final java.util.Set<Entity> nativeEntities = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private static final java.util.IdentityHashMap<EntityRenderState, Entity> owners = new java.util.IdentityHashMap<>();
    private static final java.util.IdentityHashMap<Entity, LivingEntityRenderState> currentStates = new java.util.IdentityHashMap<>();
    private static long frame;
    private static Object world;
    private static boolean extracting, ready, replacesGroundShadow;

    private EntityLightStates() {}

    public static void clear() {
        for (var slot : captured) slot.mcvulkanrt$clearLightState();
        captured.clear();
        nativeEntities.clear();
        owners.clear();
        currentStates.clear();
        frame++;
        world = null;
        extracting = ready = false;
    }

    public static void beginExtraction(Object level) {
        ClientDynamicLights.synchronizeWorld((net.minecraft.client.multiplayer.ClientLevel)level);
        clear();
        world = level;
        replacesGroundShadow = !RenderControl.disabled()
                && RenderStatus.current().mode() != RenderStatus.Mode.FALLBACK;
        extracting = true;
    }

    public static void endExtraction() {
        extracting = false;
        ready = true;
    }

    public static void capture(Object renderer, Entity entity, float partial, EntityRenderState state) {
        if (entity.level() == world && !queryActive()) {
            owners.put(state, entity);
            if (state instanceof LivingEntityRenderState living) currentStates.put(entity, living);
        }
        if (extracting && entity.level() == world && !queryActive()) nativeEntities.add(entity);
        if (extracting && entity.level() == world && state instanceof LivingEntityRenderState living
                && entity instanceof EntityLightState slot && slot.mcvulkanrt$needsLightState() && !queryActive()) {
            slot.mcvulkanrt$lightState(renderer, frame, partial, living);
            captured.add(slot);
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static LivingEntityRenderState get(LivingEntityRenderer renderer, Entity entity, float partial) {
        if (entity instanceof EntityLightState slot) {
            // Ordinary non-emissive mobs never need an extra state reference or a frame-list entry.
            // The first real query also works offscreen; subsequent native frames can be observed.
            slot.mcvulkanrt$requestLightState();
            if (ready && world == entity.level()) {
                var retained = slot.mcvulkanrt$lightState(renderer, frame, partial);
                if (retained != null) return retained;
            }
        }
        if (ready && world == entity.level()) {
            var retained=currentStates.get(entity);
            if (retained != null) return retained;
        }
        // Offscreen and first-person entities still contribute light. Keep native extraction,
        // including renderer overrides, but this private query never consumes ground shadows.
        boolean previous = QUERY.get();
        QUERY.set(true);
        try { return (LivingEntityRenderState) renderer.createRenderState(entity, partial); }
        finally { QUERY.set(previous); }
    }

    public static boolean replacesGroundShadow(Object level) {
        return replacesGroundShadow && extracting && world == level;
    }

    public static boolean queryActive() { return QUERY.get(); }
    public static Entity owner(EntityRenderState state) { return owners.get(state); }
    /** MC already extracted this entity for its current native world draw. */
    public static boolean nativeVisible(Entity entity) {
        return ready && world == entity.level() && nativeEntities.contains(entity);
    }
}

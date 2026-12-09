package top.ceroxe.mcvulkanrt.lighting;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import top.ceroxe.mcvulkanrt.RenderControl;
import top.ceroxe.mcvulkanrt.RenderStatus;

/** Only native states extracted for this world frame may serve the lighting query. */
public final class EntityLightStates {
    private static final ThreadLocal<Boolean> QUERY = ThreadLocal.withInitial(() -> false);
    private static final ArrayList<EntityLightState> captured = new ArrayList<>();
    private static final Set<Entity> nativeEntities = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final IdentityHashMap<EntityRenderState, Entity> owners = new IdentityHashMap<>();
    private static final IdentityHashMap<Entity, LivingEntityRenderState> currentStates = new IdentityHashMap<>();
    private static long frame;
    private static ClientLevel world;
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

    public static void beginExtraction(ClientLevel level) {
        ClientDynamicLights.synchronizeWorld(level);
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
        if (entity.level() != world || queryActive()) return;
        owners.put(state, entity);
        if (extracting) nativeEntities.add(entity);
        if (!(state instanceof LivingEntityRenderState living)) return;
        currentStates.put(entity, living);
        if (extracting && entity instanceof EntityLightState slot && slot.mcvulkanrt$needsLightState()) {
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

    public static boolean replacesGroundShadow(Level level) {
        return replacesGroundShadow && extracting && world == level;
    }

    public static boolean queryActive() { return QUERY.get(); }
    public static Entity owner(EntityRenderState state) { return owners.get(state); }
    /** MC already extracted this entity for its current native world draw. */
    public static boolean nativeVisible(Entity entity) {
        return ready && world == entity.level() && nativeEntities.contains(entity);
    }
}

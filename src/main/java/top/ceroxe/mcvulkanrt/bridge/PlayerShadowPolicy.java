package top.ceroxe.mcvulkanrt.bridge;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import top.ceroxe.mcvulkanrt.lighting.EmissionMaterials;

/** MC-side caster policy. Native raster drawing and RT receiver geometry remain intact. */
public final class PlayerShadowPolicy {
    private static final Set<Object> receiverOnly = Collections.newSetFromMap(new IdentityHashMap<>());
    private static Entity player;
    private static boolean submittingPlayer, capturingReceiver;
    private static int suppressedNativeShadows;
    private PlayerShadowPolicy() {}
    public static void clear() {
        receiverOnly.clear(); submittingPlayer = capturingReceiver = false; player = null;
    }
    public static boolean begin() {
        clear();
        suppressedNativeShadows=0;
        var client = Minecraft.getInstance();
        var local = client.player;
        if (local != null && !Boolean.getBoolean("mcvulkanrt.disabled")
                && (EmissionMaterials.item(local.getMainHandItem(), local).level() > 0
                || EmissionMaterials.item(local.getOffhandItem(), local).level() > 0)) player = local;
        return player != null;
    }
    public static boolean suppressed(Entity entity) { return entity != null && entity == player; }
    public static boolean suppressNativeShadow() {
        if (!submittingPlayer) return false;
        suppressedNativeShadows++;
        return true;
    }
    public static int suppressedNativeShadows() { return suppressedNativeShadows; }
    public static boolean submit(Entity entity) {
        boolean previous = submittingPlayer; submittingPlayer = suppressed(entity); return previous;
    }
    public static void restoreSubmit(boolean previous) { submittingPlayer = previous; }
    public static void mark(Object node) {
        if(submittingPlayer)receiverOnly.add(node);
        FeatureCaptureSources.mark(node,top.ceroxe.mcvulkanrt.lighting.HeldItemLights.submittingOwner());
    }
    public static boolean receiverOnly() { return capturingReceiver; }
    public static boolean capture(Object node) {
        FeatureCaptureSources.begin(node);
        boolean previous = capturingReceiver; capturingReceiver = receiverOnly.contains(node); return previous;
    }
    public static void restoreCapture(boolean previous) {
        FeatureCaptureSources.end();
        RigidFeatureCapture.finishReceiverOnly(); capturingReceiver = previous;
    }
}

package top.ceroxe.mcvulkanrt;

import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import top.ceroxe.mcvulkanrt.lighting.EntityLightStates;

/** Exercise the real transformed extraction path, including native-shadow fallback. */
final class EntityLightStateChecks {
    @SuppressWarnings({"rawtypes", "unchecked"})
    static void run(ClientGameTestContext context) {
        context.runOnClient(client -> {
            client.options.enableVsync().set(false);
            client.options.framerateLimit().set(260);
            client.options.entityShadows().set(true);
        });
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var flat = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat));
            creator.setSeed("20261105");
        }).create()) {
            try {
                int[] subjectId = {-1};
                world.getServer().runCommand("gamemode spectator @a");
                world.getServer().runCommand("time set noon");
                world.getServer().runCommand("weather clear");
                world.getServer().runOnServer(server -> {
                    var player = server.getPlayerList().getPlayers().getFirst();
                    var level = server.overworld();
                    int x = player.blockPosition().getX(), z = player.blockPosition().getZ();
                    int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
                    player.teleportTo(level, x + .5, y + 2, z + .5, Set.of(), 0, 20, true);
                    server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                            "summon minecraft:pig " + (x + .5) + " " + y + " " + (z + 4.5)
                                    + " {Tags:[\"lightStateCheck\"],NoAI:1b,NoGravity:1b}");
                    for (var entity : level.getAllEntities())
                        if (entity.entityTags().contains("lightStateCheck")) subjectId[0] = entity.getId();
                    if (subjectId[0] < 0) throw new AssertionError("Server did not create light-state subject");
                });
                world.getConnection().waitForChunksRender();
                context.waitFor(client -> {
                    for (var entity : client.level.entitiesForRendering())
                        if (entity.getId() == subjectId[0]) return true;
                    return false;
                }, 200);
                context.waitTicks(5);
                context.runOnClient(client -> {
                    LivingEntity subject = null;
                    for (var entity : client.level.entitiesForRendering())
                        if (entity.getId() == subjectId[0]) subject = (LivingEntity) entity;
                    if (subject == null) throw new AssertionError("Missing light-state subject");
                    var renderer = (LivingEntityRenderer) client.getEntityRenderDispatcher().getRenderer(subject);
                    float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(!client.level.tickRateManager().isEntityFrozen(subject));
                    try {
                        var firstQuery = EntityLightStates.get(renderer, subject, partial);
                        if (!firstQuery.shadowPieces.isEmpty()) throw new AssertionError("First/offscreen query generated shadows");
                        EntityLightStates.beginExtraction(client.level);
                        var nativeState = renderer.createRenderState(subject, partial);
                        if (nativeState.shadowPieces.isEmpty()) throw new AssertionError("Native fallback shadow was not prepared");
                        EntityLightStates.endExtraction();
                        if (EntityLightStates.get(renderer, subject, partial) != nativeState)
                            throw new AssertionError("Lighting did not reuse this frame's native state");
                        var differentPartial = EntityLightStates.get(renderer, subject, Math.nextUp(partial));
                        if (differentPartial == nativeState || !differentPartial.shadowPieces.isEmpty())
                            throw new AssertionError("Different partial reused a state or generated query-only shadows");
                        EntityLightStates.beginExtraction(client.level);
                        EntityLightStates.endExtraction();
                        var nextFrame = EntityLightStates.get(renderer, subject, partial);
                        if (nextFrame == nativeState || !nextFrame.shadowPieces.isEmpty())
                            throw new AssertionError("Previous-frame state survived, or offscreen fallback scanned shadows");
                        EntityLightStates.clear();
                        var ordinaryState = renderer.createRenderState(subject, partial);
                        if (ordinaryState.shadowPieces.isEmpty() || EntityLightStates.queryActive())
                            throw new AssertionError("Lighting query suppressed subsequent native fallback shadows");
                        MCVulkanRTClient.LOG.info("MC_ENTITY_LIGHT_STATE_OK: sameFrameIdentity=true, partialMismatchRejected=true, previousFrameRejected=true, queryShadowPieces={}, nativeShadowPieces={}",
                                nextFrame.shadowPieces.size(), ordinaryState.shadowPieces.size());
                    } finally { EntityLightStates.clear(); }
                });
            } finally { world.getServer().runOnServer(server -> server.halt(false)); }
        }
    }
}

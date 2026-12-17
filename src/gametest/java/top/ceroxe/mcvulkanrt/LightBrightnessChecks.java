package top.ceroxe.mcvulkanrt;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.lighting.*;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** One fixed white room: static double-lighting, dynamic floor response and clipping. */
public final class LightBrightnessChecks {
    private static final double BRIGHTER_LUMA_CODES = 6;
    private static final double MAX_AFFECTED_FLOOR_FRACTION = .01;
    private static final int MIN_LIGHT_RESPONSE_PIXELS = 100;
    private static final int CLIPPED_CHANNEL_CODE = 254;
    private static final int CLIPPING_BASELINE_LIMIT = 250;
    private static final double[] LINEAR_SRGB_CODES = linearSrgbCodes();
    private static volatile BlockPos suppressedVanillaSource;

    private record FloorPatch(double left, double top, double right, double bottom) {}
    private static final FloorPatch FLOOR = new FloorPatch(.20, .62, .65, .86);
    // Keep the hand-held comparison on the floor, away from the crosshair, HUD, and item model.
    private static final FloorPatch HELD_ITEM_FLOOR = new FloorPatch(.34, .62, .66, .79);
    // Sample an inset of the white block directly north of the candle, never its flame or pedestal.
    private static FloorPatch candleFloor(net.minecraft.client.Minecraft client, BlockPos candle) {
        var near=client.gameRenderer.projectPointToScreen(new Vec3(candle.getX()+.1,candle.getY(),candle.getZ()-.9));
        var far=client.gameRenderer.projectPointToScreen(new Vec3(candle.getX()+.9,candle.getY(),candle.getZ()-.1));
        var patch=new FloorPatch((1+Math.min(near.x,far.x))*.5,(1-Math.max(near.y,far.y))*.5,
                (1+Math.max(near.x,far.x))*.5,(1-Math.min(near.y,far.y))*.5);
        if(!(patch.left>=0 && patch.left<patch.right && patch.right<=1 && patch.top>=0 && patch.top<patch.bottom && patch.bottom<=1))
            throw new AssertionError("Candle receiver not in the fixed test view: "+patch);
        return patch;
    }

    private enum Comparison { TRACED_SOURCE, STATIC_REPLACEMENT, DYNAMIC_SOURCE }

    public static boolean suppressesVanillaEmission(long position) {
        var source = suppressedVanillaSource;
        return source != null && source.asLong() == position;
    }

    static void run(ClientGameTestContext context) {
        boolean dynamicOnly = Boolean.getBoolean("mcvulkanrt.brightnessDynamicOnly");
        context.runOnClient(client -> {
            client.options.renderDistance().set(Integer.getInteger("mcvulkanrt.benchmarkRenderDistance", 12)); client.options.simulationDistance().set(5);
            client.options.framerateLimit().set(260); client.options.enableVsync().set(false);
            client.options.vignette().set(false); client.options.bobView().set(false);
            client.options.particles().set(net.minecraft.server.level.ParticleStatus.MINIMAL);
            client.options.chatVisibility().set(net.minecraft.world.entity.player.ChatVisiblity.HIDDEN);
        });
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var flat = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat)); creator.setSeed("20261106");
        }).create()) {
            try {
                for (var command : new String[]{"gamerule minecraft:spawn_mobs false", "gamerule minecraft:advance_time false",
                        "gamerule minecraft:advance_weather false", "time set midnight", "weather clear", "gamemode spectator @a", "kill @e[type=!minecraft:player]"})
                    world.getServer().runCommand(command);
                int[] origin = new int[3];
                world.getServer().runOnServer(server -> {
                    var level = server.overworld(); var player = server.getPlayerList().getPlayers().getFirst();
                    int x = player.blockPosition().getX(), z = player.blockPosition().getZ();
                    int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
                    origin[0] = x; origin[1] = y; origin[2] = z;
                    for (int dx = -10; dx <= 10; dx++) for (int dz = -10; dz <= 16; dz++) {
                        level.setBlockAndUpdate(new BlockPos(x+dx,y-1,z+dz), Blocks.CONCRETE.pick(net.minecraft.world.item.DyeColor.WHITE).defaultBlockState());
                        level.setBlockAndUpdate(new BlockPos(x+dx,y+8,z+dz), Blocks.STONE.defaultBlockState());
                        if (Math.abs(dx)==10 || dz==-10 || dz==16) for (int h=0; h<8; h++)
                            level.setBlockAndUpdate(new BlockPos(x+dx,y+h,z+dz), Blocks.STONE.defaultBlockState());
                    }
                    player.teleportTo(level,x+.5,y+3,z-3.5,Set.of(),0,35,true);
                });
                int x=origin[0], y=origin[1], z=origin[2];
                AcceptanceBenchmark.awaitStable(context,"brightness-room",1,1200);
                world.getConnection().waitForChunksRender(false,1200);
                context.waitFor(client -> ClientBlockLights.pendingChunks()==0 && TerrainBridge.environment().sunIntensity()==0,600);
                StartupWarmupGameTest.awaitRendererReady(context);
                context.runOnClient(client -> client.options.setCameraType(CameraType.FIRST_PERSON));
                if(!context.computeOnClient(c -> c.gui.hud.isHidden())) context.getInput().pressKey(o -> o.keyToggleGui);
                var emitter = new BlockPos(x,y,z+4);
                var floorLightProbe = emitter.north(2);
                var states = new net.minecraft.world.level.block.state.BlockState[]{Blocks.TORCH.defaultBlockState(),
                        Blocks.SOUL_TORCH.defaultBlockState(), Blocks.FIRE.defaultBlockState(), Blocks.SOUL_FIRE.defaultBlockState(),
                        Blocks.GLOWSTONE.defaultBlockState(), Blocks.SEA_LANTERN.defaultBlockState(),
                        Blocks.REDSTONE_TORCH.defaultBlockState(), Blocks.CANDLE.defaultBlockState().setValue(BlockStateProperties.LIT,true),
                        Blocks.LAVA.defaultBlockState()};
                String[] names = {"torch","soul-torch","fire","soul-fire","glowstone","sea-lantern","redstone-torch","candle","lava"};
                System.setProperty("mcvulkanrt.dynamicLightsDisabled","true");
                for (int i=dynamicOnly?states.length:0; i<states.length; i++) {
                    var state = states[i];
                    world.getServer().runOnServer(server -> {
                        var level=server.overworld();
                        level.setBlockAndUpdate(emitter.below(),state.is(Blocks.SOUL_FIRE)?Blocks.SOUL_SOIL.defaultBlockState():Blocks.NETHERRACK.defaultBlockState());
                        // Contain the fluid without adding a separate refractive glass surface.
                        for (var side : new BlockPos[]{emitter.north(),emitter.south(),emitter.east(),emitter.west()})
                            level.setBlockAndUpdate(side,state.is(Blocks.LAVA)?Blocks.BARRIER.defaultBlockState():Blocks.AIR.defaultBlockState());
                    });
                    // The single-light reference uses the exact same block; only vanilla propagation is suppressed.
                    Path tracedOnly;
                    Path dark;
                    suppressedVanillaSource = emitter;
                    try {
                        world.getServer().runOnServer(server -> server.overworld().setBlockAndUpdate(emitter, state));
                        awaitSource(context, emitter, state.getLightEmission());
                        world.getConnection().waitForChunksRender(false, 400);
                        ready(context);
                        context.runOnClient(client -> {
                            int baked = client.level.getBrightness(LightLayer.BLOCK, floorLightProbe);
                            if (baked != 0) throw new AssertionError("Unexpected vanilla block light in traced-only reference: " + baked);
                        });
                        tracedOnly = context.takeScreenshot("brightness-" + names[i] + "-traced-only");
                        System.setProperty("mcvulkanrt.disabled", "true");
                        context.waitFor(client -> RenderStatus.current().mode() == RenderStatus.Mode.DISABLED, 200);
                        dark = context.takeScreenshot("brightness-" + names[i] + "-dark");
                        System.clearProperty("mcvulkanrt.disabled");
                        world.getServer().runOnServer(server -> server.overworld().setBlockAndUpdate(emitter, Blocks.AIR.defaultBlockState()));
                        awaitSource(context, emitter, 0);
                    } finally {
                        suppressedVanillaSource = null;
                    }
                    world.getServer().runOnServer(server -> server.overworld().setBlockAndUpdate(emitter, state));
                    awaitSource(context, emitter, state.getLightEmission());
                    context.waitFor(client -> client.level.getBrightness(LightLayer.BLOCK, floorLightProbe) > 0, 200);
                    world.getConnection().waitForChunksRender(false, 400);
                    ready(context);
                    Path bakedAndTraced = context.takeScreenshot("brightness-" + names[i] + "-baked-and-traced");
                    var floor = state.is(Blocks.CANDLE) ? context.computeOnClient(c -> candleFloor(c,emitter)) : FLOOR;
                    measure(dark, tracedOnly, names[i], Comparison.TRACED_SOURCE, floor);
                    measure(tracedOnly, bakedAndTraced, names[i], Comparison.STATIC_REPLACEMENT, floor);
                    context.runOnClient(client -> MCVulkanRTClient.LOG.info("BRIGHTNESS_SOURCE: type={}, nativeLevel={}, observed={}",state,state.getLightEmission(),EmissionMaterials.block(state)));
                    world.getServer().runOnServer(server -> server.overworld().setBlockAndUpdate(emitter, Blocks.AIR.defaultBlockState()));
                    awaitSource(context, emitter, 0);
                    context.waitFor(client -> client.level.getBrightness(LightLayer.BLOCK, floorLightProbe) == 0, 200);
                }
                world.getServer().runOnServer(server -> {
                    var level=server.overworld(); level.setBlockAndUpdate(emitter,Blocks.AIR.defaultBlockState());
                    for (var side : new BlockPos[]{emitter.north(),emitter.south(),emitter.east(),emitter.west()}) level.setBlockAndUpdate(side,Blocks.AIR.defaultBlockState());
                    var player=server.getPlayerList().getPlayers().getFirst();
                    player.teleportTo(level,x+.5,y,z+.5,Set.of(),0,65,true);
                });
                world.getServer().runCommand("gamemode creative @a");
                context.waitFor(client -> ClientBlockLights.index().sourceCount()==0,200);
                for (var item : new net.minecraft.world.item.Item[]{Items.TORCH,Items.SOUL_TORCH,Items.GLOWSTONE}) {
                    var itemName=net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item).getPath();
                    for (var slot : new EquipmentSlot[]{EquipmentSlot.MAINHAND,EquipmentSlot.OFFHAND}) {
                        world.getServer().runOnServer(server -> server.getPlayerList().getPlayers().getFirst().setItemSlot(slot,new ItemStack(item)));
                        context.waitTicks(12); ready(context);
                        var off=context.takeScreenshot("brightness-held-"+itemName+"-"+slot+"-off");
                        System.clearProperty("mcvulkanrt.dynamicLightsDisabled"); context.waitTicks(6); ready(context);
                        var on=context.takeScreenshot("brightness-held-"+itemName+"-"+slot+"-on");
                        measure(off, on, "held-" + itemName + "-" + slot, Comparison.DYNAMIC_SOURCE, HELD_ITEM_FLOOR);
                        context.runOnClient(client -> {
                            var position=HeldItemLights.position(client.player,slot);
                            if (position==null || position.distanceTo(client.player.position())>3) throw new AssertionError("Invalid current-frame hand position: "+position);
                            MCVulkanRTClient.LOG.info("HELD_LIGHT_POSITION: slot={}, world={}, relative={}",slot,position,position.subtract(client.player.position()));
                        });
                        System.setProperty("mcvulkanrt.dynamicLightsDisabled","true");
                        world.getServer().runOnServer(server -> server.getPlayerList().getPlayers().getFirst().setItemSlot(slot,ItemStack.EMPTY));
                    }
                }
                world.getServer().runCommand("gamemode spectator @a");
                world.getServer().runCommand("tp @a "+(x+.5)+" "+(y+3)+" "+(z-3.5)+" 0 35");
                world.getServer().runCommand("summon minecraft:item "+(x+.5)+" "+(y+1)+" "+(z+4.5)+" {Tags:[\"brightnessSource\"],Item:{id:\"minecraft:soul_torch\",count:1},NoGravity:1b,PickupDelay:32767}");
                context.waitTicks(10);ready(context);
                var droppedOff=context.takeScreenshot("brightness-dropped-off");
                System.clearProperty("mcvulkanrt.dynamicLightsDisabled");context.waitTicks(6);ready(context);
                var droppedOn=context.takeScreenshot("brightness-dropped-on");
                measure(droppedOff, droppedOn, "dropped-soul-torch", Comparison.DYNAMIC_SOURCE, FLOOR);
            } finally {
                System.clearProperty("mcvulkanrt.dynamicLightsDisabled"); System.clearProperty("mcvulkanrt.disabled");
                world.getServer().runOnServer(server -> server.halt(false));
            }
        }
        // Reaching this point means both the fixture body and its world shutdown completed.
        if (dynamicOnly) MCVulkanRTClient.LOG.info("LIGHT_BRIGHTNESS_DYNAMIC_OK: held=6, dropped=1");
        else MCVulkanRTClient.LOG.info("LIGHT_BRIGHTNESS_ACCEPTANCE_OK: static=9, held=6, dropped=1");
    }

    private static void awaitSource(ClientGameTestContext context, BlockPos source, int level) {
        context.waitFor(client -> ClientBlockLights.index().level(source.getX(), source.getY(), source.getZ()) == level, 200);
    }

    private static void ready(ClientGameTestContext context) {
        long before=TerrainRenderer.deliveredFrames();
        context.waitFor(client -> {
            if (RenderStatus.current().mode()==RenderStatus.Mode.FALLBACK) throw new AssertionError(RenderStatus.current());
            return RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE && TerrainRenderer.deliveredFrames()>before+5;
        },600);
    }
    private static void measure(Path before, Path after, String name, Comparison comparison, FloorPatch floor) {
        var baseline = readScreenshot(before);
        var lit = readScreenshot(after);
        int width = baseline.getWidth(), height = baseline.getHeight();
        if (width != lit.getWidth() || height != lit.getHeight()) {
            throw new AssertionError("Brightness screenshots have different sizes: " + before + ", " + after);
        }

        int left = (int) (width * floor.left), right = (int) (width * floor.right);
        int top = (int) (height * floor.top), bottom = (int) (height * floor.bottom);
        long pixels = (long) (right - left) * (bottom - top);
        long brighter = 0, newlyClipped = 0;
        double baselineLuma = 0, litLuma = 0;
        int peakChannel = 0;
        // The fixed cameras keep this patch on white concrete, below the emitter and HUD.
        for (int y = top; y < bottom; y++) {
            for (int x = left; x < right; x++) {
                int p = baseline.getRGB(x, y), q = lit.getRGB(x, y);
                int pr = p >>> 16 & 255, pg = p >>> 8 & 255, pb = p & 255;
                int qr = q >>> 16 & 255, qg = q >>> 8 & 255, qb = q & 255;
                double oldLuma = lumaCode(pr, pg, pb), newLuma = lumaCode(qr, qg, qb);
                if (newLuma - oldLuma > BRIGHTER_LUMA_CODES) brighter++;
                if (newlyClipped(pr, qr) || newlyClipped(pg, qg) || newlyClipped(pb, qb)) newlyClipped++;
                baselineLuma += oldLuma;
                litLuma += newLuma;
                peakChannel = Math.max(peakChannel, Math.max(qr, Math.max(qg, qb)));
            }
        }
        MCVulkanRTClient.LOG.info("LIGHT_BRIGHTNESS_PIXELS: name={}, comparison={}, pixels={}, baselineMeanLuma={}, litMeanLuma={}, brighter={}, newlyClipped={}, peakChannel={}",
                name, comparison, pixels, baselineLuma / pixels, litLuma / pixels, brighter, newlyClipped, peakChannel);
        if (comparison == Comparison.STATIC_REPLACEMENT && brighter > pixels * MAX_AFFECTED_FLOOR_FRACTION) {
            throw new AssertionError("Static light was amplified twice: " + name + ", pixels=" + brighter);
        }
        if (comparison != Comparison.STATIC_REPLACEMENT && brighter < MIN_LIGHT_RESPONSE_PIXELS) {
            throw new AssertionError("Source did not light floor: " + name + ", comparison=" + comparison + ", pixels=" + brighter);
        }
        if (newlyClipped > pixels * MAX_AFFECTED_FLOOR_FRACTION) {
            throw new AssertionError("Light clips the white floor: " + name + ", pixels=" + newlyClipped);
        }
    }

    private static BufferedImage readScreenshot(Path path) {
        try {
            var image = ImageIO.read(path.toFile());
            if (image != null) return image;
            throw new IllegalStateException("Unsupported brightness screenshot: " + path);
        } catch (IOException failure) {
            throw new IllegalStateException("Could not read brightness screenshot: " + path, failure);
        }
    }

    private static boolean newlyClipped(int before, int after) {
        return before < CLIPPING_BASELINE_LIMIT && after >= CLIPPED_CHANNEL_CODE;
    }

    private static double lumaCode(int red, int green, int blue) {
        // The brightest channel measures hue as well as brightness. Compare display luminance
        // and encode it back into 8-bit sRGB units to keep the six-code tolerance meaningful.
        double luminance = .2126 * LINEAR_SRGB_CODES[red] + .7152 * LINEAR_SRGB_CODES[green] + .0722 * LINEAR_SRGB_CODES[blue];
        return 255 * (luminance <= .0031308 ? 12.92 * luminance : 1.055 * Math.pow(luminance, 1.0 / 2.4) - .055);
    }

    private static double[] linearSrgbCodes() {
        var codes = new double[256];
        for (int i = 0; i < codes.length; i++) {
            double srgb = i / 255.0;
            codes[i] = srgb <= .04045 ? srgb / 12.92 : Math.pow((srgb + .055) / 1.055, 2.4);
        }
        return codes;
    }
}

package top.ceroxe.mcvulkanrt;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.SharedConstants;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.*;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.PackType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.CommandBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.item.DyeColor;
import top.ceroxe.mcvulkanrt.lighting.*;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** Builds a vanilla-data-pack gallery; the exported save runs in the ordinary client, without test hooks. */
final class LightGalleryGameTest {
    private record Scene(String title,String detail,List<String> setup,List<String> tick) {}
    private static final List<Scene> SCENES=new ArrayList<>();
    private static final Gson JSON=new Gson();
    private LightGalleryGameTest() {}
    static void run(ClientGameTestContext context) {
        context.runOnClient(client->{
            client.options.chatVisibility().set(net.minecraft.world.entity.player.ChatVisiblity.HIDDEN);
            client.options.vignette().set(false);
        });
        Path source;
        try(var world=context.worldBuilder().adjustSettings(creator->{
            var flat=creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat));
            creator.setName("RT 实体与间接光验收"); creator.setAllowCommands(true);creator.setSeed("20261026");
        }).create()) {
            source=world.getWorldSave().getSaveDirectory();
            try {
                world.getServer().runCommand("gamerule minecraft:advance_time false");
                world.getServer().runCommand("gamerule minecraft:advance_weather false");
                world.getServer().runCommand("gamerule minecraft:random_tick_speed 0");
                world.getServer().runCommand("gamerule minecraft:spawn_mobs false");
                world.getServer().runCommand("gamerule minecraft:command_block_output false");
                world.getServer().runCommand("gamerule minecraft:send_command_feedback false");
                world.getServer().runCommand("gamerule minecraft:block_drops false");
                world.getServer().runCommand("gamerule minecraft:entity_drops false");
                world.getServer().runCommand("gamerule minecraft:mob_drops false");
                world.getServer().runCommand("gamemode creative @a");
                world.getServer().runCommand("kill @e[type=!minecraft:player]");
                world.getServer().runOnServer(server->{
                    var level=server.overworld();
                    var floor=Blocks.CONCRETE.pick(DyeColor.WHITE).defaultBlockState();
                    for(int x=0;x<=24;x++) for(int z=0;z<=24;z++) {
                        level.setBlock(new BlockPos(x,63,z),floor,2);
                        level.setBlock(new BlockPos(x,73,z),Blocks.STONE.defaultBlockState(),2);
                    }
                    for(int y=64;y<=72;y++) for(int a=0;a<=24;a++) {
                        level.setBlock(new BlockPos(0,y,a),Blocks.STONE.defaultBlockState(),2);
                        level.setBlock(new BlockPos(24,y,a),Blocks.STONE.defaultBlockState(),2);
                        level.setBlock(new BlockPos(a,y,0),Blocks.STONE.defaultBlockState(),2);
                        level.setBlock(new BlockPos(a,y,24),Blocks.STONE.defaultBlockState(),2);
                    }
                    var player=server.getPlayerList().getPlayers().getFirst();
                    player.teleportTo(level,12.5,64,3.5,Set.of(),0,8,true);
                    // Ordinary buttons call vanilla functions. No mouse/keyboard interception.
                    button(server,16,"function mcrt:materials");button(server,14,"function mcrt:prev");
                    button(server,12,"function mcrt:next");button(server,10,"function mcrt:toggle");
                });
                world.getConnection().waitForChunksRender();
                SCENES.clear();specialScenes();
                // Every registered block with a nonzero authored emission, including all distinct levels.
                int blockCount=0;
                for(var block:BuiltInRegistries.BLOCK) {
                    var levels=new TreeMap<Integer,BlockState>();
                    if(block.defaultBlockState().getLightEmission()>0) levels.put(block.defaultBlockState().getLightEmission(),block.defaultBlockState());
                    for(var state:block.getStateDefinition().getPossibleStates()) if(state.getLightEmission()>0)
                        levels.putIfAbsent(state.getLightEmission(),state);
                    if(levels.isEmpty()) continue;
                    blockCount++;
                    var name=BuiltInRegistries.BLOCK.getKey(block).toString();
                    for(var entry:levels.entrySet()) {
                        var state=entry.getValue();
                        String command="setblock 8 65 12 "+BlockStateParser.serialize(state);
                        scene("方块 · "+name+" · 亮度 "+entry.getKey(),"观察彩色照明和柱后遮挡；同一方块的不同亮度单列",List.of(
                                "setblock 8 64 12 stone","setblock 8 65 13 stone",command),List.of());
                    }
                }
                int particlesBefore=SCENES.size();
                context.runOnClient(client->{
                    // Probe actual particle implementations rather than treating every bright RGB tint as emission.
                    for(var type:BuiltInRegistries.PARTICLE_TYPE) if(type instanceof SimpleParticleType simple) {
                        var particle=client.particleEngine.createParticle(simple,8.5,65.5,12.5,0,0,0);
                        if(particle==null) continue;
                        var test=new DynamicLightBuffer();
                        // Keep each implementation's own lifetime: some use it as an atlas-frame countdown.
                        try(var probe=IntrinsicLightProbe.open()) {
                            int ticks=0;
                            // A three-tick sample missed the firefly's late peak. Follow its
                            // actual lifecycle without changing age/lifetime or atlas timing.
                            while(particle.isAlive()) {
                                for(float partial:new float[]{0,.5f,1}) {
                                    ((ParticleEmitter)particle).mcvulkanrt$capture(test,partial);
                                }
                                if(test.rejectedSources()!=0) throw new AssertionError("Invalid native emission: "+type);
                                if(++ticks>10000) throw new AssertionError("Particle did not retire: "+type);
                                particle.tick();
                            }
                        }
                        if(test.sourceCount()>0) {
                            String id=BuiltInRegistries.PARTICLE_TYPE.getKey(type).toString();
                            scene("粒子 · "+id,"持续生成真实发光粒子；按熄灭可观察残留消失",List.of(),List.of(
                                    "execute if score #power mcrt matches 1 run particle "+id+" 8.5 65.5 12.5 .25 .25 .25 .01 2 force"));
                        }
                        particle.remove();
                    }
                    client.particleEngine.clearParticles();
                });
                writePack(source);
                world.getServer().runCommand("reload");
                world.getServer().waitFor(server->server.getFunctions().get(Identifier.fromNamespaceAndPath("mcrt","next")).isPresent(),400);
                world.getServer().runCommand("scoreboard objectives add mcrt dummy");
                world.getServer().runCommand("scoreboard players set #scene mcrt 0");
                world.getServer().runCommand("function mcrt:scene/0");
                context.waitFor(client->ClientBlockLights.pendingChunks()==0 && TerrainRenderer.deliveredFrames()>10,600);
                context.waitTicks(30);
                context.takeScreenshot("lighting-gallery-initial");
                // Exercise the new gallery functions in the real server before handing off the save.
                // This is a bounded functional pass, not a performance run or human acceptance.
                for(int i=1;i<6;i++) {
                    world.getServer().runCommand("function mcrt:scene/"+i);
                    context.waitTicks(30);
                    context.waitFor(client->{
                        if(RenderStatus.current().mode()==RenderStatus.Mode.FALLBACK) throw new AssertionError("Gallery RT fallback");
                        return RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE;
                    },600);
                    if(i==3) world.getServer().runOnServer(server->{
                        for(int x:new int[]{8,16}) {
                            var block=server.overworld().getBlockEntity(new BlockPos(x,65,12));
                            if(!(block instanceof net.minecraft.world.level.block.entity.SignBlockEntity sign)
                                    || !sign.getFrontText().hasGlowingText()
                                    || sign.getFrontText().getMessage(0,false).getString().isBlank())
                                throw new AssertionError("Glowing sign scene did not create colored text: "+block);
                        }
                    });
                    if(i==1) {
                        world.getServer().runCommand("scoreboard players set #power mcrt 0");
                        context.waitTicks(8);
                        LightingStabilityChecks.golemShadow(context);
                        world.getServer().runCommand("tp @e[tag=mcposedGeometry] 13.5 64 11.5");
                        context.waitTicks(8);
                        context.takeScreenshot("lighting-golem-other-end-shadow");
                    }
                    context.takeScreenshot("lighting-gallery-scene-"+(i+1));
                }
                for(int i=6;i<=8;i++) {
                    world.getServer().runCommand("function mcrt:scene/"+i);
                    context.waitTicks(30);
                    LightingStabilityChecks.fixedSource(context,i);
                }
                world.getServer().runCommand("function mcrt:scene/9");
                context.waitTicks(30);
                context.takeScreenshot("lighting-particle-only-energy-and-shadow");
                world.getServer().runCommand("function mcrt:home");
                context.waitTicks(20);
                MCVulkanRTClient.LOG.info("GALLERY_BUILT: scenes={}, emittingBlocks={}, emittingParticleTypes={}, source={}",SCENES.size(),blockCount,SCENES.size()-particlesBefore,source);
                // Persist all player/chunk/pack state before copying; the normal client owns the later human session.
                // close() below joins the integrated server and its normal full save.
            } finally { world.getServer().runOnServer(server->server.halt(false)); }
        }
        Path target=project("run-client/saves/RT-Acceptance").toAbsolutePath().normalize();
        if(Files.exists(target)) target=target.resolveSibling("RT-Acceptance-"+System.currentTimeMillis());
        try {
            try(var files=Files.walk(source)) {
                for(var from:files.toList()) {
                    var to=target.resolve(source.relativize(from));
                    if(Files.isDirectory(from)) Files.createDirectories(to);
                    else if(!from.getFileName().toString().equals("session.lock")) Files.copy(from,to);
                }
            }
            Files.writeString(project("build/lighting-gallery-path.txt"),target.toString(),StandardCharsets.UTF_8);
        }catch(IOException failure){throw new IllegalStateException("Could not export gallery",failure);}
        MCVulkanRTClient.LOG.info("GALLERY_EXPORTED: {}",target);
    }
    private static void button(MinecraftServer server,int x,String command) {
        var level=server.overworld();var pos=new BlockPos(x,64,5);
        level.setBlock(pos,Blocks.COMMAND_BLOCK.defaultBlockState(),3);
        ((CommandBlockEntity)level.getBlockEntity(pos)).getCommandBlock().setCommand(command);
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),"setblock "+x+" 65 5 minecraft:stone_button[face=floor]");
    }
    private static void scene(String title,String detail,List<String> setup,List<String> tick) {
        SCENES.add(new Scene(title,detail,new ArrayList<>(setup),new ArrayList<>(tick)));
    }
    private static void specialScenes() {
        scene("红蓝漫反射间接光","红蓝墙面的颜色反弹到附近白地板；顶盖内仍有间接光，不是镜面反射",List.of(
                "fill 6 64 10 6 69 18 red_concrete","fill 18 64 10 18 69 18 blue_concrete",
                "setblock 8 68 14 light[level=15]","setblock 16 68 14 light[level=15]",
                "fill 7 66 13 10 66 17 stone","fill 14 66 13 17 66 17 stone"),List.of());
        scene("实体受光与移动投影","中央无遮挡跑道；两端静止三秒后缓慢往返，观察地板上的完整傀儡投影",List.of(
                "fill 11 64 11 11 67 14 air","setblock 12 68 10 light[level=15]","scoreboard players set #walk mcrt 0",
                "summon iron_golem 10.5 64 11.5 {Tags:[\"mcrt\",\"mcposedGeometry\"],NoAI:1b,NoGravity:1b,Invulnerable:1b}"),List.of(
                "execute if score #power mcrt matches 1 run scoreboard players add #walk mcrt 1",
                "execute if score #walk mcrt matches 520.. run scoreboard players set #walk mcrt 0",
                "execute if score #power mcrt matches 1 if score #walk mcrt matches 60..259 as @e[tag=mcposedGeometry] at @s run tp @s ~.015 ~ ~",
                "execute if score #power mcrt matches 1 if score #walk mcrt matches 320..519 as @e[tag=mcposedGeometry] at @s run tp @s ~-.015 ~ ~"));
        scene("箱子动画与材质","右键开合箱子，观察箱盖及阴影；原版箱子独立图集进入 RT",List.of(
                "setblock 8 64 12 chest[facing=north]","setblock 7 67 11 light[level=15]"),List.of());
        scene("荧光招牌颜色","蓝色与红色荧光文字参与照明；前后表面按原版文字变换定位",List.of(
                "setblock 8 65 13 stone","setblock 16 65 13 stone",
                "setblock 8 65 12 oak_wall_sign[facing=north]{front_text:{messages:[{text:\"RT\"},{text:\"BLUE\"},{text:\"\"},{text:\"\"}],color:\"blue\",has_glowing_text:1b}}",
                "setblock 16 65 12 oak_wall_sign[facing=north]{front_text:{messages:[{text:\"RT\"},{text:\"RED\"},{text:\"\"},{text:\"\"}],color:\"red\",has_glowing_text:1b}}"),List.of());
        scene("重生锚连续状态变化","每秒改变充能级别；观察紫光过渡、粒子出现和消退，不应反复白闪或残留",List.of(
                "setblock 8 64 12 stone","setblock 8 65 12 respawn_anchor[charges=0]"),List.of(
                "execute if score #power mcrt matches 1 if score #clock mcrt matches 1 run setblock 8 65 12 respawn_anchor[charges=0]",
                "execute if score #power mcrt matches 1 if score #clock mcrt matches 20 run setblock 8 65 12 respawn_anchor[charges=1]",
                "execute if score #power mcrt matches 1 if score #clock mcrt matches 40 run setblock 8 65 12 respawn_anchor[charges=2]",
                "execute if score #power mcrt matches 1 if score #clock mcrt matches 60 run setblock 8 65 12 respawn_anchor[charges=3]",
                "execute if score #power mcrt matches 1 if score #clock mcrt matches 80 run setblock 8 65 12 respawn_anchor[charges=4]"));
        scene("红石灯反复开关","原版红石状态与 RT 光源联动；观察点亮、熄灭和原版网格重建期间的连续性",List.of(
                "setblock 8 65 12 redstone_lamp"),List.of(
                "execute if score #power mcrt matches 1 if score #clock mcrt matches 20 run setblock 8 64 12 redstone_block",
                "execute if score #power mcrt matches 1 if score #clock mcrt matches 60 run setblock 8 64 12 air"));
        scene("稳定性 · 灵魂火把固定状态","固定亮度 10；火焰可动画，白地板和石柱不应被小粒子反复照闪",List.of(
                "setblock 8 64 12 stone","setblock 8 65 12 soul_torch"),List.of());
        scene("稳定性 · 重生锚固定四格","固定充能 4，不自动改变状态；紫色粒子不能压过稳定锚光",List.of(
                "setblock 8 64 12 stone","setblock 8 65 12 respawn_anchor[charges=4]"),List.of());
        scene("稳定性 · 暖火把固定状态","固定亮度 14；允许原版细微光照变化，不应整片地板跳亮",List.of(
                "setblock 8 64 12 stone","setblock 8 65 12 torch"),List.of());
        scene("稳定性 · 独立粒子照明","没有方块光源；少量真实粒子仍产生局部彩色光和遮挡，不能变成房间大灯",List.of(),List.of(
                "execute if score #power mcrt matches 1 if score #clock mcrt matches 10 run particle soul_fire_flame 8.5 65.5 12.5 .15 .15 .15 0 2 force",
                "execute if score #power mcrt matches 1 if score #clock mcrt matches 40 run particle reverse_portal 8.5 65.5 12.5 .15 .15 .15 0 2 force",
                "execute if score #power mcrt matches 1 if score #clock mcrt matches 70 run particle firefly 8.5 65.5 12.5 .15 .15 .15 0 2 force"));
        scene("欢迎 · 暖火把 / 冷色灵魂火把","左按钮上一项，中按钮下一项，右按钮光源开关；鼠标/WASD/E/Esc 正常",List.of(
                "setblock 8 64 12 stone","setblock 8 65 12 torch","setblock 16 64 12 stone","setblock 16 65 12 soul_torch"),List.of());
        scene("双手 · 暖火把 + 冷色灵魂火把","走近白地板观察手持灯；切换物品或按右按钮熄灭",List.of(
                "item replace entity @a weapon.mainhand with minecraft:torch","item replace entity @a weapon.offhand with minecraft:soul_torch"),List.of());
        scene("装备 · 发光方块","头部装备不改变发光模型的数据来源",List.of("item replace entity @a armor.head with minecraft:sea_lantern"),List.of());
        scene("移动掉落物 · 蓝色动态照明","光源自行左右移动；阴影应随之移动，镜头由你控制",List.of(
                "summon minecraft:item 7.5 65.5 12.5 {Tags:[\"mcrt\",\"mcrtmoving\"],Item:{id:\"minecraft:soul_torch\",count:1},NoGravity:1b,PickupDelay:32767}"),List.of(
                "execute if score #power mcrt matches 1 as @e[tag=mcrtmoving] at @s run tp @s ~.035 ~ ~",
                "execute as @e[tag=mcrtmoving,x=18,dx=10] run tp @s 7.5 65.5 12.5"));
        scene("物品展示框与荧光展示框","普通框里的发光物品与荧光框固有发光分别参与追踪",List.of(
                "setblock 8 65 13 stone","summon minecraft:item_frame 8 65 12 {Tags:[\"mcrt\"],Facing:2b,Item:{id:\"minecraft:torch\",count:1}}",
                "setblock 16 65 13 stone","summon minecraft:glow_item_frame 16 65 12 {Tags:[\"mcrt\"],Facing:2b,Item:{id:\"minecraft:soul_torch\",count:1}}"),List.of());
        scene("展示实体 · block_display / item_display","原生展示状态和实际物品模型发光",List.of(
                "summon minecraft:block_display 8 65 12 {Tags:[\"mcrt\"],block_state:{Name:\"minecraft:sea_lantern\"}}",
                "summon minecraft:item_display 16 65 12 {Tags:[\"mcrt\"],item:{id:\"minecraft:soul_torch\",count:1}}"),List.of());
        String[][] mobs={{"blaze","烈焰人"},{"magma_cube","岩浆怪"},{"glow_squid","发光鱿鱼"},{"allay","悦灵"},{"vex","恼鬼"},
                {"spider","蜘蛛发光眼睛"},{"cave_spider","洞穴蜘蛛发光眼睛"},{"enderman","末影人发光眼睛"},{"phantom","幻翼发光眼睛"},
                {"warden","监守者动态发光图层"},{"breeze","旋风人发光眼睛"},{"copper_golem","铜傀儡发光眼睛"},
                {"creaking","嘎枝活动发光眼睛"},{"wither","凋灵固有光"}};
        for(var mob:mobs) scene("实体 · "+mob[1],"观察颜色及柱后遮挡；实体实心几何同时进入 RT 受光与遮挡",List.of(
                "summon minecraft:"+mob[0]+" 8.5 64 12.5 {Tags:[\"mcrt\"],NoAI:1b,NoGravity:1b,Invulnerable:1b,PersistenceRequired:1b,Size:1}"),List.of());
        scene("燃烧实体","真实可见火焰及其暖色动态光",List.of(
                "summon minecraft:pig 8.5 64 12.5 {Tags:[\"mcrt\"],NoAI:1b,NoGravity:1b,Invulnerable:1b,Fire:32767s,HasVisualFire:1b}"),List.of());
        scene("普通实体反例","猪没有固有发光，不应自行照亮地板；发光轮廓也不等于光源",List.of(
                "summon minecraft:pig 8.5 64 12.5 {Tags:[\"mcrt\"],NoAI:1b,NoGravity:1b,Invulnerable:1b,Glowing:1b}"),List.of());
        String[][] projectiles={{"fireball","火球"},{"small_fireball","小火球"},{"dragon_fireball","龙息火球"},{"shulker_bullet","潜影贝导弹"},{"wither_skull","凋灵之首"},{"experience_orb","经验球"}};
        for(var projectile:projectiles) scene("动态实体 · "+projectile[1],"复用对应原版 renderer 的固有发光查询",List.of(
                "summon minecraft:"+projectile[0]+" 8.5 65.5 12.5 {Tags:[\"mcrt\"],NoGravity:1b,Invulnerable:1b,Motion:[0.0d,0.0d,0.0d],Value:7}"),List.of());
        scene("彩色信标 · 蓝 / 红光柱","实际染色玻璃分段颜色；光柱向外照明并被地形挡住",List.of(
                "fill 7 63 11 9 63 13 iron_block","setblock 8 64 12 beacon","setblock 8 67 12 blue_stained_glass",
                "fill 15 63 11 17 63 13 iron_block","setblock 16 64 12 beacon","setblock 16 67 12 red_stained_glass",
                "fill 7 73 11 9 73 13 air","fill 15 73 11 17 73 13 air"),List.of());
        scene("末地水晶光束","真实带目标的水晶光束作为发光体；不是材质反射",List.of(
                "summon minecraft:end_crystal 8.5 65 12.5 {Tags:[\"mcrt\"],Invulnerable:1b,ShowBottom:0b,beam_target:[I;17,68,15]}"),List.of());
        scene("守卫者光束","真实目标连接；颜色随攻击蓄力变化",List.of(
                "summon minecraft:guardian 8.5 65 12.5 {Tags:[\"mcrt\",\"mcrtguardian\"],NoGravity:1b,Invulnerable:1b,PersistenceRequired:1b}",
                "summon minecraft:squid 16.5 65 12.5 {Tags:[\"mcrt\"],NoGravity:1b,Invulnerable:1b}"),List.of());
        scene("闪电 · 周期性瞬时光源","每几秒召唤一次真实闪电；闪烁期间应出现遮挡",List.of("fill 0 73 0 24 73 24 air"),List.of(
                "execute if score #power mcrt matches 1 if score #clock mcrt matches 1 run summon minecraft:lightning_bolt 8.5 64 12.5 {Tags:[\"mcrt\"]}"));
        scene("太阳 · 斜阳遮挡","露天日间；石柱和顶盖应投下方向一致的影子",List.of(
                "fill 0 73 0 24 73 24 air","time set 9000","fill 6 70 14 10 70 18 stone"),List.of());
        scene("月亮 · 月光遮挡","露天满月；天空、日月和地形纹理仍由原版绘制",List.of(
                "fill 0 73 0 24 73 24 air","time set midnight","fill 6 70 14 10 70 18 stone"),List.of());
        scene("红石灯 · 开关","灯关闭、重新开启时光照与阴影应同步更新",List.of(
                "setblock 8 64 12 redstone_block","setblock 8 65 12 redstone_lamp[lit=true]"),List.of());
        scene("材质验收 · 玻璃 / 水 / 冰 / 金属 / 叶片","从左到右：玻璃、玻璃槽内的水、冰、铁、树叶。每个样本前有海晶灯，后方是白色受光板；观察透射、彩色衰减、遮挡与叶片镂空。",List.of(
                "time set noon","weather clear",
                "fill 6 64 12 8 66 12 white_concrete","fill 6 64 10 8 66 10 glass","setblock 7 65 7 sea_lantern",
                "fill 10 63 9 12 67 11 glass","fill 11 64 10 11 66 10 water","fill 10 64 12 12 66 12 white_concrete","setblock 11 65 7 sea_lantern",
                "fill 14 64 12 16 66 12 white_concrete","fill 14 64 10 16 66 10 ice","setblock 15 65 7 sea_lantern",
                "fill 18 64 12 20 66 12 white_concrete","fill 18 64 10 20 66 10 iron_block","setblock 19 65 7 sea_lantern",
                "fill 21 64 12 23 66 12 white_concrete","fill 21 64 10 23 66 10 oak_leaves[persistent=true,distance=1]","setblock 22 65 7 sea_lantern",
                "fill 6 64 16 23 64 16 black_concrete","fill 6 65 16 23 65 16 white_concrete",
                "fill 6 66 16 23 66 16 black_concrete","fill 6 67 16 23 67 16 white_concrete"),List.of());
        scene("材质验收 · 雨 / 雾","露天雨景中观察雨滴、远处白色细节和透射样本；雨是粒子/天气，雾是体积与距离衰减，不作为实心表面参与反弹。",List.of(
                "fill 0 73 0 24 73 24 air","weather rain 1000000","time set noon",
                "fill 6 64 12 18 64 12 white_concrete","setblock 8 65 12 sea_lantern","setblock 10 65 12 glass",
                "setblock 14 65 12 water","setblock 16 65 12 ice","fill 18 65 12 18 67 12 oak_leaves[persistent=true,distance=1]"),List.of());
        scene("玩家验收 · 双手 / 身体受光与遮挡","持暖色火把和冷色灵魂火把走过光源与玻璃墙；第一人称观察双手，按 F5 查看玩家身体和装备是否投影。",List.of(
                "weather clear","time set midnight","fill 0 73 0 24 73 24 stone",
                "item replace entity @a weapon.mainhand with minecraft:torch","item replace entity @a weapon.offhand with minecraft:soul_torch",
                "fill 7 64 10 7 68 10 red_concrete","fill 17 64 10 17 68 10 blue_concrete",
                "setblock 11 68 12 sea_lantern","fill 12 64 12 12 67 12 glass"),List.of());
        scene("移动清晰度验收 · 棋盘 / 细线 / 文字","先静止辨认黑白细线和招牌，再横向移动、转身和前后走动；观察原版纹理边缘是否随相机运动发糊。",List.of(
                "weather clear","time set noon",
                "fill 6 64 14 23 68 14 white_concrete",
                "fill 6 64 13 6 68 13 black_concrete","fill 8 64 13 8 68 13 black_concrete",
                "fill 10 64 13 10 68 13 black_concrete","fill 12 64 13 12 68 13 black_concrete",
                "fill 14 64 13 14 68 13 black_concrete","fill 16 64 13 16 68 13 black_concrete",
                "fill 18 64 13 18 68 13 black_concrete","fill 20 64 13 20 68 13 black_concrete",
                "fill 22 64 13 22 68 13 black_concrete","setblock 12 65 15 sea_lantern"),List.of());
        scene("介质验收 · 空气 / 水 / 嵌套玻璃","透明水槽内放普通、染色和遮光玻璃；从水外、侧面和水内检查界面恢复。/function mcrt:underwater_view 入水，/function mcrt:outside_view 回外面；按 F5 对照身体和手持灯。",List.of(
                "time set noon","fill 0 73 0 24 73 24 air","fill 11 64 11 11 67 14 air",
                "fill 6 63 9 18 68 21 glass hollow","fill 7 68 10 17 68 20 air",
                "fill 7 64 10 17 67 20 water","fill 11 64 14 11 66 14 glass",
                "fill 13 64 14 13 66 14 blue_stained_glass","fill 15 64 14 15 66 14 tinted_glass",
                "fill 7 64 20 17 64 20 black_concrete","fill 7 65 20 17 65 20 white_concrete",
                "fill 7 66 20 17 66 20 black_concrete","setblock 8 65 18 sea_lantern",
                "item replace entity @a weapon.mainhand with minecraft:torch",
                "item replace entity @a weapon.offhand with minecraft:soul_torch","tp @a 12.5 64 3.5 0 8"),List.of());
        scene("介质验收 · 浸水台阶 / 玻璃板 / 流动水","左侧浸水台阶应保留实心部分及空腔里的水；中间玻璃板保留原版形状；右侧坡面水流不应出现开放边界或退场残留。",List.of(
                "time set noon","fill 11 64 11 11 67 14 air",
                "fill 6 63 10 10 63 16 glass","fill 6 64 10 6 66 16 glass","fill 10 64 10 10 66 16 glass",
                "fill 6 64 10 10 66 10 glass","fill 6 64 16 10 66 16 glass","fill 7 64 11 9 65 15 water",
                "fill 7 64 12 9 64 12 oak_stairs[facing=north,waterlogged=true]",
                "fill 12 64 12 12 67 12 blue_stained_glass_pane[north=true,south=true]",
                "fill 14 63 10 18 63 18 white_concrete","fill 14 64 10 14 65 18 glass",
                "fill 18 64 10 18 65 18 glass","fill 14 64 18 18 65 18 glass",
                "setblock 16 64 10 water","setblock 8 67 14 sea_lantern","setblock 16 67 15 sea_lantern",
                "tp @a 12.5 64 3.5 0 8"),List.of());
        scene("界面验收 · 水下斜视 / 全反射","出生在水中，先观察水面再抬头、降低视线或向上游出；检查水面反射与折射切换、离水恢复。切换第一和第三人称检查玩家及装备。",List.of(
                "time set noon","fill 0 73 0 24 73 24 air","fill 11 64 11 11 67 14 air",
                "fill 6 63 9 18 68 21 glass hollow","fill 7 68 10 17 68 20 air",
                "fill 7 64 10 17 67 20 water","fill 7 64 20 17 65 20 red_concrete",
                "fill 7 66 20 17 67 20 blue_concrete","setblock 8 64 12 sea_lantern",
                "item replace entity @a weapon.mainhand with minecraft:torch","tp @a 12.5 64.6 13.5 0 -20"),List.of());
    }
    private static void writePack(Path source) {
        try {
            Path root=source.resolve("datapacks/mcrt-gallery");
            var version=SharedConstants.getCurrentVersion().packVersion(PackType.SERVER_DATA);
            write(root.resolve("pack.mcmeta"),JSON.toJson(Map.of("pack",Map.of("description","MCVulkanRT human acceptance","min_format",List.of(version.major(),version.minor()),"max_format",List.of(version.major(),version.minor())))));
            Path functions=root.resolve("data/mcrt/function");
            // Gallery-only policy: neighbour updates and killed frames/mobs must not
            // create untagged luminous items. Explicitly summoned item tests still work.
            write(functions.resolve("no_drops.mcfunction"),"gamerule minecraft:block_drops false\ngamerule minecraft:entity_drops false\ngamerule minecraft:mob_drops false");
            write(functions.resolve("clear_loose_items.mcfunction"),"kill @e[type=minecraft:item,tag=!mcrt,x=0,y=62,z=0,dx=24,dy=12,dz=24]");
            write(functions.resolve("clear_sources.mcfunction"),"function mcrt:no_drops\nkill @e[tag=mcrt]\nclear @a\nfunction mcrt:clear_loose_items");
            var index=new ArrayList<String>();
            var next=new ArrayList<String>(List.of("scoreboard players add #scene mcrt 1","execute if score #scene mcrt matches "+SCENES.size()+".. run scoreboard players set #scene mcrt 0"));
            var prev=new ArrayList<String>(List.of("scoreboard players remove #scene mcrt 1","execute if score #scene mcrt matches ..-1 run scoreboard players set #scene mcrt "+(SCENES.size()-1)));
            var tick=new ArrayList<String>(List.of("scoreboard players add #clock mcrt 1","execute if score #clock mcrt matches 101.. run scoreboard players set #clock mcrt 0"));
            var off=new ArrayList<String>(List.of("scoreboard players set #power mcrt 0","function mcrt:clear_sources","fill 6 64 10 18 69 18 air","function mcrt:clear_loose_items"));
            for(int i=0;i<SCENES.size();i++) if(SCENES.get(i).title().startsWith("太阳")) off.add("execute if score #scene mcrt matches "+i+" run time set midnight");
            else if(SCENES.get(i).title().startsWith("月亮")) off.add("execute if score #scene mcrt matches "+i+" run time set noon");
            write(functions.resolve("off.mcfunction"),String.join("\n",off));
            write(functions.resolve("toggle.mcfunction"),"execute if score #power mcrt matches 0 run function mcrt:current\nexecute if score #power mcrt matches 1 run function mcrt:off\n");
            // Snapshot the prior state so re-enabling does not immediately execute the OFF branch.
            write(functions.resolve("toggle.mcfunction"),"scoreboard players operation #old mcrt = #power mcrt\nexecute if score #old mcrt matches 0 run function mcrt:current\nexecute if score #old mcrt matches 1 run function mcrt:off\n");
            var current=new ArrayList<String>();
            for(int i=0;i<SCENES.size();i++) {
                Scene scene=SCENES.get(i);
                String select="execute if score #scene mcrt matches "+i+" run function mcrt:scene/"+i;
                next.add(select);prev.add(select);current.add(select);
                var commands=new ArrayList<String>(List.of("function mcrt:clear_sources","weather clear","time set midnight",
                        "fill 1 64 6 23 72 23 air","fill 0 73 0 24 73 24 stone","fill 6 63 10 18 63 18 white_concrete",
                        "fill 11 64 11 11 67 14 stone","function mcrt:clear_loose_items","scoreboard players set #power mcrt 1","scoreboard players set #clock mcrt 0"));
                commands.add("scoreboard players set #scene mcrt "+i);
                commands.addAll(scene.setup());
                String label=(i+1)+"/"+SCENES.size()+" · "+scene.title();
                commands.add("title @a clear");
                commands.add("tellraw @a "+JSON.toJson(Map.of("text",label+"\n"+scene.detail()+"\n/function mcrt:next  /function mcrt:prev  /function mcrt:toggle","color","aqua")));
                write(functions.resolve("scene/"+i+".mcfunction"),String.join("\n",commands));
                tick.add("execute if score #scene mcrt matches "+i+" run title @a actionbar "+JSON.toJson(Map.of("text",label+" | 左：上一项  中：下一项  右：开关","color","aqua")));
                for(var command:scene.tick()) tick.add("execute if score #scene mcrt matches "+i+" run "+command);
                index.add((i+1)+". "+scene.title()+" — "+scene.detail());
            }
            write(functions.resolve("next.mcfunction"),String.join("\n",next));write(functions.resolve("prev.mcfunction"),String.join("\n",prev));
            write(functions.resolve("current.mcfunction"),String.join("\n",current));write(functions.resolve("tick.mcfunction"),String.join("\n",tick));
            int homeScene=0;
            for(int i=0;i<SCENES.size();i++) if(SCENES.get(i).title().startsWith("材质验收 · 玻璃")) { homeScene=i; break; }
            write(functions.resolve("home.mcfunction"),"function mcrt:scene/"+homeScene+"\ntp @s 12.5 64 3.5 0 8\n");
            write(functions.resolve("steady_soul.mcfunction"),"function mcrt:scene/6");
            write(functions.resolve("steady_anchor.mcfunction"),"function mcrt:scene/7");
            write(functions.resolve("steady_torch.mcfunction"),"function mcrt:scene/8");
            write(functions.resolve("particle_energy.mcfunction"),"function mcrt:scene/9");
            write(functions.resolve("state_changes.mcfunction"),"function mcrt:scene/4");
            write(functions.resolve("golem.mcfunction"),"function mcrt:scene/1");
            write(functions.resolve("golem_pause.mcfunction"),"scoreboard players set #power mcrt 0");
            write(functions.resolve("golem_resume.mcfunction"),"scoreboard players set #power mcrt 1");
            write(functions.resolve("underwater_view.mcfunction"),"tp @s 9.5 64.6 12.5 0 -5");
            write(functions.resolve("outside_view.mcfunction"),"tp @s 12.5 64 3.5 0 8");
            var shortcuts=Map.ofEntries(Map.entry("entities","实体 ·"),Map.entry("particles","粒子 ·"),Map.entry("blocks","方块 ·"),
                    Map.entry("beacons","彩色信标"),Map.entry("sun","太阳"),Map.entry("moon","月亮"),Map.entry("moving","移动掉落物"),
                    Map.entry("materials","材质验收 · 玻璃"),Map.entry("media","介质验收 · 空气"),
                    Map.entry("waterlogged","介质验收 · 浸水"),Map.entry("total_reflection","界面验收 · 水下"));
            for(var shortcut:shortcuts.entrySet()) for(int i=0;i<SCENES.size();i++) if(SCENES.get(i).title().startsWith(shortcut.getValue())) {
                write(functions.resolve(shortcut.getKey()+".mcfunction"),"function mcrt:scene/"+i); break;
            }
            String load="gamerule minecraft:send_command_feedback false\ngamerule minecraft:command_block_output false\nfunction mcrt:no_drops\nfunction mcrt:clear_loose_items\n";
            for(int x:new int[]{10,12,14}) {
                String function=x==10?"toggle":x==12?"next":"prev";
                load+="setblock "+x+" 64 5 minecraft:command_block{Command:\"function mcrt:"+function+"\"}\nsetblock "+x+" 65 5 minecraft:stone_button[face=floor]\n";
            }
            write(functions.resolve("load.mcfunction"),load);
            write(root.resolve("data/minecraft/tags/function/tick.json"),"{\"values\":[\"mcrt:tick\"]}");
            write(root.resolve("data/minecraft/tags/function/load.json"),"{\"values\":[\"mcrt:load\"]}");
            write(project("build/lighting-gallery-scenes.txt"),String.join("\n",index));
        }catch(IOException failure){throw new IllegalStateException(failure);}
    }
    private static Path project(String relative) { return Path.of(System.getProperty("mcvulkanrt.projectDir")).resolve(relative).toAbsolutePath().normalize(); }
    private static void write(Path path,String text) throws IOException {
        Files.createDirectories(path.getParent());Files.writeString(path,text+"\n",StandardCharsets.UTF_8);
    }
}

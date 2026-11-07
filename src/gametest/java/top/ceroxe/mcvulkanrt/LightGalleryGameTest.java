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
        Path source;
        try(var world=context.worldBuilder().adjustSettings(creator->{
            var flat=creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat));
            creator.setName("RT V4 彩色全光源验收"); creator.setAllowCommands(true);creator.setSeed("20261026");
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
                    button(server,14,"function mcv4:prev");button(server,12,"function mcv4:next");button(server,10,"function mcv4:toggle");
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
                                    "execute if score #power mcv4 matches 1 run particle "+id+" 8.5 65.5 12.5 .25 .25 .25 .01 2 force"));
                        }
                        particle.remove();
                    }
                    client.particleEngine.clearParticles();
                });
                writePack(source);
                world.getServer().runCommand("reload");
                world.getServer().waitFor(server->server.getFunctions().get(Identifier.fromNamespaceAndPath("mcv4","next")).isPresent(),400);
                world.getServer().runCommand("scoreboard objectives add mcv4 dummy");
                world.getServer().runCommand("scoreboard players set #scene mcv4 0");
                world.getServer().runCommand("function mcv4:scene/0");
                context.waitFor(client->ClientBlockLights.pendingChunks()==0 && TerrainRenderer.deliveredFrames()>10,600);
                context.waitTicks(30);
                context.takeScreenshot("v4-gallery-initial");
                MCVulkanRTClient.LOG.info("V4_GALLERY_BUILT: scenes={}, emittingBlocks={}, emittingParticleTypes={}, source={}",SCENES.size(),blockCount,SCENES.size()-particlesBefore,source);
                // Persist all player/chunk/pack state before copying; the normal client owns the later human session.
                // close() below joins the integrated server and its normal full save.
            } finally { world.getServer().runOnServer(server->server.halt(false)); }
        }
        Path target=Path.of("../../../run/saves/RT-V4-Light-Gallery").toAbsolutePath().normalize();
        if(Files.exists(target)) target=target.resolveSibling("RT-V4-Light-Gallery-"+System.currentTimeMillis());
        try {
            try(var files=Files.walk(source)) {
                for(var from:files.toList()) {
                    var to=target.resolve(source.relativize(from));
                    if(Files.isDirectory(from)) Files.createDirectories(to);
                    else if(!from.getFileName().toString().equals("session.lock")) Files.copy(from,to);
                }
            }
            Files.writeString(Path.of("../../../build/v4-gallery-path.txt"),target.toString(),StandardCharsets.UTF_8);
        }catch(IOException failure){throw new IllegalStateException("Could not export gallery",failure);}
        MCVulkanRTClient.LOG.info("V4_GALLERY_EXPORTED: {}",target);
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
        scene("欢迎 · 暖火把 / 冷色灵魂火把","左按钮上一项，中按钮下一项，右按钮光源开关；鼠标/WASD/E/Esc 正常",List.of(
                "setblock 8 64 12 stone","setblock 8 65 12 torch","setblock 16 64 12 stone","setblock 16 65 12 soul_torch"),List.of());
        scene("双手 · 暖火把 + 冷色灵魂火把","走近白地板观察手持灯；切换物品或按右按钮熄灭",List.of(
                "item replace entity @a weapon.mainhand with minecraft:torch","item replace entity @a weapon.offhand with minecraft:soul_torch"),List.of());
        scene("装备 · 发光方块","头部装备不改变发光模型的数据来源",List.of("item replace entity @a armor.head with minecraft:sea_lantern"),List.of());
        scene("移动掉落物 · 蓝色动态照明","光源自行左右移动；阴影应随之移动，镜头由你控制",List.of(
                "summon minecraft:item 7.5 65.5 12.5 {Tags:[\"mcv4\",\"mcv4moving\"],Item:{id:\"minecraft:soul_torch\",count:1},NoGravity:1b,PickupDelay:32767}"),List.of(
                "execute if score #power mcv4 matches 1 as @e[tag=mcv4moving] at @s run tp @s ~.035 ~ ~",
                "execute as @e[tag=mcv4moving,x=18,dx=10] run tp @s 7.5 65.5 12.5"));
        scene("物品展示框与荧光展示框","普通框里的发光物品与荧光框固有发光分别参与追踪",List.of(
                "setblock 8 65 13 stone","summon minecraft:item_frame 8 65 12 {Tags:[\"mcv4\"],Facing:2b,Item:{id:\"minecraft:torch\",count:1}}",
                "setblock 16 65 13 stone","summon minecraft:glow_item_frame 16 65 12 {Tags:[\"mcv4\"],Facing:2b,Item:{id:\"minecraft:soul_torch\",count:1}}"),List.of());
        scene("展示实体 · block_display / item_display","原生展示状态和实际物品模型发光",List.of(
                "summon minecraft:block_display 8 65 12 {Tags:[\"mcv4\"],block_state:{Name:\"minecraft:sea_lantern\"}}",
                "summon minecraft:item_display 16 65 12 {Tags:[\"mcv4\"],item:{id:\"minecraft:soul_torch\",count:1}}"),List.of());
        String[][] mobs={{"blaze","烈焰人"},{"magma_cube","岩浆怪"},{"glow_squid","发光鱿鱼"},{"allay","悦灵"},{"vex","恼鬼"},
                {"spider","蜘蛛发光眼睛"},{"cave_spider","洞穴蜘蛛发光眼睛"},{"enderman","末影人发光眼睛"},{"phantom","幻翼发光眼睛"},
                {"warden","监守者动态发光图层"},{"breeze","旋风人发光眼睛"},{"copper_golem","铜傀儡发光眼睛"},
                {"creaking","嘎枝活动发光眼睛"},{"wither","凋灵固有光"}};
        for(var mob:mobs) scene("实体 · "+mob[1],"观察颜色及柱后遮挡；实体几何本版仍由原版绘制",List.of(
                "summon minecraft:"+mob[0]+" 8.5 64 12.5 {Tags:[\"mcv4\"],NoAI:1b,NoGravity:1b,Invulnerable:1b,PersistenceRequired:1b,Size:1}"),List.of());
        scene("燃烧实体","真实可见火焰及其暖色动态光",List.of(
                "summon minecraft:pig 8.5 64 12.5 {Tags:[\"mcv4\"],NoAI:1b,NoGravity:1b,Invulnerable:1b,Fire:32767s,HasVisualFire:1b}"),List.of());
        scene("普通实体反例","猪没有固有发光，不应自行照亮地板；发光轮廓也不等于光源",List.of(
                "summon minecraft:pig 8.5 64 12.5 {Tags:[\"mcv4\"],NoAI:1b,NoGravity:1b,Invulnerable:1b,Glowing:1b}"),List.of());
        String[][] projectiles={{"fireball","火球"},{"small_fireball","小火球"},{"dragon_fireball","龙息火球"},{"shulker_bullet","潜影贝导弹"},{"wither_skull","凋灵之首"},{"experience_orb","经验球"}};
        for(var projectile:projectiles) scene("动态实体 · "+projectile[1],"复用对应原版 renderer 的固有发光查询",List.of(
                "summon minecraft:"+projectile[0]+" 8.5 65.5 12.5 {Tags:[\"mcv4\"],NoGravity:1b,Invulnerable:1b,Motion:[0.0d,0.0d,0.0d],Value:7}"),List.of());
        scene("彩色信标 · 蓝 / 红光柱","实际染色玻璃分段颜色；光柱向外照明并被地形挡住",List.of(
                "fill 7 63 11 9 63 13 iron_block","setblock 8 64 12 beacon","setblock 8 67 12 blue_stained_glass",
                "fill 15 63 11 17 63 13 iron_block","setblock 16 64 12 beacon","setblock 16 67 12 red_stained_glass",
                "fill 7 73 11 9 73 13 air","fill 15 73 11 17 73 13 air"),List.of());
        scene("末地水晶光束","真实带目标的水晶光束作为发光体；不是材质反射",List.of(
                "summon minecraft:end_crystal 8.5 65 12.5 {Tags:[\"mcv4\"],Invulnerable:1b,ShowBottom:0b,beam_target:[I;17,68,15]}"),List.of());
        scene("守卫者光束","真实目标连接；颜色随攻击蓄力变化",List.of(
                "summon minecraft:guardian 8.5 65 12.5 {Tags:[\"mcv4\",\"mcv4guardian\"],NoGravity:1b,Invulnerable:1b,PersistenceRequired:1b}",
                "summon minecraft:squid 16.5 65 12.5 {Tags:[\"mcv4\"],NoGravity:1b,Invulnerable:1b}"),List.of());
        scene("闪电 · 周期性瞬时光源","每几秒召唤一次真实闪电；闪烁期间应出现遮挡",List.of("fill 0 73 0 24 73 24 air"),List.of(
                "execute if score #power mcv4 matches 1 if score #clock mcv4 matches 1 run summon minecraft:lightning_bolt 8.5 64 12.5 {Tags:[\"mcv4\"]}"));
        scene("太阳 · 斜阳遮挡","露天日间；石柱和顶盖应投下方向一致的影子",List.of(
                "fill 0 73 0 24 73 24 air","time set 9000","fill 6 70 14 10 70 18 stone"),List.of());
        scene("月亮 · 月光遮挡","露天满月；天空、日月和地形纹理仍由原版绘制",List.of(
                "fill 0 73 0 24 73 24 air","time set midnight","fill 6 70 14 10 70 18 stone"),List.of());
        scene("红石灯 · 开关","灯关闭、重新开启时光照与阴影应同步更新",List.of(
                "setblock 8 64 12 redstone_block","setblock 8 65 12 redstone_lamp[lit=true]"),List.of());
    }
    private static void writePack(Path source) {
        try {
            Path root=source.resolve("datapacks/mcv4-gallery");
            var version=SharedConstants.getCurrentVersion().packVersion(PackType.SERVER_DATA);
            write(root.resolve("pack.mcmeta"),JSON.toJson(Map.of("pack",Map.of("description","MCVulkanRT V4 human acceptance","min_format",List.of(version.major(),version.minor()),"max_format",List.of(version.major(),version.minor())))));
            Path functions=root.resolve("data/mcv4/function");
            // Gallery-only policy: neighbour updates and killed frames/mobs must not
            // create untagged luminous items. Explicitly summoned item tests still work.
            write(functions.resolve("no_drops.mcfunction"),"gamerule minecraft:block_drops false\ngamerule minecraft:entity_drops false\ngamerule minecraft:mob_drops false");
            write(functions.resolve("clear_loose_items.mcfunction"),"kill @e[type=minecraft:item,tag=!mcv4,x=0,y=62,z=0,dx=24,dy=12,dz=24]");
            write(functions.resolve("clear_sources.mcfunction"),"function mcv4:no_drops\nkill @e[tag=mcv4]\nclear @a\nfunction mcv4:clear_loose_items");
            var index=new ArrayList<String>();
            var next=new ArrayList<String>(List.of("scoreboard players add #scene mcv4 1","execute if score #scene mcv4 matches "+SCENES.size()+".. run scoreboard players set #scene mcv4 0"));
            var prev=new ArrayList<String>(List.of("scoreboard players remove #scene mcv4 1","execute if score #scene mcv4 matches ..-1 run scoreboard players set #scene mcv4 "+(SCENES.size()-1)));
            var tick=new ArrayList<String>(List.of("scoreboard players add #clock mcv4 1","execute if score #clock mcv4 matches 101.. run scoreboard players set #clock mcv4 0"));
            var off=new ArrayList<String>(List.of("scoreboard players set #power mcv4 0","function mcv4:clear_sources","fill 6 64 10 18 69 18 air","function mcv4:clear_loose_items"));
            for(int i=0;i<SCENES.size();i++) if(SCENES.get(i).title().startsWith("太阳")) off.add("execute if score #scene mcv4 matches "+i+" run time set midnight");
            else if(SCENES.get(i).title().startsWith("月亮")) off.add("execute if score #scene mcv4 matches "+i+" run time set noon");
            write(functions.resolve("off.mcfunction"),String.join("\n",off));
            write(functions.resolve("toggle.mcfunction"),"execute if score #power mcv4 matches 0 run function mcv4:current\nexecute if score #power mcv4 matches 1 run function mcv4:off\n");
            // Snapshot the prior state so re-enabling does not immediately execute the OFF branch.
            write(functions.resolve("toggle.mcfunction"),"scoreboard players operation #old mcv4 = #power mcv4\nexecute if score #old mcv4 matches 0 run function mcv4:current\nexecute if score #old mcv4 matches 1 run function mcv4:off\n");
            var current=new ArrayList<String>();
            for(int i=0;i<SCENES.size();i++) {
                Scene scene=SCENES.get(i);
                String select="execute if score #scene mcv4 matches "+i+" run function mcv4:scene/"+i;
                next.add(select);prev.add(select);current.add(select);
                var commands=new ArrayList<String>(List.of("function mcv4:clear_sources","weather clear","time set midnight",
                        "fill 1 64 6 23 72 23 air","fill 0 73 0 24 73 24 stone","fill 6 63 10 18 63 18 white_concrete",
                        "fill 11 64 11 11 67 14 stone","function mcv4:clear_loose_items","scoreboard players set #power mcv4 1","scoreboard players set #clock mcv4 0"));
                commands.add("scoreboard players set #scene mcv4 "+i);
                commands.addAll(scene.setup());
                String label=(i+1)+"/"+SCENES.size()+" · "+scene.title();
                commands.add("title @a clear");
                commands.add("tellraw @a "+JSON.toJson(Map.of("text",label+"\n"+scene.detail()+"\n/function mcv4:next  /function mcv4:prev  /function mcv4:toggle","color","aqua")));
                write(functions.resolve("scene/"+i+".mcfunction"),String.join("\n",commands));
                tick.add("execute if score #scene mcv4 matches "+i+" run title @a actionbar "+JSON.toJson(Map.of("text",label+" | 左：上一项  中：下一项  右：开关","color","aqua")));
                for(var command:scene.tick()) tick.add("execute if score #scene mcv4 matches "+i+" run "+command);
                index.add((i+1)+". "+scene.title()+" — "+scene.detail());
            }
            write(functions.resolve("next.mcfunction"),String.join("\n",next));write(functions.resolve("prev.mcfunction"),String.join("\n",prev));
            write(functions.resolve("current.mcfunction"),String.join("\n",current));write(functions.resolve("tick.mcfunction"),String.join("\n",tick));
            write(functions.resolve("home.mcfunction"),"scoreboard players set #scene mcv4 0\nfunction mcv4:scene/0\ntp @s 12.5 64 3.5 0 8\n");
            var shortcuts=Map.of("entities","实体 ·","particles","粒子 ·","blocks","方块 ·","beacons","彩色信标","sun","太阳","moon","月亮","moving","移动掉落物");
            for(var shortcut:shortcuts.entrySet()) for(int i=0;i<SCENES.size();i++) if(SCENES.get(i).title().startsWith(shortcut.getValue())) {
                write(functions.resolve(shortcut.getKey()+".mcfunction"),"function mcv4:scene/"+i); break;
            }
            String load="gamerule minecraft:send_command_feedback false\ngamerule minecraft:command_block_output false\nfunction mcv4:no_drops\nfunction mcv4:clear_loose_items\n";
            for(int x:new int[]{10,12,14}) {
                String function=x==10?"toggle":x==12?"next":"prev";
                load+="setblock "+x+" 64 5 minecraft:command_block{Command:\"function mcv4:"+function+"\"}\nsetblock "+x+" 65 5 minecraft:stone_button[face=floor]\n";
            }
            write(functions.resolve("load.mcfunction"),load);
            write(root.resolve("data/minecraft/tags/function/tick.json"),"{\"values\":[\"mcv4:tick\"]}");
            write(root.resolve("data/minecraft/tags/function/load.json"),"{\"values\":[\"mcv4:load\"]}");
            write(Path.of("../../../build/v4-gallery-scenes.txt"),String.join("\n",index));
        }catch(IOException failure){throw new IllegalStateException(failure);}
    }
    private static void write(Path path,String text) throws IOException {
        Files.createDirectories(path.getParent());Files.writeString(path,text+"\n",StandardCharsets.UTF_8);
    }
}

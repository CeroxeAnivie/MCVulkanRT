package top.ceroxe.mcvulkanrt;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Set;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** Same receiver pixels and torch, varying only the four touching blockers. */
final class TorchCornerGameTest {
    private static final int HEIGHT = 8;
    static void run(ClientGameTestContext context) {
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var flat = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat)); creator.setGenerateStructures(false); creator.setAllowCommands(true);
        }).create()) {
            try {
                context.runOnClient(c -> {c.options.fov().set(70); c.options.fovEffectScale().set(0.0); c.options.bobView().set(false);
                    c.options.vignette().set(false); c.options.renderDistance().set(Integer.getInteger("mcvulkanrt.benchmarkRenderDistance", 12));});
                context.getInput().pressKey(options -> options.keyToggleGui);
                for (String command : new String[]{"gamerule minecraft:advance_time false", "gamerule minecraft:spawn_mobs false", "time set 114000", "weather clear", "gamemode spectator @a"}) world.getServer().runCommand(command);
                var source = new BlockPos[1];
                String fixtureSlab = System.getProperty("mcvulkanrt.modelGlassFixtureSlab");
                world.getServer().runOnServer(s -> {
                    var p=s.getPlayerList().getPlayers().getFirst(); var level=s.overworld();
                    int x=p.blockPosition().getX(), z=p.blockPosition().getZ();
                    var t=source[0]=new BlockPos(x,level.getHeight(Heightmap.Types.WORLD_SURFACE,x,z)+4,z);
                    for(int i=-8;i<=8;i++)for(int j=-8;j<=8;j++)level.setBlockAndUpdate(t.offset(i,-1,j), Blocks.CONCRETE.pick(DyeColor.WHITE).defaultBlockState());
                    level.setBlockAndUpdate(t,(fixtureSlab == null ? Blocks.TORCH : Blocks.SEA_LANTERN).defaultBlockState());
                    if (fixtureSlab != null) {
                        var slab = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getOptional(net.minecraft.resources.Identifier.parse(fixtureSlab)).orElseThrow();
                        for (int i = -2; i <= 2; i++) level.setBlockAndUpdate(t.offset(1,-1,i), slab.defaultBlockState());
                    }
                    p.teleportTo(level,x+.5,t.getY()+HEIGHT-p.getEyeHeight(),z+.5,Set.of(),0,90,true);
                });
                var t=source[0]; var ring=new BlockPos[]{t.east(),t.south(),t.west(),t.north()};
                var dye=new DyeColor[]{DyeColor.RED,DyeColor.LIME,DyeColor.BLUE,DyeColor.YELLOW};
                var frames=new BufferedImage[fixtureSlab == null ? 4 : 5];
                for(int i=0;i<frames.length;i++) {
                    int mode=i;
                    world.getServer().runOnServer(s -> {
                        for(int j=0;j<4;j++)s.overworld().setBlockAndUpdate(ring[j],wall(mode,j,dye,fixtureSlab != null).defaultBlockState());
                        if(fixtureSlab != null && mode == 4) {
                            // Connect the panel across the lamp face, atop the supplied half slab.
                            for (int dz : new int[]{-1,1}) s.overworld().setBlockAndUpdate(ring[0].offset(0,0,dz),Blocks.STAINED_GLASS_PANE.black().defaultBlockState());
                        }
                    });
                    world.getConnection().waitForChunksRender(false,2400);
                    context.waitFor(c -> {
                        var camera=TerrainBridge.cameraFrame(); var scene=TerrainBridge.snapshot();
                        if(camera==null||scene==null||!scene.complete()||Math.abs(camera.y()-t.getY()-HEIGHT)>.01||c.level==null)return false;
                        for(int j=0;j<4;j++)if(!c.level.getBlockState(ring[j]).is(wall(mode,j,dye,fixtureSlab != null)))return false;
                        return true;
                    },2400);
                    long before=TerrainRenderer.tracedFrames();context.waitFor(c -> {
                        var status=RenderStatus.current();
                        if(status.mode()==RenderStatus.Mode.FALLBACK||status.mode()==RenderStatus.Mode.DISABLED)throw new AssertionError(status);
                        return status.mode()==RenderStatus.Mode.ACTIVE&&TerrainRenderer.tracedFrames()>=before+8
                                &&top.ceroxe.mcvulkanrt.bridge.WorldBounceField.settled(c.level);
                    },12000);
                    if(Boolean.getBoolean("mcvulkanrt.captureSettledLighting")){
                        var out=java.nio.file.Path.of("lighting-evidence","mode-"+mode);
                        context.runOnClient(c->top.ceroxe.mcvulkanrt.bridge.WorldFrameCapture.request(out));
                        context.waitFor(c->java.nio.file.Files.exists(out.resolve("13-world-final.png")),300);
                    }
                    try { frames[i]=ImageIO.read(context.takeScreenshot("torch-corner-"+mode).toFile()); }
                    catch(IOException e){throw new AssertionError(e);}
                }
                if(fixtureSlab == null) verify(frames);
                else verifyModelGlass(frames);
            } finally { world.getServer().runOnServer(s -> s.halt(false)); }
        }
    }

    private static net.minecraft.world.level.block.Block wall(int mode,int side,DyeColor[] dye,boolean modelFixture){
        if(modelFixture) return switch(mode){
            case 0 -> Blocks.AIR;
            case 1 -> Blocks.STAINED_GLASS.black();
            case 2 -> Blocks.CONCRETE.pick(DyeColor.BLACK);
            case 3 -> Blocks.TINTED_GLASS;
            default -> Blocks.STAINED_GLASS_PANE.black();
        };
        if(mode==0 || mode==3 && side==0)return Blocks.AIR;
        return mode==1?Blocks.STAINED_GLASS.pick(dye[side]):Blocks.CONCRETE.pick(DyeColor.BLACK);
    }

    private static void verifyModelGlass(BufferedImage[] frames){
        int h=frames[0].getHeight(), w=frames[0].getWidth();
        double scale=h/(2.0*(HEIGHT+1)*Math.tan(Math.toRadians(35)));
        int cx=w/2-(int)Math.round(3*scale),cy=h/2;
        double[] light=new double[frames.length];
        for(int i=0;i<frames.length;i++)for(int y=cy-4;y<=cy+4;y++)for(int x=cx-4;x<=cx+4;x++){
            int rgb=frames[i].getRGB(x,y);
            light[i]+=((rgb>>16&255)+(rgb>>8&255)+(rgb&255))/(3.0*81);
        }
        MCVulkanRTClient.LOG.info("MODEL_GLASS_FLOOR air, stained, solid, tinted, connected pane: {}",java.util.Arrays.toString(light));
        if(light[0]-light[2]<10)throw new AssertionError("Scene does not distinguish an opening from a solid wall");
        for(int i:new int[]{1,3,4})if(light[i]<=light[2]+3)throw new AssertionError("Glass fixture "+i+" casts a solid shadow");
        MCVulkanRTClient.LOG.info("MODEL_GLASS_PASS");
    }

    private static void verify(BufferedImage[] frames){
        int w=frames[0].getWidth(),h=frames[0].getHeight(); double scale=h/(2.0*HEIGHT*Math.tan(Math.toRadians(35)));
        int[] solid=new int[4], glass=new int[4], diagonals=new int[4];int open=0,openLit=0;
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){
            double dx=(x+.5-w*.5)/scale,dz=(y+.5-h*.5)/scale; double a=Math.abs(dx),b=Math.abs(dz);
            if(Math.max(a,b)<2||Math.max(a,b)>3.8)continue;
            int reference=frames[0].getRGB(x,y);
            if(dx < -2 && b<a*.25){open++;if(distance(reference,frames[3].getRGB(x,y))<=10)openLit++;}
            if(Math.abs(a-b)>.065)continue;
            int quadrant=(dx>0?1:0)+(dz>0?2:0);diagonals[quadrant]++;
            if(distance(reference,frames[2].getRGB(x,y))<=10)solid[quadrant]++;
            if(distance(reference,frames[1].getRGB(x,y))<=10)glass[quadrant]++;
        }
        MCVulkanRTClient.LOG.info("TORCH_CORNER_COUNTS: samples={} unfilteredGlass={} unblockedSolid={} open={}/{}",diagonals,glass,solid,openLit,open);
        for(int q=0;q<4;q++)if(diagonals[q]<16||glass[q]!=0||solid[q]!=0)throw new AssertionError("Unfiltered diagonal quadrant "+q+": glass="+glass[q]+" solid="+solid[q]);
        if(open<32||openLit<open*.95)throw new AssertionError("Real opening lost light: "+openLit+"/"+open);
        // Darkness alone cannot pass: compare each dye against the opaque control on the same floor.
        int step=(int)Math.round(2.45*scale);
        assertTint(frames, w/2-step,h/2,0); // east/red
        assertTint(frames, w/2,h/2-step,1); // south/lime
        assertTint(frames, w/2+step,h/2,2); // west/blue
        assertTint(frames, w/2,h/2+step,3); // north/yellow
        checkOutwardLight(frames,scale,-1,0,0);
        checkOutwardLight(frames,scale,0,-1,1);
        checkOutwardLight(frames,scale,1,0,2);
        checkOutwardLight(frames,scale,0,1,0);
        MCVulkanRTClient.LOG.info("TORCH_CORNERS_PASS");
    }

    // On each dye axis the direct light on this flat floor should fade, never form
    // another bright lobe. Subtract the opaque control to isolate the torch.
    private static void checkOutwardLight(BufferedImage[] frames,double scale,int dx,int dy,int channel){
        double lowest=Double.POSITIVE_INFINITY,maxRise=0;
        for(int eighths=20;eighths<=40;eighths++){
            int step=(int)Math.round(eighths*scale/8),x=frames[0].getWidth()/2+dx*step,y=frames[0].getHeight()/2+dy*step;
            if(x<4||x+4>=frames[0].getWidth()||y<4||y+4>=frames[0].getHeight())break;
            int gain=0,shift=16-8*channel;
            for(int j=-4;j<=4;j++)for(int i=-4;i<=4;i++)gain+=((frames[1].getRGB(x+i,y+j)>>>shift)&255)-((frames[2].getRGB(x+i,y+j)>>>shift)&255);
            double mean=gain/81.;lowest=Math.min(lowest,mean);maxRise=Math.max(maxRise,mean-lowest);
        }
        MCVulkanRTClient.LOG.info("TORCH_AXIS_PROFILE: dx={} dy={} maxOutwardRise={}",dx,dy,maxRise);
        if(maxRise>2)throw new AssertionError("Torch brightens again on axis ("+dx+","+dy+"): "+maxRise+" channel levels");
    }

    private static void assertTint(BufferedImage[] frames,int x,int y,int dye){
        long[] gain=new long[3];
        for(int j=-8;j<=8;j++)for(int i=-8;i<=8;i++){
            int tinted=frames[1].getRGB(x+i,y+j),opaque=frames[2].getRGB(x+i,y+j);
            for(int c=0;c<3;c++){int shift=16-8*c;gain[c]+=((tinted>>>shift)&255)-((opaque>>>shift)&255);}
        }
        long target=dye==3?Math.min(gain[0],gain[1]):gain[dye];
        long other=dye==3?gain[2]:Math.max(gain[(dye+1)%3],gain[(dye+2)%3]);
        if(target<=0||target<=other)throw new AssertionError("Missing dye "+dye+" on floor: "+java.util.Arrays.toString(gain));
    }

    private static int distance(int a,int b){return Math.max(Math.abs((a>>>16&255)-(b>>>16&255)),Math.max(Math.abs((a>>>8&255)-(b>>>8&255)),Math.abs((a&255)-(b&255))));}
}

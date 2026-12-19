package top.ceroxe.mcvulkanrt.lighting;

import top.ceroxe.mcvulkanrt.RenderSettings;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import top.ceroxe.mcvulkanrt.mixin.*;
import java.util.List;

/** Observe all loaded entities and admitted live particles, including sources outside the view frustum. */
public final class ClientDynamicLights {
    private static DynamicLightBuffer buffer = new DynamicLightBuffer();
    private static Object world;
    private static int entities, items, particles, layers, beams;
    private static float moonX, moonY, moonZ, moonIntensity;
    private static double handX,handY,handZ;
    private static int handLevel,handColor;
    private static List<DynamicLightBuffer.Source> currentSources=List.of();
    private static final EquipmentSlot[] EQUIPMENT = EquipmentSlot.values();
    private static final int INTRINSIC_SLOT=0, SPECIAL_SLOT=1, ITEM_SLOT_BASE=2, LAYER_SLOT_BASE=32;
    private static final net.minecraft.resources.Identifier END_CRYSTAL_TEXTURE=
            net.minecraft.resources.Identifier.withDefaultNamespace("textures/entity/end_crystal/end_crystal.png");
    private static final net.minecraft.resources.Identifier EXPERIENCE_ORB_TEXTURE=
            net.minecraft.resources.Identifier.withDefaultNamespace("textures/entity/experience/experience_orb.png");
    private static final net.minecraft.resources.Identifier DRAGON_FIREBALL_TEXTURE=
            net.minecraft.resources.Identifier.withDefaultNamespace("textures/entity/enderdragon/dragon_fireball.png");
    private static final net.minecraft.resources.Identifier FIREBALL_TEXTURE=
            net.minecraft.resources.Identifier.withDefaultNamespace("textures/entity/fireball.png");
    private ClientDynamicLights() {}
    public static boolean hasMovingSources() { return buffer.sourceCount()>0; }
    public static int entitySources() { return entities; }
    public static int itemSources() { return items; }
    public static int particleSources() { return particles; }
    public static int layerSources() { return layers; }
    public static int beamSources() { return beams; }
    public static int rejectedSources() { return buffer.rejectedSources(); }
    public static float moonIntensity() { return moonIntensity; }
    public static top.ceroxe.mcvulkanrt.bridge.ShadowCasterVolume.Direction shadowMoon(){return new top.ceroxe.mcvulkanrt.bridge.ShadowCasterVolume.Direction(moonX,moonY,moonZ,moonIntensity>0);}
    public static void moon(float x, float y, float z, float intensity) { moonX=x; moonY=y; moonZ=z; moonIntensity=intensity; }
    public static void reset() { world=null; EntityLightStates.clear(); HeldItemLights.clear(); top.ceroxe.mcvulkanrt.bridge.PlayerShadowPolicy.clear(); buffer=new DynamicLightBuffer(); currentSources=List.of(); entities=items=particles=layers=beams=0; moonIntensity=0; }
    public static List<DynamicLightBuffer.Source> currentSources() { return currentSources; }
    public static void synchronizeWorld(net.minecraft.client.multiplayer.ClientLevel level) {
        if(world!=level){reset();world=level;}
    }
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static DynamicLightBuffer capture(BlockLightIndex.SectionRange range) {
        var client = Minecraft.getInstance();
        synchronizeWorld(client.level);
        buffer.begin(); currentSources=List.of(); entities=items=particles=layers=beams=handLevel=0;
        if (client.level == null || !RenderSettings.LOCAL_LIGHTS.enabled()
                || !RenderSettings.DYNAMIC_LIGHTS.enabled()) return buffer;
        buffer.moon(moonX,moonY,moonZ,moonIntensity);
        float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        var dispatcher = client.getEntityRenderDispatcher();
        for (var entity : client.level.entitiesForRendering()) {
            if (entity.isRemoved()) continue;
            var position = entity.getPosition(partial);
            var submittedItem=HeldItemLights.position(entity,EquipmentSlot.MAINHAND);
            var renderer = dispatcher.getRenderer(entity);
            LivingEntityRenderState state=null;
            int level;
            try (var probe = IntrinsicLightProbe.open()) {
                level = ((EntityLightAccess)renderer).mcvulkanrt$intrinsicLight(entity, BlockPos.containing(entity.getLightProbePosition(partial)));
            }
            if (level > 0) {
                int color = 0xffffff;
                if (entity.isOnFire()) color=EmissionMaterials.block(Blocks.FIRE.defaultBlockState()).rgb();
                else if (renderer instanceof LivingEntityRenderer living) {
                    state=EntityLightStates.get(living,entity,partial);
                    color=EmissionColors.texture(living.getTextureLocation(state));
                } else if(entity instanceof net.minecraft.world.entity.ExperienceOrb) color=EmissionColors.texture(EXPERIENCE_ORB_TEXTURE);
                else if(entity instanceof net.minecraft.world.entity.boss.enderdragon.EndCrystal) color=EmissionColors.texture(END_CRYSTAL_TEXTURE);
                else if(entity instanceof net.minecraft.world.entity.projectile.hurtingprojectile.DragonFireball) color=EmissionColors.texture(DRAGON_FIREBALL_TEXTURE);
                else if(entity instanceof net.minecraft.world.entity.projectile.hurtingprojectile.Fireball) color=EmissionColors.texture(FIREBALL_TEXTURE);
                else if(entity instanceof net.minecraft.world.entity.decoration.GlowItemFrame) color=0xffdca0;
                else if(entity instanceof net.minecraft.world.entity.projectile.ItemSupplier supplied) {
                    var emission=EmissionMaterials.item(supplied.getItem(),entity);
                    if(emission.level()>0)color=emission.rgb();
                }
                if (buffer.addKeyedObservation(entity,INTRINSIC_SLOT,position.x(),position.y()+entity.getBbHeight()*.55,position.z(),Math.clamp(level,0,15),color,.12f)) entities++;
            }
            if(renderer instanceof LivingEntityRenderer living) {
                var nativeLayers=((LivingLayersAccess)living).mcvulkanrt$layers();
                for(int layerIndex=0;layerIndex<nativeLayers.size();layerIndex++) if(nativeLayers.get(layerIndex) instanceof EmissionLayer light) {
                    if(state==null) state=EntityLightStates.get(living,entity,partial);
                    var emission=light.mcvulkanrt$emission(state);
                    if(emission.level()!=0) {
                        if (buffer.addKeyedObservation(entity,LAYER_SLOT_BASE+layerIndex,position.x(),position.y()+entity.getBbHeight()*.8,position.z(),emission.level(),emission.rgb(),.08f,emission.power())) layers++;
                    }
                }
            }
            if(entity instanceof LightningBolt && ((LightningAccess)entity).mcvulkanrt$flashLife()>=0) {
                LightVolumes.segment(buffer,entity,position,position.add(0,128,0),15,0xe6e6ff,range);
                entities++;
            }
            if(entity instanceof net.minecraft.world.entity.monster.Guardian guardian && guardian.getActiveAttackTarget()!=null) {
                float attack=guardian.getAttackAnimationScale(partial), energy=attack*attack;
                int color=(64+(int)(191*energy))<<16 | (32+(int)(191*energy))<<8 | (128-(int)(64*energy));
                LightVolumes.segment(buffer,entity,guardian.getEyePosition(partial),guardian.getActiveAttackTarget().getPosition(partial)
                        .add(0,guardian.getActiveAttackTarget().getBbHeight()*.5,0),15,color,range);
            }
            if(entity instanceof net.minecraft.world.entity.boss.enderdragon.EndCrystal crystal && crystal.getBeamTarget()!=null) {
                LightVolumes.segment(buffer,entity,position,net.minecraft.world.phys.Vec3.atCenterOf(crystal.getBeamTarget()),15,
                        EmissionColors.texture(net.minecraft.client.renderer.entity.EnderDragonRenderer.CRYSTAL_BEAM_LOCATION),range);
            }
            if(entity instanceof net.minecraft.world.entity.boss.enderdragon.EndCrystal) {
                if(buffer.addKeyedObservation(entity,SPECIAL_SLOT,position.x(),position.y()+.5,position.z(),10,
                        EmissionColors.texture(END_CRYSTAL_TEXTURE),.22f))entities++;
            }
            if(entity instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon dragon) {
                buffer.addKeyedObservation(entity,SPECIAL_SLOT,position.x(),position.y()+entity.getBbHeight()*.8,position.z(),8,
                        EmissionColors.texture(net.minecraft.resources.Identifier.withDefaultNamespace("textures/entity/enderdragon/dragon_eyes.png")),.2f);
                if(dragon.nearestCrystal!=null) LightVolumes.segment(buffer,entity,position,dragon.nearestCrystal.getPosition(partial),15,
                        EmissionColors.texture(net.minecraft.client.renderer.entity.EnderDragonRenderer.CRYSTAL_BEAM_LOCATION),range);
            }
            if (entity instanceof LivingEntity living) {
                for (var slot : EQUIPMENT) {
                    var stack=living.getItemBySlot(slot);
                    var held=HeldItemLights.position(entity,slot);
                    if (!stack.isEmpty()) addItem(stack,entity,slot,held==null?position.x():held.x,
                            held==null?position.y()+living.getBbHeight()*.65:held.y,held==null?position.z():held.z);
                }
            } else if (entity instanceof ItemEntity item) addItem(item.getItem(),entity,EquipmentSlot.MAINHAND,submittedItem==null?position.x():submittedItem.x,submittedItem==null?position.y()+.15:submittedItem.y,submittedItem==null?position.z():submittedItem.z);
            else if (entity instanceof ItemFrame frame) addItem(frame.getItem(),entity,EquipmentSlot.MAINHAND,submittedItem==null?position.x():submittedItem.x,submittedItem==null?position.y():submittedItem.y,submittedItem==null?position.z():submittedItem.z);
            else if (entity instanceof Display.ItemDisplay display && display.itemRenderState()!=null)
                addItem(display.itemRenderState().itemStack(),entity,EquipmentSlot.MAINHAND,submittedItem==null?position.x():submittedItem.x,submittedItem==null?position.y():submittedItem.y,submittedItem==null?position.z():submittedItem.z);
            else if(entity instanceof net.minecraft.world.entity.OminousItemSpawner spawner)
                addItem(spawner.getItem(),entity,EquipmentSlot.MAINHAND,position.x(),position.y()+entity.getBbHeight()*.5,position.z());
            else if(entity instanceof net.minecraft.world.entity.projectile.ItemSupplier supplied)
                addItem(supplied.getItem(),entity,EquipmentSlot.MAINHAND,position.x(),position.y()+entity.getBbHeight()*.5,position.z());
            else if (entity instanceof Display.BlockDisplay display && display.blockRenderState()!=null) {
                var emission=EmissionMaterials.block(display.blockRenderState().blockState());
                buffer.addKeyedObservation(entity,SPECIAL_SLOT,position.x()+.5,position.y()+.5,position.z()+.5,emission.level(),emission.rgb(),.25f);
            }
        }
        // The first-person camera entity is not necessarily in the render iteration in every backend.
        // ClientLevel's normal collection does include the local player; do not add it twice.
        if (RenderSettings.PARTICLE_LIGHTS.enabled()) try (var probe = IntrinsicLightProbe.open()) {
            for (var group : ((ParticleEngineAccess)client.particleEngine).mcvulkanrt$groups().values()) {
                for (var particle : ((ParticleGroupAccess)group).mcvulkanrt$particles()) {
                    int before=buffer.sourceCount();
                    if(particle instanceof ItemPickupLight pickup){
                        var model=pickup.mcvulkanrt$itemModel();var pos=pickup.mcvulkanrt$position(partial);
                        var emission=model==null?EmissionMaterials.NONE:EmissionMaterials.itemModel(model);
                        if(emission.level()>0)buffer.addObserved(particle,pos.x,pos.y,pos.z,emission.level(),emission.rgb(),.06f);
                    } else ((ParticleEmitter)particle).mcvulkanrt$capture(buffer,partial,range);
                    particles+=buffer.sourceCount()-before;
                }
            }
        }
        int beforeBeams=buffer.sourceCount();
        if (RenderSettings.BEACON_LIGHTS.enabled()) ClientBlockLights.captureBeams(buffer,range);
        beams=buffer.sourceCount()-beforeBeams;
        LightSources.capture(client.level,partial,buffer);
        currentSources=buffer.snapshot();
        return buffer;
    }
    private static void addItem(ItemStack stack, Entity owner, EquipmentSlot slot, double x, double y, double z) {
        if (!RenderSettings.ITEM_LIGHTS.enabled()) return;
        var emission=EmissionMaterials.item(stack,owner);
        if(emission.level()==0) return;
        if(emission.level()>handLevel && owner==Minecraft.getInstance().getCameraEntity()
                && (slot==EquipmentSlot.MAINHAND || slot==EquipmentSlot.OFFHAND)) {
            handX=x;handY=y;handZ=z;handLevel=emission.level();handColor=emission.rgb();
        }
        if (buffer.addKeyedObservation(owner,ITEM_SLOT_BASE+slot.ordinal(),x,y,z,emission.level(),emission.rgb(),
                HeldItemLights.radius(owner,slot))) items++;
    }

    /** Reuse the admitted camera equipment sample for the short air path around the eye. */
    public static void writeHandScattering(java.nio.ByteBuffer out, net.minecraft.world.phys.Vec3 eye) {
        double dx=handX-eye.x,dy=handY-eye.y,dz=handZ-eye.z;
        boolean near=handLevel>0 && dx*dx+dy*dy+dz*dz<4;
        out.putFloat(near?(float)dx:0).putFloat(near?(float)dy:0).putFloat(near?(float)dz:0).putFloat(near?handLevel/15f:0);
        out.putFloat((handColor>>16&255)/255f).putFloat((handColor>>8&255)/255f).putFloat((handColor&255)/255f);
    }
}

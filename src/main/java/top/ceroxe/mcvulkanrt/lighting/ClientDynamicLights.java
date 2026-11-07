package top.ceroxe.mcvulkanrt.lighting;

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

/** Observe all loaded entities and admitted live particles, including sources outside the view frustum. */
public final class ClientDynamicLights {
    private static DynamicLightBuffer buffer = new DynamicLightBuffer();
    private static Object world;
    private static int entities, items, particles, layers, beams;
    private static float moonX, moonY, moonZ, moonIntensity;
    private static final EquipmentSlot[] EQUIPMENT = EquipmentSlot.values();
    private ClientDynamicLights() {}
    public static int entitySources() { return entities; }
    public static int itemSources() { return items; }
    public static int particleSources() { return particles; }
    public static int layerSources() { return layers; }
    public static int beamSources() { return beams; }
    public static int rejectedSources() { return buffer.rejectedSources(); }
    public static float moonIntensity() { return moonIntensity; }
    public static void moon(float x, float y, float z, float intensity) { moonX=x; moonY=y; moonZ=z; moonIntensity=intensity; }
    public static void reset() { world=null; EntityLightStates.clear(); HeldItemLights.clear(); top.ceroxe.mcvulkanrt.bridge.PlayerShadowPolicy.clear(); buffer=new DynamicLightBuffer(); entities=items=particles=layers=beams=0; moonIntensity=0; }
    /** World teardown can finish without another world render/capture. */
    public static void synchronizeWorld(net.minecraft.client.multiplayer.ClientLevel level) {
        if(world!=level){reset();world=level;}
    }
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static DynamicLightBuffer capture(BlockLightIndex.SectionRange range) {
        var client = Minecraft.getInstance();
        synchronizeWorld(client.level);
        buffer.begin(); entities=items=particles=layers=beams=0;
        if (client.level == null || Boolean.getBoolean("mcvulkanrt.localLightsDisabled")
                || Boolean.getBoolean("mcvulkanrt.dynamicLightsDisabled")) return buffer;
        buffer.moon(moonX,moonY,moonZ,moonIntensity);
        float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        var tickRateManager = client.level.tickRateManager();
        var dispatcher = client.getEntityRenderDispatcher();
        for (var entity : client.level.entitiesForRendering()) {
            if (entity.isRemoved()) continue;
            float entityPartial = client.getDeltaTracker().getGameTimeDeltaPartialTick(!tickRateManager.isEntityFrozen(entity));
            var position = entity.getPosition(entityPartial);
            var renderer = dispatcher.getRenderer(entity);
            LivingEntityRenderState state = null;
            int level;
            try (var probe = IntrinsicLightProbe.open()) {
                level = ((EntityLightAccess)renderer).mcvulkanrt$intrinsicLight(entity, BlockPos.containing(entity.getLightProbePosition(entityPartial)));
            }
            {
                int color = 0xffffff;
                if (entity.isOnFire()) color=EmissionMaterials.block(Blocks.FIRE.defaultBlockState()).rgb();
                else if (level>0 && renderer instanceof LivingEntityRenderer living) {
                    state=EntityLightStates.get(living, entity, entityPartial);
                    color=EmissionColors.texture(living.getTextureLocation(state));
                }
                if (buffer.addChanging(entity,position.x(), position.y()+entity.getBbHeight()*.55, position.z(), Math.clamp(level,0,15),color,.12f)) entities++;
            }
            if(renderer instanceof LivingEntityRenderer living) {
                for(var layer:((LivingLayersAccess)living).mcvulkanrt$layers()) if(layer instanceof EmissionLayer light) {
                    if(state==null) state=EntityLightStates.get(living,entity,entityPartial);
                    var emission=light.mcvulkanrt$emission(state);
                    if (buffer.addChanging(new DynamicLightBuffer.Source(entity,layer),position.x(),position.y()+entity.getBbHeight()*.8,position.z(),emission.level(),emission.rgb(),.08f,emission.power())) layers++;
                }
            }
            if(entity instanceof LightningBolt && ((LightningAccess)entity).mcvulkanrt$flashLife()>=0) {
                LightVolumes.segment(buffer,position,position.add(0,128,0),15,0xe6e6ff,range);
                entities++;
            }
            if(entity instanceof net.minecraft.world.entity.monster.Guardian guardian && guardian.getActiveAttackTarget()!=null) {
                float attack=guardian.getAttackAnimationScale(entityPartial), energy=attack*attack;
                int color=(64+(int)(191*energy))<<16 | (32+(int)(191*energy))<<8 | (128-(int)(64*energy));
                LightVolumes.segment(buffer,guardian.getEyePosition(entityPartial),guardian.getActiveAttackTarget().getPosition(entityPartial)
                        .add(0,guardian.getActiveAttackTarget().getBbHeight()*.5,0),15,color,range);
            }
            if(entity instanceof net.minecraft.world.entity.boss.enderdragon.EndCrystal crystal && crystal.getBeamTarget()!=null) {
                LightVolumes.segment(buffer,position,net.minecraft.world.phys.Vec3.atCenterOf(crystal.getBeamTarget()),15,
                        EmissionColors.texture(net.minecraft.client.renderer.entity.EnderDragonRenderer.CRYSTAL_BEAM_LOCATION),range);
            }
            if(entity instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon dragon) {
                buffer.addObserved(entity,position.x(),position.y()+entity.getBbHeight()*.8,position.z(),8,
                        EmissionColors.texture(net.minecraft.resources.Identifier.withDefaultNamespace("textures/entity/enderdragon/dragon_eyes.png")),.2f);
                if(dragon.nearestCrystal!=null) LightVolumes.segment(buffer,position,dragon.nearestCrystal.getPosition(entityPartial),15,
                        EmissionColors.texture(net.minecraft.client.renderer.entity.EnderDragonRenderer.CRYSTAL_BEAM_LOCATION),range);
            }
            if (entity instanceof LivingEntity living) {
                for (var slot : EQUIPMENT) {
                    var stack=living.getItemBySlot(slot);
                    var held=HeldItemLights.position(entity,slot);
                    addItem(stack,entity,slot,held==null?position.x():held.x,
                            held==null?position.y()+living.getBbHeight()*.65:held.y,held==null?position.z():held.z);
                }
            } else if (entity instanceof ItemEntity item) addItem(item.getItem(),entity,ItemEntity.class,position.x(),position.y()+.15,position.z());
            else if (entity instanceof ItemFrame frame) addItem(frame.getItem(),entity,ItemFrame.class,position.x(),position.y(),position.z());
            else if (entity instanceof Display.ItemDisplay display && display.itemRenderState()!=null)
                addItem(display.itemRenderState().itemStack(),entity,Display.ItemDisplay.class,position.x(),position.y(),position.z());
            else if (entity instanceof Display.BlockDisplay display && display.blockRenderState()!=null) {
                var emission=EmissionMaterials.block(display.blockRenderState().blockState());
                buffer.addChanging(new DynamicLightBuffer.Source(entity,Display.BlockDisplay.class),position.x()+.5,position.y()+.5,position.z()+.5,emission.level(),emission.rgb(),.25f);
            }
        }
        // The first-person camera entity is not necessarily in the render iteration in every backend.
        // ClientLevel's normal collection does include the local player; do not add it twice.
        try (var probe = IntrinsicLightProbe.open()) {
            for (var group : ((ParticleEngineAccess)client.particleEngine).mcvulkanrt$groups().values()) {
                for (var particle : ((ParticleGroupAccess)group).mcvulkanrt$particles()) {
                    int before=buffer.sourceCount();
                    ((ParticleEmitter)particle).mcvulkanrt$capture(buffer,partial,range);
                    particles+=buffer.sourceCount()-before;
                }
            }
        }
        int beforeBeams=buffer.sourceCount();
        ClientBlockLights.captureBeams(buffer,range);
        beams=buffer.sourceCount()-beforeBeams;
        LightSources.capture(client.level,partial,buffer);
        return buffer;
    }
    private static void addItem(ItemStack stack, Entity owner, Object channel, double x, double y, double z) {
        var emission=EmissionMaterials.item(stack,owner);
        if (buffer.addChanging(new DynamicLightBuffer.Source(owner,channel),x,y,z,emission.level(),emission.rgb(),.08f)) items++;
    }
}

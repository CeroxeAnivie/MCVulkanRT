package top.ceroxe.mcvulkanrt.mixin;

import java.util.HashMap;
import java.util.Map;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.mcvulkanrt.diagnostics.FrameTlasLifetime;
import top.ceroxe.rt.renderer.api.FramePrimitiveBatch;
import top.ceroxe.mcvulkanrt.renderer.CertifiedAssetMap;
import top.ceroxe.rt.renderer.backend.vulkan.McvulkanrtAssetChanges;

/** API5 only: every actual acceleration activation invalidates the lifetime certificate. */
@Mixin(targets="top.ceroxe.rt.renderer.backend.vulkan.VulkanSceneAcceleration",remap=false)
abstract class RendererSceneLifetimeMixin {
    @Shadow @Final private HashMap<Integer,?> activeInstances;
    @Shadow @Final @Mutable private HashMap<Integer,top.ceroxe.rt.renderer.api.MeshAsset> activeMeshAssets;
    @Shadow @Final @Mutable private HashMap<Long,top.ceroxe.rt.renderer.api.MaterialAsset> activeMaterials;
    @Shadow @Final @Mutable private HashMap<Long,top.ceroxe.rt.renderer.api.TextureAsset> activeTextures;
    @Unique private static final boolean mcvulkanrt$assetReuse=!Boolean.getBoolean("mcvulkanrt.disableAssetReuse");
    @Unique private final FrameTlasLifetime.Epoch mcvulkanrt$blasEpoch = new FrameTlasLifetime.Epoch();
    @Unique private long mcvulkanrt$resolveStarted;
    @Unique private long mcvulkanrt$meshCopyStarted,mcvulkanrt$assetReplaceStarted;

    @ModifyArg(method="nextMeshAssets",at=@At(value="INVOKE",target="Ljava/util/HashMap;<init>(Ljava/util/Map;)V"),index=0,require=1)
    private java.util.Map<?,?> mcvulkanrt$countMeshCopy(java.util.Map<?,?> source) {
        ComponentTiming.count("api.assets.meshMapCopyEntries",source.size());
        ComponentTiming.count("api.assets.meshMapCopies",1);
        return source;
    }
    @Inject(method="<init>",at=@At("RETURN"),require=1)
    private void mcvulkanrt$assetOwners(CallbackInfo ci){
        if(!mcvulkanrt$assetReuse)return;
        activeMeshAssets=new CertifiedAssetMap<>(activeMeshAssets);
        activeMaterials=new CertifiedAssetMap<>(activeMaterials);
        activeTextures=new CertifiedAssetMap<>(activeTextures);
    }
    @Inject(method="nextMeshAssets",at=@At("HEAD"),cancellable=true,require=1)
    private void mcvulkanrt$meshCopyStart(@Coerce Object changes,CallbackInfoReturnable<Object> cir){
        mcvulkanrt$meshCopyStarted=ComponentTiming.start();
        if(mcvulkanrt$assetReuse&&McvulkanrtAssetChanges.unchanged(changes,2)){
            ComponentTiming.count("api.assets.meshMapAvoidedEntries",activeMeshAssets.size());
            ComponentTiming.end("api.assets.nextMeshAssets",mcvulkanrt$meshCopyStarted);cir.setReturnValue(activeMeshAssets);
        }
    }
    @Inject(method="nextMaterials",at=@At("HEAD"),cancellable=true,require=1)
    private void mcvulkanrt$materials(@Coerce Object changes,CallbackInfoReturnable<Object> cir){
        if(mcvulkanrt$assetReuse&&McvulkanrtAssetChanges.unchanged(changes,1)){
            ComponentTiming.count("api.assets.materialMapAvoidedEntries",activeMaterials.size());cir.setReturnValue(activeMaterials);
        }
    }
    @Inject(method="nextTextures",at=@At("HEAD"),cancellable=true,require=1)
    private void mcvulkanrt$textures(@Coerce Object changes,CallbackInfoReturnable<Object> cir){
        if(mcvulkanrt$assetReuse&&McvulkanrtAssetChanges.unchanged(changes,0)){
            ComponentTiming.count("api.assets.textureMapAvoidedEntries",activeTextures.size());cir.setReturnValue(activeTextures);
        }
    }
    @WrapOperation(method="replaceAssetState",at=@At(value="INVOKE",target="Ljava/util/HashMap;clear()V"),require=3)
    private void mcvulkanrt$deferClear(HashMap<?,?> target,Operation<Void> original){
        if(!(target instanceof CertifiedAssetMap<?,?>))original.call(target);
    }
    @WrapOperation(method="replaceAssetState",at=@At(value="INVOKE",target="Ljava/util/HashMap;putAll(Ljava/util/Map;)V"),require=3)
    @SuppressWarnings({"rawtypes","unchecked"})
    private void mcvulkanrt$replaceDomain(HashMap target,Map source,Operation<Void> original){
        if(target instanceof CertifiedAssetMap assets)assets.replaceFrom(source);else original.call(target,source);
    }
    @Inject(method="nextMeshAssets",at=@At("RETURN"),require=1)
    private void mcvulkanrt$meshCopyEnd(CallbackInfoReturnable<Object> cir){ComponentTiming.end("api.assets.nextMeshAssets",mcvulkanrt$meshCopyStarted);}
    @Inject(method="replaceAssetState",at=@At("HEAD"),require=1)
    private void mcvulkanrt$replaceStart(java.util.Map<?,?> textures,java.util.Map<?,?> materials,java.util.Map<?,?> meshes,CallbackInfo ci){
        mcvulkanrt$assetReplaceStarted=ComponentTiming.start();
        ComponentTiming.count("api.assets.replaceEntries",textures.size()+materials.size()+meshes.size());
        ComponentTiming.count("api.assets.replaceCalls",1);
    }
    @Inject(method="replaceAssetState",at=@At("RETURN"),require=1)
    private void mcvulkanrt$replaceEnd(CallbackInfo ci){ComponentTiming.end("api.assets.replace",mcvulkanrt$assetReplaceStarted);}

    @Inject(method="activate",at=@At("HEAD"),require=1)
    private void mcvulkanrt$invalidateNativeGeneration(CallbackInfo ci) {
        // Includes reset/BLAS replacement/removal, and conservatively transform-only activation.
        mcvulkanrt$blasEpoch.invalidate();
        ComponentTiming.count("api.frameTlas.accelerationActivations",1);
    }
    @Inject(method="close",at=@At("HEAD"),require=1)
    private void mcvulkanrt$closeNativeGeneration(CallbackInfo ci) {
        mcvulkanrt$blasEpoch.invalidate();
        ComponentTiming.count("api.frameTlas.ownerCloses",1);
    }
    @Inject(method="frameInstances",at=@At("HEAD"),require=1)
    private void mcvulkanrt$beginResolve(FramePrimitiveBatch batch,long revision,CallbackInfoReturnable<Object> cir) {
        mcvulkanrt$resolveStarted=ComponentTiming.start();
    }
    @Inject(method="frameInstances",at=@At("RETURN"),require=1)
    private void mcvulkanrt$resolved(FramePrimitiveBatch batch,long revision,CallbackInfoReturnable<Object> cir) {
        ComponentTiming.end("api.frameInstances.resolve",mcvulkanrt$resolveStarted);
        ComponentTiming.count("api.frameInstances.calls",1);
        ComponentTiming.count("api.frameInstances.persistentInstances",activeInstances.size());
        ComponentTiming.count("api.frameInstances.primitiveInstances",batch.size());
        // Target method is synchronized: certificate and true resolution share the owner monitor.
        FrameTlasLifetime.publish(mcvulkanrt$blasEpoch.capture(this,revision));
    }
}

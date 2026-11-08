package top.ceroxe.mcvulkanrt.bridge;

import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import top.ceroxe.mcvulkanrt.mixin.LivingLayersAccess;

/** Fail closed for custom finalizers, submit overrides, and render layers. */
final class ShadowOnlyRendererPolicy {
    private static final Set<String> VERIFIED_SUBMIT_OWNERS=Set.of(
            EntityRenderer.class.getName(),LivingEntityRenderer.class.getName());
    private static final ClassValue<Boolean> nativeClass=new ClassValue<>() {
        @Override protected Boolean computeValue(Class<?> type){
            try {
                var source=type.getProtectionDomain().getCodeSource();
                var vanilla=EntityRenderer.class.getProtectionDomain().getCodeSource();
                return (type.getName().startsWith("net.minecraft.client.renderer.entity.")
                        ||type.getName().startsWith("net.minecraft.client.model."))
                        &&type.getClassLoader()==EntityRenderer.class.getClassLoader()
                        &&source!=null&&source.equals(vanilla);
            }catch(SecurityException failure){return false;}
        }
    };
    private static final ClassValue<Boolean> supported=new ClassValue<>() {
        @Override protected Boolean computeValue(Class<?> type){
            try {return verifiedHierarchy(type,EntityRenderer.class,nativeClass::get,VERIFIED_SUBMIT_OWNERS);}
            catch(LinkageError|SecurityException failure){return false;}
        }
    };
    private ShadowOnlyRendererPolicy() {}
    static boolean supported(EntityRenderer<?,?> renderer){
        if(!supported.get(renderer.getClass()))return false;
        if(renderer instanceof LivingEntityRenderer<?,?,?> living){
            var model=living.getModel();
            if(model==null||!nativeClass.get(model.getClass()))return false;
            if(!(renderer instanceof LivingLayersAccess access))return false;
            for(var layer:access.mcvulkanrt$layers())if(layer==null||!nativeClass.get(layer.getClass()))return false;
        }
        return true;
    }
    static boolean verifiedHierarchy(Class<?> type,Class<?> base,Predicate<Class<?>> nativeType,Set<String> submitOwners){
        for(;type!=null&&type!=base;type=type.getSuperclass()){
            if(!nativeType.test(type))return false;
            for(var method:type.getDeclaredMethods()){
                if(method.getName().equals("finalizeRenderState"))return false;
                if(method.getName().equals("submit")&&!submitOwners.contains(type.getName()))return false;
            }
        }
        return type==base&&nativeType.test(base);
    }
}

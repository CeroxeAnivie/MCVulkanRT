package top.ceroxe.mcvulkanrt.diagnostics;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.junit.jupiter.api.Assertions.*;

class FrameTlasLifetimeTest {
    @Test void appearanceOnlyRevisionPreservesTheExactOwnerCertificate(){
        Object owner=new Object();var epoch=new FrameTlasLifetime.Epoch();
        var source=epoch.capture(owner,7);var next=epoch.capture(owner,12);
        assertTrue(FrameTlasLifetime.sameLiveGeneration(source,next,12));
    }
    @Test void activationResetAndCloseEachInvalidateThePreviousSource(){
        Object owner=new Object();var epoch=new FrameTlasLifetime.Epoch();
        var source=epoch.capture(owner,7);
        for(String event:List.of("BLAS replacement","BLAS removal","reset","close","transform-only activation")){
            epoch.invalidate();var next=epoch.capture(owner,8);
            assertFalse(FrameTlasLifetime.sameLiveGeneration(source,next,8),event);source=next;
        }
    }
    @Test void differentOwnerMissingCertificateOrWrongResolvedRevisionCannotPass(){
        var epoch=new FrameTlasLifetime.Epoch();Object owner=new Object();
        var source=epoch.capture(owner,7);var next=epoch.capture(owner,8);
        assertFalse(FrameTlasLifetime.sameLiveGeneration(source,epoch.capture(new Object(),8),8));
        assertFalse(FrameTlasLifetime.sameLiveGeneration(source,next,9));
        assertFalse(FrameTlasLifetime.sameLiveGeneration(null,next,8));
        assertFalse(FrameTlasLifetime.sameLiveGeneration(source,null,8));
    }
    @Test void resolvedCertificateIsThreadLocalAndConsumedExactlyOnce()throws Exception{
        var certificate=new FrameTlasLifetime.Epoch().capture(new Object(),1);
        FrameTlasLifetime.publish(certificate);
        Throwable[] failure={null};var thread=new Thread(()->{try{assertNull(FrameTlasLifetime.peek());}catch(Throwable t){failure[0]=t;}});
        thread.start();thread.join();if(failure[0]!=null)throw new AssertionError(failure[0]);
        assertSame(certificate,FrameTlasLifetime.take());assertNull(FrameTlasLifetime.peek());
        FrameTlasLifetime.publish(certificate);FrameTlasLifetime.clear();assertNull(FrameTlasLifetime.take());
    }
    @Test void actualApi5FastKeyAndCompleteResolutionStillPrecedeTheSingleRevisionGate()throws Exception{
        var target=read("top/ceroxe/rt/renderer/backend/vulkan/VulkanFramePrimitiveResources");
        var method=method(target,"prepare");assertTrue((method.access&Opcodes.ACC_SYNCHRONIZED)!=0);
        List<MethodInsnNode> calls=calls(method);
        int fast=index(calls,"VulkanFramePrimitiveResources$FrameKey","equals");
        int resolve=index(calls,"VulkanSceneRuntime","frameInstances");
        int revision=index(calls,"VulkanFramePrimitiveResources$FrameKey","sceneRevision");
        assertTrue(fast<resolve&&resolve<revision);
        assertEquals(1,calls.stream().filter(c->c.owner.endsWith("$FrameKey")&&c.name.equals("sceneRevision")).count());
        assertEquals(1,calls.stream().filter(c->c.name.equals("prepareBuild")).count());
        assertEquals(1,calls.stream().filter(c->c.name.equals("prepareUpdate")).count());
        assertEquals(2,calls.stream().filter(c->c.owner.equals("java/util/List")&&c.name.equals("size")).count(),"The original complete-instance count check must remain");
    }
    @Test void actualApi5NativeBlasMapMutatorsAreCoveredByActivationAndCloseHooks()throws Exception{
        var owner=read("top/ceroxe/rt/renderer/backend/vulkan/VulkanSceneAcceleration");
        assertTrue((method(owner,"frameInstances").access&Opcodes.ACC_SYNCHRONIZED)!=0);
        Set<String> mutating=new HashSet<>();
        for(var method:owner.methods){
            boolean touches=false;for(var insn:method.instructions)if(insn instanceof FieldInsnNode field&&field.name.equals("activeMeshes"))touches=true;
            if(!touches)continue;
            for(var call:calls(method))if((call.owner.equals("java/util/HashMap")||call.owner.equals("java/util/Map"))
                    &&Set.of("put","putAll","remove","clear","compute","replace").contains(call.name))mutating.add(method.name);
        }
        assertEquals(Set.of("activate","close"),mutating,"Any new BLAS owner mutation requires a certificate invalidation hook");
    }
    @Test void everyCompiledExpressionHookMatchesExactlyOneActualApi5Invocation()throws Exception{
        var mixin=read("top/ceroxe/mcvulkanrt/mixin/RendererFramePrimitiveLifetimeMixin");
        var prepare=method(read("top/ceroxe/rt/renderer/backend/vulkan/VulkanFramePrimitiveResources"),"prepare");
        int checked=0;
        for(var method:mixin.methods)for(var annotation:annotations(method))
            if(annotation.desc.endsWith("/ModifyExpressionValue;")){
                Object rawAt=value(annotation,"at");
                AnnotationNode at=rawAt instanceof List<?> values?(AnnotationNode)values.getFirst():(AnnotationNode)rawAt;
                String target=(String)value(at,"target");int semi=target.indexOf(';');int paren=target.indexOf('(',semi);
                String owner=target.substring(1,semi),name=target.substring(semi+1,paren),desc=target.substring(paren);
                assertEquals(1,calls(prepare).stream().filter(c->c.owner.equals(owner)&&c.name.equals(name)&&c.desc.equals(desc)).count(),target);
                assertEquals(1,value(annotation,"require"));checked++;
            }
        assertEquals(3,checked);
    }
    private static ClassNode read(String name)throws Exception{
        try(var in=FrameTlasLifetimeTest.class.getClassLoader().getResourceAsStream(name+".class")){
            assertNotNull(in,name);var node=new ClassNode();new ClassReader(in).accept(node,0);return node;
        }
    }
    private static MethodNode method(ClassNode type,String name){return type.methods.stream().filter(m->m.name.equals(name)).findFirst().orElseThrow();}
    private static List<MethodInsnNode> calls(MethodNode method){var calls=new ArrayList<MethodInsnNode>();for(var insn:method.instructions)if(insn instanceof MethodInsnNode call)calls.add(call);return calls;}
    private static int index(List<MethodInsnNode> calls,String suffix,String name){for(int i=0;i<calls.size();i++)if(calls.get(i).owner.endsWith(suffix)&&calls.get(i).name.equals(name))return i;throw new AssertionError(name);}
    private static List<AnnotationNode> annotations(MethodNode method){var all=new ArrayList<AnnotationNode>();if(method.visibleAnnotations!=null)all.addAll(method.visibleAnnotations);if(method.invisibleAnnotations!=null)all.addAll(method.invisibleAnnotations);return all;}
    private static Object value(AnnotationNode node,String key){for(int i=0;i<node.values.size();i+=2)if(node.values.get(i).equals(key))return node.values.get(i+1);throw new AssertionError(key);}
}

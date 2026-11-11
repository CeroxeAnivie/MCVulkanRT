package top.ceroxe.mcvulkanrt.renderer;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.api.interop.vulkan.VulkanFrameInterop;
import static org.junit.jupiter.api.Assertions.*;

class FrameAdmissionTest {
    private static RenderFrameRequest request(long sequence){
        return RenderFrameRequest.builder(sequence,32,32,CameraState.lookAt(0,0,4,0,0,0).build()).build();
    }
    private static Renderer renderer(java.util.function.Function<RenderFrameRequest,Renderer.FrameSubmissionAttempt> submit){
        return (Renderer)Proxy.newProxyInstance(Renderer.class.getClassLoader(),new Class<?>[]{Renderer.class},(p,m,a)->{
            if(m.getName().equals("trySubmit"))return submit.apply((RenderFrameRequest)a[0]);
            throw new AssertionError("Unexpected API operation: "+m.getName());
        });
    }
    private static Renderer.FrameSubmitted accepted(RenderFrameRequest request){
        return new Renderer.FrameSubmitted(Renderer.FrameSubmissionResult.accepted(request.sequence(),request.minimumSceneRevision(),Set.of()));
    }
    @Test void retriesTheExactImmutableRequestOnOneWorker()throws Exception{
        var request=request(71);var caller=Thread.currentThread();var attempts=new AtomicInteger();
        var renderer=renderer(r->{
            assertSame(request,r);assertNotSame(caller,Thread.currentThread());
            return attempts.incrementAndGet()<4?new Renderer.FrameSubmissionDeferred(SubmissionDeferralReason.SCENE_UPDATE_BACKLOG,"fixture"):accepted(r);
        });
        var prepared=FrameDelivery.prepareGpu(renderer,request,Duration.ofSeconds(2),()->assertSame(caller,Thread.currentThread()));
        var stop=new IllegalStateException("reached GPU polling");
        VulkanFrameInterop interop=()->{throw stop;};
        try{assertSame(stop,assertThrows(IllegalStateException.class,()->FrameDelivery.presentGpu(renderer,interop,request,Duration.ofSeconds(2),lease->false,()->assertSame(caller,Thread.currentThread()),prepared)));
            assertEquals(4,attempts.get());assertEquals(71,prepared.accepted().frameSequence());
        }finally{prepared.cancelAndWait();}
    }
    @Test void providerFailureReturnsToTheOwningThread()throws Exception{
        var request=request(72);var failure=new IllegalStateException("provider fixture");
        var renderer=renderer(r->{throw failure;});
        var prepared=FrameDelivery.prepareGpu(renderer,request,Duration.ofSeconds(2),()->{});
        try{assertSame(failure,assertThrows(IllegalStateException.class,()->FrameDelivery.presentGpu(renderer,()->{throw new AssertionError("must not poll");},request,Duration.ofSeconds(2),lease->false,()->{},prepared)));}
        finally{prepared.cancelAndWait();}
    }
    @Test void cancellationWaitsForTheActualNativeCallToReturn()throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var cancelled=new CountDownLatch(1);
        var request=request(73);
        var renderer=renderer(r->{entered.countDown();try{release.await();}catch(InterruptedException e){throw new AssertionError(e);}return accepted(r);});
        var prepared=FrameDelivery.prepareGpu(renderer,request,Duration.ofSeconds(2),()->{});
        try{assertTrue(entered.await(2,TimeUnit.SECONDS));
            var closer=Thread.startVirtualThread(()->{prepared.cancelAndWait();cancelled.countDown();});
            assertFalse(cancelled.await(20,TimeUnit.MILLISECONDS));
            release.countDown();closer.join(2000);assertEquals(0,cancelled.getCount());
        }finally{release.countDown();prepared.cancelAndWait();}
    }
    @Test void aDifferentRequestCannotConsumeThePreparedSubmission()throws Exception{
        var request=request(74);var renderer=renderer(FrameAdmissionTest::accepted);
        var prepared=FrameDelivery.prepareGpu(renderer,request,Duration.ofSeconds(2),()->{});
        try{assertThrows(IllegalArgumentException.class,()->FrameDelivery.presentGpu(renderer,()->{throw new AssertionError();},request(75),Duration.ofSeconds(2),lease->false,()->{},prepared));}
        finally{prepared.cancelAndWait();}
    }
}

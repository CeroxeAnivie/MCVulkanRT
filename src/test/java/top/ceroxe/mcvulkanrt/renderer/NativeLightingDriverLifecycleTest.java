package top.ceroxe.mcvulkanrt.renderer;

import java.lang.reflect.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Pure CPU ownership checks: no provider discovery, native initialization or GL context. */
class NativeLightingDriverLifecycleTest {
    @Test void warmupGateReturnsImmediatelyAndSurfacesCompletedFailure() {
        var task = new CompletableFuture<Void>();
        assertFalse(NativeLightingDriver.pollWarmup(task));
        task.complete(null);
        assertTrue(NativeLightingDriver.pollWarmup(task));
        var failure = new IllegalStateException("warmup failed");
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> NativeLightingDriver.pollWarmup(CompletableFuture.failedFuture(failure))));
    }
    @Test void steadyPresentationKeepsItsExactPacketPastTheFormer24MillisecondCutoff() {
        var completion = new CompletableFuture<Void>();
        assertFalse(TerrainRenderer.awaitPresentation(completion, 0, "cold startup"));
        CompletableFuture.delayedExecutor(60, TimeUnit.MILLISECONDS).execute(() -> completion.complete(null));
        assertTrue(TerrainRenderer.awaitPresentation(completion, System.nanoTime() + TimeUnit.SECONDS.toNanos(1), "current"));
    }

    @Test void expiredPresentationReportsARealFailureWithoutCancellingTheNativeOwner() {
        var completion = new CompletableFuture<Void>();
        var error = assertThrows(IllegalStateException.class,
                () -> TerrainRenderer.awaitPresentation(completion, System.nanoTime() - 1, "current"));
        assertEquals("RTXPT presentation timed out: current", error.getMessage());
        assertFalse(completion.isDone());
    }

    @Test void presentationWaitBudgetDoesNotWaitBeyondDeadline() {
        var pending=new CompletableFuture<NativeLightingDriver.Packet>();
        assertFalse(NativeLightingDriver.awaitWithin(pending,0));
        pending.complete(null);
        assertTrue(NativeLightingDriver.awaitWithin(pending,0));
    }

    @Test void staleCompletedPacketIsReleasedByTheProducerBeforeItsRevisionIsReused() throws Exception {
        var driver=driver();
        var owner=(ExecutorService)field(driver,"owner");
        var nativeThread=owner.submit(Thread::currentThread).get(2,TimeUnit.SECONDS);
        var enteredRelease=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var closes=new AtomicInteger();
        var lease=new LightingFrameLease(){
            @Override public void transferTo(Thread next){assertSame(nativeThread,next);}
            @Override public Frame frame(){throw new AssertionError("Discard cannot inspect frame resources");}
            @Override public void markImported(){throw new AssertionError("Discard cannot import a frame");}
            @Override public void completionSignalEnqueued(){throw new AssertionError("Discard cannot signal GL completion");}
            @Override public void close(){
                assertSame(nativeThread,Thread.currentThread());
                enteredRelease.countDown();
                try{assertTrue(release.await(2,TimeUnit.SECONDS));}
                catch(InterruptedException failure){throw new AssertionError(failure);}
                closes.incrementAndGet();
            }
        };
        var request=RenderFrameRequest.builder(1,16,16,CameraState.lookAt(0,0,4,0,0,0).build())
                .minimumSceneRevision(9).build();
        var future=CompletableFuture.completedFuture(new NativeLightingDriver.Packet(request,lease));
        field(driver,"current",future);
        try{
            driver.discardCompleted(future);
            assertTrue(enteredRelease.await(2,TimeUnit.SECONDS));
            assertTrue(driver.discarding());
            assertNull(driver.pollDiscard());
            release.countDown();
            owner.submit(()->{}).get(2,TimeUnit.SECONDS);
            assertSame(request,driver.pollDiscard());
            assertFalse(driver.discarding());
            assertEquals(1,closes.get());
        }finally{release.countDown();driver.close();}
        assertEquals(1,closes.get());
    }


    private static NativeLightingDriver driver() { return new NativeLightingDriver(Path.of("build/test-runtime")); }
    private static void field(Object target,String name,Object value) throws Exception {
        var field=target.getClass().getDeclaredField(name);field.setAccessible(true);field.set(target,value);
    }
    private static Object field(Object target,String name) throws Exception {
        var field=target.getClass().getDeclaredField(name);field.setAccessible(true);return field.get(target);
    }
    private static Renderer renderer(AtomicInteger closes,AtomicReference<Thread> owner) {
        return (Renderer)Proxy.newProxyInstance(Renderer.class.getClassLoader(),new Class<?>[]{Renderer.class},(proxy,method,args)->{
            if(method.getName().equals("close")){closes.incrementAndGet();owner.set(Thread.currentThread());return null;}
            throw new AssertionError("Unexpected renderer operation: "+method);
        });
    }
    private static final class Lease implements LightingFrameLease {
        Thread owner=Thread.currentThread();int closes,closeAttempts;boolean imported,completed;
        RuntimeException closeFailure;
        Frame frame;
        int transfers;
        private void owner(){assertSame(owner,Thread.currentThread(),"Transferred packet must retire on its consumer thread");}
        @Override public void transferTo(Thread consumer){owner();assertFalse(imported);owner=java.util.Objects.requireNonNull(consumer);transfers++;}
        @Override public Frame frame(){owner();assertNotNull(frame,"Retirement does not inspect frame resources");return frame;}
        @Override public void markImported(){owner();assertEquals(0,closes);imported=true;}
        @Override public void completionSignalEnqueued(){owner();assertTrue(imported);completed=true;}
        @Override public void close(){owner();closeAttempts++;if(closeFailure!=null){var failure=closeFailure;closeFailure=null;throw failure;}
            if(imported&&!completed)throw new IllegalStateException("Consumer GPU work is still active");closes++;}
    }
    @Test void cancelledPresentationRetiresCompletedUnimportedPacketOnTheConsumerThread() throws Exception {
        var driver=driver();var lease=new Lease();var closes=new AtomicInteger();var closeThread=new AtomicReference<Thread>();
        field(driver,"renderer",renderer(closes,closeThread));
        field(driver,"current",CompletableFuture.completedFuture(new NativeLightingDriver.Packet(null,lease)));
        try {
            driver.retire();assertEquals(1,lease.closes);assertNull(field(driver,"current"));
            driver.retire();assertEquals(1,lease.closes,"Retiring twice must not return the lease twice");
        } finally {driver.close();}
        assertEquals(1,closes.get());assertNotSame(Thread.currentThread(),closeThread.get(),"Native renderer closes on its producer owner");
        assertTrue(((ExecutorService)field(driver,"owner")).isShutdown());
    }
    @Test void producerFailureDoesNotSkipTheNativeRendererClose() throws Exception {
        var driver=driver();var closes=new AtomicInteger();var closeThread=new AtomicReference<Thread>();
        var failure=new IllegalStateException("producer failed before acquiring a packet");
        field(driver,"renderer",renderer(closes,closeThread));field(driver,"current",CompletableFuture.failedFuture(failure));
        assertSame(failure,assertThrows(IllegalStateException.class,driver::close));
        assertEquals(1,closes.get());assertNotSame(Thread.currentThread(),closeThread.get());assertNull(field(driver,"current"));
        assertTrue(((ExecutorService)field(driver,"owner")).isShutdown());
        assertDoesNotThrow(driver::close,"A completed close remains idempotent even when retirement reported an error");
        assertEquals(1,closes.get());
    }
    @Test void successfulCloseIsIdempotentAndRejectsNewSceneWork() throws Exception {
        var driver=driver();var closes=new AtomicInteger();var closeThread=new AtomicReference<Thread>();
        field(driver,"renderer",renderer(closes,closeThread));driver.close();
        assertDoesNotThrow(driver::close);assertEquals(1,closes.get());
        assertThrows(IllegalStateException.class,()->driver.apply(SceneTransaction.empty(1)));
        assertTrue(((ExecutorService)field(driver,"owner")).isShutdown());
    }
    @Test void nativeCloseFailureKeepsTheOwnerAliveAndRetriesOnTheSameThread() throws Exception {
        var driver=driver();var attempts=new AtomicInteger();var closeThread=new AtomicReference<Thread>();
        var failure=new IllegalStateException("Consumer completion has not retired yet");
        var renderer=(Renderer)Proxy.newProxyInstance(Renderer.class.getClassLoader(),new Class<?>[]{Renderer.class},(proxy,method,args)->{
            if(!method.getName().equals("close"))throw new AssertionError("Unexpected renderer operation: "+method);
            if(attempts.getAndIncrement()==0){closeThread.set(Thread.currentThread());throw failure;}
            assertSame(closeThread.get(),Thread.currentThread(),"Retry must preserve native owner identity");return null;
        });
        field(driver,"renderer",renderer);
        try {
            assertSame(failure,assertThrows(IllegalStateException.class,driver::close));
            assertFalse(((ExecutorService)field(driver,"owner")).isShutdown(),"A rejected close must remain recoverable");
            assertSame(renderer,field(driver,"renderer"));
            assertThrows(IllegalStateException.class,()->driver.apply(SceneTransaction.empty(1)),"Closing driver cannot accept new publications");
            assertDoesNotThrow(driver::close);assertEquals(2,attempts.get());
            assertTrue(((ExecutorService)field(driver,"owner")).isShutdown());
            assertDoesNotThrow(driver::close);assertEquals(2,attempts.get());
        } finally {((ExecutorService)field(driver,"owner")).shutdownNow();}
    }
    @Test void completionHandsTheLeaseToPresentationWithoutPrematurelyReturningIt() throws Exception {
        var driver=driver();var lease=new Lease();var closes=new AtomicInteger();var closeThread=new AtomicReference<Thread>();
        field(driver,"renderer",renderer(closes,closeThread));
        var future=CompletableFuture.completedFuture(new NativeLightingDriver.Packet(null,lease));field(driver,"current",future);
        try {
            assertSame(lease,driver.complete(future).lease());assertNull(field(driver,"current"));
            driver.retire();assertEquals(0,lease.closes,"Presentation now owns the packet");
            lease.markImported();assertThrows(IllegalStateException.class,lease::close,"An imported packet cannot be abandoned");
            lease.completionSignalEnqueued();lease.close();assertEquals(1,lease.closes);
        } finally {driver.close();}
        assertEquals(1,closes.get());
    }
    @Test void readinessCheckDoesNotWaitForAnUnfinishedNativePacket() throws Exception {
        var driver=driver();
        var future=new Future<NativeLightingDriver.Packet>() {
            public boolean cancel(boolean interrupt){throw new AssertionError("A live native task must not be cancelled");}
            public boolean isCancelled(){return false;}
            public boolean isDone(){return false;}
            public NativeLightingDriver.Packet get(){throw new AssertionError("Render readiness must not block");}
            public NativeLightingDriver.Packet get(long timeout,TimeUnit unit){throw new AssertionError("Render readiness must not wait");}
        };
        try { assertFalse(TerrainRenderer.awaitPresentation(future,0,"startup")); }
        finally {((ExecutorService)field(driver,"owner")).shutdownNow();}
    }
    @Test void scheduledLightingAllowsCompositionBeforeSubmissionButGatesDisplay() throws Exception {
        verifyScheduledLighting(null);
    }
    @Test void lateSubmissionFailureRejectsAnAlreadyTakenLightingPacket() throws Exception {
        verifyScheduledLighting(new IllegalStateException("Injected native submission failure"));
    }
    private static void verifyScheduledLighting(RuntimeException failure) throws Exception {
        var plan=NativeLightingPlan.defaults(16,16);
        var request=RenderFrameRequest.builder(1,16,16,CameraState.lookAt(0,0,4,0,0,0).build()).build();
        var finishSubmit=new CountDownLatch(1);
        var closes=new AtomicInteger();
        try(var driver=driver()){
            var lighting=(NativeLightingControl)Proxy.newProxyInstance(NativeLightingControl.class.getClassLoader(),
                    new Class<?>[]{NativeLightingControl.class},(proxy,method,args)->{
                assertEquals("trySubmitLighting",method.getName());
                var actual=(RenderFrameRequest)args[0];
                var lease=new Lease();
                lease.frame=new LightingFrameLease.Frame(1,actual.sequence(),actual.minimumSceneRevision(),0,
                        16,16,1,1,2,0,actual.clock(),List.of());
                assertSame(NativeLightingControl.ConsumerScheduling.ORDERED,args[1]);
                @SuppressWarnings("unchecked") var output=(Consumer<LightingFrameLease>)args[2];
                output.accept(lease);
                assertTrue(finishSubmit.await(10,TimeUnit.SECONDS));
                if(failure!=null)throw failure;
                return new Renderer.FrameSubmitted(Renderer.FrameSubmissionResult.accepted(1,0,Set.of()));
            });
            var sparse=(SparseLightingControl)Proxy.newProxyInstance(SparseLightingControl.class.getClassLoader(),
                    new Class<?>[]{SparseLightingControl.class},(proxy,method,args)->{
                assertEquals("sparseLightingCapacity",method.getName());
                return new SparseLightingControl.Capacity(1,1,1);
            });
            field(driver,"renderer",renderer(closes,new AtomicReference<>()));
            field(driver,"lighting",lighting);field(driver,"sparse",sparse);
            field(driver,"plan",plan);field(driver,"startupComplete",true);
            try{
                var submission=driver.prepare(request,plan,null,List.of(),List.of(),null,Duration.ofSeconds(2),null,null);
                var ready=driver.outputReady(submission);
                assertNotSame(submission,ready);
                var reserved=ready.get(2,TimeUnit.SECONDS);
                assertFalse(submission.isDone());
                var packet=driver.takeOutput(submission);
                assertSame(reserved,packet);
                try(var lease=packet.lease()){
                    assertEquals(request.sequence(),lease.frame().sequence());
                    lease.markImported();
                    lease.completionSignalEnqueued();
                }
                assertTrue(driver.needsDisplayCommit());
                assertThrows(IllegalStateException.class,()->driver.commitDisplay(0));
                assertTrue(driver.needsDisplayCommit());
                finishSubmit.countDown();
                if(failure==null)assertDoesNotThrow(()->driver.commitDisplay(TimeUnit.SECONDS.toNanos(2)));
                else assertSame(failure,assertThrows(IllegalStateException.class,()->driver.commitDisplay(TimeUnit.SECONDS.toNanos(2))));
                assertFalse(driver.needsDisplayCommit());
                assertEquals(1,((Lease)packet.lease()).closes);
            }finally{finishSubmit.countDown();}
        }
        assertEquals(1,closes.get());
    }
    @Test void asyncCloseReturnsWhileSubmissionAndNativeCloseAreHeldOnTheOwner() throws Exception {
        verifyAsyncClose(false);
    }
    @Test void asyncCloseTakesBackAnAlreadyPublishedUnimportedPacket() throws Exception {
        verifyAsyncClose(true);
    }
    private static void verifyAsyncClose(boolean publishBeforeClose) throws Exception {
        var driver=driver();
        var enteredSubmit=new CountDownLatch(1);var releaseSubmit=new CountDownLatch(1);
        var enteredClose=new CountDownLatch(1);var releaseClose=new CountDownLatch(1);
        var producer=new AtomicReference<Thread>();var acquired=new AtomicReference<Lease>();
        var closeAttempts=new AtomicInteger();
        var plan=NativeLightingPlan.defaults(16,16);
        var request=RenderFrameRequest.builder(1,16,16,CameraState.lookAt(0,0,4,0,0,0).build()).build();
        var renderer=(Renderer)Proxy.newProxyInstance(Renderer.class.getClassLoader(),new Class<?>[]{Renderer.class},(proxy,method,args)->{
            return switch(method.getName()){
                case "trySubmit" -> {
                    producer.set(Thread.currentThread());enteredSubmit.countDown();
                    assertTrue(releaseSubmit.await(10,TimeUnit.SECONDS));
                    yield new Renderer.FrameSubmitted(Renderer.FrameSubmissionResult.accepted(1,0,Set.of()));
                }
                case "close" -> {
                    assertSame(producer.get(),Thread.currentThread());
                    assertEquals(1,acquired.get().closes,"Return the lease before closing its renderer");
                    assertEquals(1,closeAttempts.incrementAndGet());enteredClose.countDown();
                    assertTrue(releaseClose.await(10,TimeUnit.SECONDS));
                    yield null;
                }
                default -> throw new AssertionError("Unexpected renderer operation: "+method);
            };
        });
        var lighting=(NativeLightingControl)Proxy.newProxyInstance(NativeLightingControl.class.getClassLoader(),new Class<?>[]{NativeLightingControl.class},(proxy,method,args)->{
            assertEquals("acquireLightingFrame",method.getName());
            var lease=new Lease();
            lease.frame=new LightingFrameLease.Frame(1,1,0,0,16,16,1,1,2,0,request.clock(),List.of());
            acquired.set(lease);return Optional.of(lease);
        });
        var sparse=(SparseLightingControl)Proxy.newProxyInstance(SparseLightingControl.class.getClassLoader(),new Class<?>[]{SparseLightingControl.class},(proxy,method,args)->{
            assertEquals("sparseLightingCapacity",method.getName());return new SparseLightingControl.Capacity(1,1,1);
        });
        field(driver,"renderer",renderer);field(driver,"lighting",lighting);field(driver,"sparse",sparse);field(driver,"plan",plan);
        var consumer=Executors.newSingleThreadExecutor();
        try {
            var frame=consumer.submit(()->driver.prepare(request,plan,null,List.of(),List.of(),null,Duration.ofSeconds(2),null,null)).get(2,TimeUnit.SECONDS);
            assertTrue(enteredSubmit.await(2,TimeUnit.SECONDS));
            if(publishBeforeClose){releaseSubmit.countDown();frame.get(2,TimeUnit.SECONDS);}
            var shutdown=consumer.submit(driver::closeAsync).get(2,TimeUnit.SECONDS).toCompletableFuture();
            assertFalse(shutdown.isDone());
            assertThrows(ExecutionException.class,()->consumer.submit(()->driver.apply(SceneTransaction.empty(1))).get(2,TimeUnit.SECONDS));
            releaseSubmit.countDown();
            assertTrue(enteredClose.await(2,TimeUnit.SECONDS));
            var repeated=consumer.submit(driver::closeAsync).get(2,TimeUnit.SECONDS).toCompletableFuture();
            assertFalse(repeated.isDone());
            releaseClose.countDown();
            shutdown.get(2,TimeUnit.SECONDS);repeated.get(2,TimeUnit.SECONDS);
            assertEquals(publishBeforeClose?2:0,acquired.get().transfers);
            assertEquals(1,acquired.get().closes);
            assertEquals(1,closeAttempts.get());
            assertTrue(((ExecutorService)field(driver,"owner")).isShutdown());
        } finally {
            releaseSubmit.countDown();releaseClose.countDown();consumer.shutdown();
            ((ExecutorService)field(driver,"owner")).shutdown();
        }
    }
    @Test void asyncCloseRetriesNativeCloseOnTheSameOwner() throws Exception {
        var driver=driver();var firstOwner=new AtomicReference<Thread>();
        var failure=new IllegalStateException("Consumer GPU completion is still pending");
        var renderer=(Renderer)Proxy.newProxyInstance(Renderer.class.getClassLoader(),new Class<?>[]{Renderer.class},(proxy,method,args)->{
            assertEquals("close",method.getName());
            if(firstOwner.compareAndSet(null,Thread.currentThread()))throw failure;
            assertSame(firstOwner.get(),Thread.currentThread());return null;
        });
        field(driver,"renderer",renderer);
        try {
            assertSame(failure,assertThrows(ExecutionException.class,
                ()->driver.closeAsync().toCompletableFuture().get(2,TimeUnit.SECONDS)).getCause());
            assertSame(renderer,field(driver,"renderer"));
            driver.closeAsync().toCompletableFuture().get(2,TimeUnit.SECONDS);
            assertTrue(((ExecutorService)field(driver,"owner")).isShutdown());
        } finally {((ExecutorService)field(driver,"owner")).shutdown();}
    }
    @Test void rejectedUnimportedReleaseRetainsTheExactPacketForRetry() throws Exception {
        var driver=driver();var lease=new Lease();var failure=new IllegalStateException("native release temporarily failed");
        lease.closeFailure=failure;var packet=new NativeLightingDriver.Packet(null,lease);
        field(driver,"current",CompletableFuture.completedFuture(packet));
        try {
            assertSame(failure,assertThrows(IllegalStateException.class,driver::retire));
            assertNull(field(driver,"current"));assertSame(packet,field(driver,"retiring"));
            assertEquals(0,lease.closes);assertSame(packet,driver.retire());
            assertNull(field(driver,"retiring"));assertEquals(1,lease.closes);assertEquals(2,lease.closeAttempts);
            assertNull(driver.retire());assertEquals(2,lease.closeAttempts);
        } finally {driver.close();}
    }
    @Test void interruptionStillRecoversThePacketAndPreservesTheInterruptFlag() throws Exception {
        var driver=driver();var lease=new Lease();var attempts=new AtomicInteger();
        var future=new Future<NativeLightingDriver.Packet>() {
            public boolean cancel(boolean interrupt){throw new AssertionError("A live packet must not be cancelled");}
            public boolean isCancelled(){return false;}
            public boolean isDone(){return attempts.get()>0;}
            public NativeLightingDriver.Packet get() throws InterruptedException {
                if(attempts.getAndIncrement()==0)throw new InterruptedException("injected consumer interruption");
                return new NativeLightingDriver.Packet(null,lease);
            }
            public NativeLightingDriver.Packet get(long timeout,TimeUnit unit){throw new AssertionError("Ownership wait must remain recoverable");}
        };
        field(driver,"current",future);
        try {
            driver.retire();assertTrue(Thread.currentThread().isInterrupted());assertEquals(1,lease.closes);assertNull(field(driver,"current"));
            assertEquals(2,attempts.get(),"Interrupted wait must be retried until its exact packet is recoverable");
        } finally {Thread.interrupted();driver.close();}
    }
}

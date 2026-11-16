package top.ceroxe.mcvulkanrt.renderer;

import java.lang.reflect.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Pure CPU ownership checks: no provider discovery, native initialization or GL context. */
class NativeLightingDriverLifecycleTest {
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
        private void owner(){assertSame(owner,Thread.currentThread(),"Transferred packet must retire on its consumer thread");}
        @Override public void transferTo(Thread consumer){owner();owner=java.util.Objects.requireNonNull(consumer);}
        @Override public Frame frame(){owner();throw new AssertionError("Retirement does not inspect frame resources");}
        @Override public void markImported(){owner();assertEquals(0,closes);imported=true;}
        @Override public void completionSignalEnqueued(){owner();assertTrue(imported);completed=true;}
        @Override public void close(){owner();closeAttempts++;if(closeFailure!=null){var failure=closeFailure;closeFailure=null;throw failure;}
            if(imported&&!completed)throw new IllegalStateException("Consumer GPU work is still active");closes++;}
    }
    @Test void cancelledPresentationRetiresCompletedUnimportedPacketOnTheConsumerThread() throws Exception {
        var driver=new NativeLightingDriver();var lease=new Lease();var closes=new AtomicInteger();var closeThread=new AtomicReference<Thread>();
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
        var driver=new NativeLightingDriver();var closes=new AtomicInteger();var closeThread=new AtomicReference<Thread>();
        var failure=new IllegalStateException("producer failed before acquiring a packet");
        field(driver,"renderer",renderer(closes,closeThread));field(driver,"current",CompletableFuture.failedFuture(failure));
        assertSame(failure,assertThrows(IllegalStateException.class,driver::close));
        assertEquals(1,closes.get());assertNotSame(Thread.currentThread(),closeThread.get());assertNull(field(driver,"current"));
        assertTrue(((ExecutorService)field(driver,"owner")).isShutdown());
        assertDoesNotThrow(driver::close,"A completed close remains idempotent even when retirement reported an error");
        assertEquals(1,closes.get());
    }
    @Test void successfulCloseIsIdempotentAndRejectsNewSceneWork() throws Exception {
        var driver=new NativeLightingDriver();var closes=new AtomicInteger();var closeThread=new AtomicReference<Thread>();
        field(driver,"renderer",renderer(closes,closeThread));driver.close();
        assertDoesNotThrow(driver::close);assertEquals(1,closes.get());
        assertThrows(IllegalStateException.class,()->driver.apply(SceneTransaction.empty(1)));
        assertTrue(((ExecutorService)field(driver,"owner")).isShutdown());
    }
    @Test void nativeCloseFailureKeepsTheOwnerAliveAndRetriesOnTheSameThread() throws Exception {
        var driver=new NativeLightingDriver();var attempts=new AtomicInteger();var closeThread=new AtomicReference<Thread>();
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
        var driver=new NativeLightingDriver();var lease=new Lease();var closes=new AtomicInteger();var closeThread=new AtomicReference<Thread>();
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
    @Test void rejectedUnimportedReleaseRetainsTheExactPacketForRetry() throws Exception {
        var driver=new NativeLightingDriver();var lease=new Lease();var failure=new IllegalStateException("native release temporarily failed");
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
        var driver=new NativeLightingDriver();var lease=new Lease();var attempts=new AtomicInteger();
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

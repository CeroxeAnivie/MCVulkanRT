package top.ceroxe.mcvulkanrt.renderer;

import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.LightingFrameLease;
import static org.junit.jupiter.api.Assertions.*;

final class LightingOwnerTest {
    @Test void ownerWorkOverlapsConsumerAndAllLeaseOperationsReturnToOwner()throws Exception {
        var consumer=Thread.currentThread();
        try(var owner=new LightingOwner(true)) {
            var apiThread=owner.call(Thread::currentThread);assertNotSame(consumer,apiThread);
            var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
            var work=owner.submit(()->{entered.countDown();assertTrue(release.await(2,TimeUnit.SECONDS));return 42;},true);
            try{assertTrue(entered.await(2,TimeUnit.SECONDS));assertFalse(work.isDone());}finally{release.countDown();}
            assertEquals(42,LightingOwner.await(work));
            assertTrue(work.completed>=work.started);assertTrue(work.started>=work.queued);
            assertEquals(apiThread.threadId(),work.thread);
            var calls=new ArrayList<String>();
            var borrowed=owner.acquire(()->Optional.of(new LightingFrameLease(){
                private void call(String name){assertSame(apiThread,Thread.currentThread());calls.add(name);}
                public Frame frame(){call("frame");return null;}
                public void markImported(){call("import");}
                public void completionSignalEnqueued(){call("complete");}
                public void close(){call("close");}
            })).orElseThrow();
            assertNull(borrowed.frame());borrowed.markImported();borrowed.completionSignalEnqueued();borrowed.close();
            assertEquals(List.of("frame","import","complete","close"),calls);
            var failure=new IllegalStateException("deliberate");
            assertSame(failure,assertThrows(IllegalStateException.class,()->owner.call(()->{throw failure;})));
            // Close/reopen follows world and renderer recreation, without reusing the former owner.
            owner.close();assertNotSame(apiThread,owner.call(Thread::currentThread));
        }
    }
    @Test void directControlKeepsTheCreatingThread() {
        try(var owner=new LightingOwner(false)) {assertSame(Thread.currentThread(),owner.call(Thread::currentThread));}
    }
}

package top.ceroxe.mcvulkanrt.diagnostics;

import java.util.*;
import org.junit.jupiter.api.Test;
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
}

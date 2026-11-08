package top.ceroxe.mcvulkanrt.bridge;

import org.junit.jupiter.api.Test;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import static org.junit.jupiter.api.Assertions.*;

class ShadowOnlyExtractionTest {
    @Test void cancellationClearsReusedShadowStateOnlyInsideItsExactScope(){
        Object renderer=new Object(),other=new Object();var state=new EntityRenderState();
        state.shadowPieces.add(null);state.shadowRadius=4;state.x=23;
        assertFalse(ShadowOnlyExtraction.clearGroundShadowIfActive(renderer,state));
        assertEquals(1,state.shadowPieces.size());assertEquals(4f,state.shadowRadius);
        try(var ignored=ShadowOnlyExtraction.open(renderer)){
            assertFalse(ShadowOnlyExtraction.clearGroundShadowIfActive(other,state));
            assertEquals(1,state.shadowPieces.size());
            assertTrue(ShadowOnlyExtraction.clearGroundShadowIfActive(renderer,state));
            assertTrue(state.shadowPieces.isEmpty());assertEquals(0f,state.shadowRadius);assertEquals(23d,state.x);
        }
    }
    @Test void scopeTargetsOnlyTheExactRendererAndRestoresOnFailure(){
        Object renderer=new Object(),other=new Object();
        assertFalse(ShadowOnlyExtraction.activeFor(renderer));
        assertThrows(IllegalStateException.class,()->{
            try(var ignored=ShadowOnlyExtraction.open(renderer)){
                assertTrue(ShadowOnlyExtraction.activeFor(renderer));
                assertFalse(ShadowOnlyExtraction.activeFor(other));
                throw new IllegalStateException("extraction failed");
            }
        });
        assertFalse(ShadowOnlyExtraction.activeFor(renderer));
    }
    @Test void nestedUnknownRendererDisablesOuterScopeAndRestoresIt(){
        Object renderer=new Object(),other=new Object();
        try(var outer=ShadowOnlyExtraction.open(renderer)){
            try(var unknown=ShadowOnlyExtraction.open(null)){
                assertFalse(ShadowOnlyExtraction.activeFor(renderer));
                assertFalse(ShadowOnlyExtraction.activeFor(null));
            }
            assertTrue(ShadowOnlyExtraction.activeFor(renderer));
            try(var inner=ShadowOnlyExtraction.open(other)){
                assertTrue(ShadowOnlyExtraction.activeFor(other));
                assertFalse(ShadowOnlyExtraction.activeFor(renderer));
            }
            assertTrue(ShadowOnlyExtraction.activeFor(renderer));
        }
        assertFalse(ShadowOnlyExtraction.activeFor(renderer));
    }
    @Test void anotherThreadCannotObserveTheActiveRenderer()throws InterruptedException{
        Object renderer=new Object();
        var seen=new java.util.concurrent.atomic.AtomicBoolean(true);
        try(var ignored=ShadowOnlyExtraction.open(renderer)){
            var thread=new Thread(()->seen.set(ShadowOnlyExtraction.activeFor(renderer)));
            thread.start();thread.join();
            assertFalse(seen.get());assertTrue(ShadowOnlyExtraction.activeFor(renderer));
        }
    }
}

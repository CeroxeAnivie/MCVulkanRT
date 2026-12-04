package top.ceroxe.mcvulkanrt.bridge;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static top.ceroxe.mcvulkanrt.bridge.ViewAreaDepartures.Slot.*;

class ViewAreaDeparturesTest {
    @Test void onlyAPublishedLoadedChunkWhichActuallyLeavesGetsATicket(){
        var tracker=new ViewAreaDepartures();var chunk=new Object();
        tracker.moving(1,11,null,chunk);tracker.moving(2,12,chunk,null);tracker.moving(3,13,chunk,new Object());
        tracker.moving(4,14,chunk,chunk);tracker.moving(5,15,chunk,chunk);
        assertTrue(tracker.advance(k->chunk,k->k==4?COMPLETE:INCOMPLETE).isEmpty());
        assertTrue(tracker.advance(k->chunk,k->ABSENT).isEmpty());
    }
    @Test void replacementDirtyAndWorldReleaseCannotWakeAnOldTicket(){
        var tracker=new ViewAreaDepartures();var chunk=new Object();
        for(long i=0;i<4;i++)tracker.moving(i,i+10,chunk,chunk);
        var leaves=tracker.advance(k->chunk,k->ABSENT);
        tracker.invalidate(0);tracker.advance(k->k==1?new Object():chunk,k->INCOMPLETE);
        var wake=tracker.advance(k->chunk,k->k==2?COMPLETE:ABSENT);
        assertEquals(1,wake.size());assertSame(leaves.get(2L),wake.get(2L));assertTrue(wake.get(2L).returned());
        assertTrue(leaves.get(3L).pending());tracker.clear();
        assertTrue(leaves.values().stream().noneMatch(ViewAreaDepartures.Ticket::pending));
        assertFalse(leaves.get(0L).returned());assertFalse(leaves.get(1L).returned());assertFalse(leaves.get(3L).returned());
    }
    @Test void proofTableIsBoundedEvenIfNoRendererConsumesThePublication(){
        var tracker=new ViewAreaDepartures();var chunk=new Object();
        for(long i=0;i<1024;i++)tracker.moving(i,i+10,chunk,chunk);
        assertEquals(256,tracker.advance(k->chunk,k->ABSENT).size());
        assertTrue(tracker.advance(k->chunk,k->ABSENT).isEmpty());
    }
}

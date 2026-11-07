package top.ceroxe.mcvulkanrt.bridge;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainCommitJournalTest {
    private static TerrainFrame.Section section(int x) {
        return TerrainMeshTest.quadSnapshot(0,-1,false).section(x,0,0,1);
    }
    @Test void coalescesRecompileAndRepositionWithoutPublishingIntermediateMesh() {
        var journal=new TerrainCommitJournal();var slot=new Object();journal.own(slot);
        var first=section(0);journal.commit(slot,List.of(first),true);
        var base=journal.snapshot(1);
        var intermediate=section(16);var latest=section(32);
        journal.commit(slot,List.of(intermediate),true);
        journal.release(slot);journal.commit(slot,List.of(latest),true);
        var current=journal.snapshot(2);
        assertSame(base.sections(),current.delta().base());
        assertEquals(List.of(first),current.delta().removals());
        assertEquals(List.of(latest),current.delta().upserts());
        assertEquals(List.of(latest),current.sections());
        assertEquals(List.of(first),base.sections(),"Old frame ownership must remain immutable");
    }
    @Test void lastUnloadIsPublishedAndLateCompletionCannotResurrectRetiredWorld() {
        var journal=new TerrainCommitJournal();var slot=new Object();journal.own(slot);
        var mesh=section(1024);journal.commit(slot,List.of(mesh),true);
        var base=journal.snapshot(1);
        journal.retire(slot);journal.commit(slot,List.of(section(2048)),true);
        var empty=journal.snapshot(2);
        assertTrue(empty.complete());assertTrue(empty.sections().isEmpty());
        assertEquals(List.of(mesh),empty.delta().removals());assertSame(base.sections(),empty.delta().base());
        assertTrue(empty.delta().upserts().isEmpty());assertEquals(0,journal.size());
        journal.clear();journal.commit(slot,List.of(mesh),true);
        assertTrue(journal.snapshot(3).sections().isEmpty());
    }
    @Test void oneOfThousandCommitsProducesOnlyOneReplacementAndKeepsOffscreenGeometry() {
        var journal=new TerrainCommitJournal();Object target=null;TerrainFrame.Section previous=null;
        for(int i=0;i<1000;i++) {
            var slot=new Object();journal.own(slot);var mesh=section(i*16);
            journal.commit(slot,List.of(mesh),true);
            if(i==400){target=slot;previous=mesh;}
        }
        var base=journal.snapshot(1);var replacement=section(6400);
        journal.commit(target,List.of(replacement),true);var next=journal.snapshot(2);
        assertEquals(1000,next.sections().size());
        assertTrue(next.sections().stream().anyMatch(s->s.x()==999*16),"Raster visibility must not discard shadow contributors");
        assertEquals(List.of(previous),next.delta().removals());
        assertEquals(List.of(replacement),next.delta().upserts());
        assertSame(base.sections(),next.delta().base());
    }
    @Test void unchangedCommitsAndCancelThenRestorePreserveSnapshotIdentity() {
        var journal=new TerrainCommitJournal();var slot=new Object();journal.own(slot);
        var mesh=section(0);journal.commit(slot,List.of(mesh),true);var base=journal.snapshot(1);
        journal.commit(slot,List.of(mesh),true);
        assertSame(base.sections(),journal.snapshot(2).sections());
        journal.release(slot);journal.commit(slot,List.of(mesh),true);
        assertSame(base.sections(),journal.snapshot(3).sections());
    }
    @Test void missedSnapshotAndUnsupportedCaptureNeverPretendToBeIncrementalOrComplete() {
        var journal=new TerrainCommitJournal();var slot=new Object();journal.own(slot);
        journal.commit(slot,List.of(section(0)),true);var first=journal.snapshot(1);
        journal.commit(slot,List.of(section(16)),false);var missed=journal.snapshot(2);
        assertFalse(missed.complete());
        journal.commit(slot,List.of(section(32)),true);var current=journal.snapshot(3);
        assertTrue(current.complete());assertSame(missed.sections(),current.delta().base());
        assertNotSame(first.sections(),current.delta().base(),"A consumer that skipped the incomplete frame must fully resync");
        assertThrows(UnsupportedOperationException.class,()->current.delta().upserts().clear());
    }
}

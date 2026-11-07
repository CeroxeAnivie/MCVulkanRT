package top.ceroxe.mcvulkanrt.bridge;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainCommitJournalTest {
    @Test void transparentContributorsAreRetainedAndRealAlphaChangesRemainIncremental() {
        var layer=java.util.Arrays.stream(net.minecraft.client.renderer.chunk.ChunkSectionLayer.values())
                .filter(net.minecraft.client.renderer.chunk.ChunkSectionLayer::translucent).findFirst().orElseThrow();
        var journal=new TerrainCommitJournal();var slot=new Object();journal.own(slot);
        var solid=section(0);var transparent=TerrainMeshTest.quadSnapshot(0,-1,layer).section(0,0,0,1);
        journal.commit(slot,List.of(solid,transparent),true);var first=journal.snapshot(1);
        assertEquals(2,first.sections().size());assertTrue(first.sections().contains(transparent));
        var duplicate=TerrainMeshTest.quadSnapshot(0,-1,layer).section(0,0,0,1);
        journal.commit(slot,List.of(section(0),duplicate),true);
        assertSame(first.sections(),journal.snapshot(2).sections());
        var changedAlpha=TerrainMeshTest.quadSnapshot(0,15,layer).section(0,0,0,1);
        journal.commit(slot,List.of(section(0),changedAlpha),true);var third=journal.snapshot(3);
        assertSame(solid,third.sections().getFirst());
        assertEquals(List.of(transparent),third.delta().removals());
        assertEquals(List.of(changedAlpha),third.delta().upserts());
    }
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
        var base=journal.snapshot(1);
        var replacement=TerrainMeshTest.quadSnapshot(0,12,false).section(6400,0,0,1);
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
    @Test void exactNativeRecompilationIsStoppedBeforeSnapshotAtlasAndSceneWork() {
        var journal=new TerrainCommitJournal();var slot=new Object();journal.own(slot);
        var original=section(0);journal.commit(slot,List.of(original),true);var first=journal.snapshot(1);
        var duplicate=section(0);assertNotEquals(original.mesh().id,duplicate.mesh().id);
        journal.commit(slot,List.of(duplicate),true);var second=journal.snapshot(2);
        assertSame(first.sections(),second.sections());
        assertSame(original,second.sections().getFirst());
        assertEquals(1,journal.work().exactMeshReuses());
        assertEquals(1,journal.work().unchangedCommits());
        journal.clear();assertEquals(0,journal.work().exactMeshReuses());
    }
    @Test void releaseThenExactRecompileRetainsTheAcceptedSourceIdentity() {
        var journal=new TerrainCommitJournal();var slot=new Object();journal.own(slot);
        var original=section(0);journal.commit(slot,List.of(original),true);var first=journal.snapshot(1);
        journal.release(slot);var duplicate=section(0);
        var retained=journal.commit(slot,List.of(duplicate),true);
        assertSame(original,retained.getFirst());
        assertSame(first.sections(),journal.snapshot(2).sections());
    }
    @Test void realChangeThenExactRestoreWithinOneBatchProducesNoDelta() {
        var journal=new TerrainCommitJournal();var slot=new Object();journal.own(slot);
        var original=section(0);journal.commit(slot,List.of(original),true);var first=journal.snapshot(1);
        var changed=TerrainMeshTest.quadSnapshot(0,12,false).section(0,0,0,1);
        journal.commit(slot,List.of(changed),true);journal.commit(slot,List.of(section(0)),true);
        assertSame(first.sections(),journal.snapshot(2).sections());
    }
    @Test void nativeLightmapAndTintChangesStillReachTheScene() {
        for(int offset:new int[]{0,12,16,24,26,27,111}) {
            var journal=new TerrainCommitJournal();var slot=new Object();journal.own(slot);
            var original=section(0);journal.commit(slot,List.of(original),true);var first=journal.snapshot(1);
            var changed=TerrainMeshTest.quadSnapshot(0,offset,false).section(0,0,0,1);
            journal.commit(slot,List.of(changed),true);var second=journal.snapshot(2);
            assertNotSame(first.sections(),second.sections(),"Real change at byte "+offset);
            assertEquals(List.of(changed),second.delta().upserts());
            assertEquals(0,journal.work().exactMeshReuses());
        }
    }
    @Test void partialRecompileKeepsUnchangedLayerAndPublishesChangedLayer() {
        var journal=new TerrainCommitJournal();var slot=new Object();journal.own(slot);
        var solid=section(0);var cutout=TerrainMeshTest.quadSnapshot(0,-1,true).section(0,0,0,1);
        journal.commit(slot,List.of(solid,cutout),true);journal.snapshot(1);
        var duplicateSolid=section(0);var changedCutout=TerrainMeshTest.quadSnapshot(0,12,true).section(0,0,0,1);
        journal.commit(slot,List.of(duplicateSolid,changedCutout),true);var next=journal.snapshot(2);
        assertSame(solid,next.sections().getFirst());
        assertSame(changedCutout,next.sections().get(1));
        assertEquals(List.of(changedCutout),next.delta().upserts());
        assertEquals(List.of(cutout),next.delta().removals());
        assertEquals(1,journal.work().exactMeshReuses());
    }
    @Test void nativeLayerReorderingDoesNotCreateAChangedSnapshot() {
        var journal=new TerrainCommitJournal();var slot=new Object();journal.own(slot);
        var solid=section(0);var cutout=TerrainMeshTest.quadSnapshot(0,-1,true).section(0,0,0,1);
        journal.commit(slot,List.of(solid,cutout),true);var first=journal.snapshot(1);
        journal.commit(slot,List.of(cutout,solid),true);
        assertSame(first.sections(),journal.snapshot(2).sections());
    }
    @Test void identicalGeometryCannotHideAnIncompleteCapture() {
        var journal=new TerrainCommitJournal();var slot=new Object();journal.own(slot);
        var solid=section(0);journal.commit(slot,List.of(solid),true);var first=journal.snapshot(1);
        journal.commit(slot,List.of(solid),false);var incomplete=journal.snapshot(2);
        assertFalse(incomplete.complete());assertSame(first.sections(),incomplete.delta().base());
        assertTrue(incomplete.delta().upserts().isEmpty());assertTrue(incomplete.delta().removals().isEmpty());
        journal.commit(slot,List.of(solid),true);assertTrue(journal.snapshot(3).complete());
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

package top.ceroxe.mcvulkanrt.bridge;

import java.util.EnumMap;
import java.util.List;
import java.util.Set;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainObservationTest {
    private static TerrainFrame.Section section(int x,int changedByte) {
        return TerrainMeshTest.quadSnapshot(0,changedByte,false).section(x,0,0,1);
    }
    private static List<TerrainFrame.Section> observe(TerrainCommitJournal journal,Object slot,
            List<TerrainFrame.Section> facts,boolean supported) {
        var meshes=new EnumMap<ChunkSectionLayer,TerrainMesh>(ChunkSectionLayer.class);
        for(var fact:facts)meshes.put(fact.mesh().layer,fact.mesh());
        var first=facts.isEmpty()?null:facts.getFirst();
        return journal.observe(slot,first==null?0:first.x(),first==null?0:first.y(),first==null?0:first.z(),meshes,supported);
    }
    @Test void oldNativeDrawSurvivesEmptyCommitBeforeFreezeAndTheNextFrameRemovesIt() {
        var journal=new TerrainCommitJournal();var selectedSlot=new Object();var offscreenSlot=new Object();
        journal.own(selectedSlot);journal.own(offscreenSlot);var old=section(0,-1);var offscreen=section(8192,-1);
        journal.commit(selectedSlot,List.of(old),true);journal.commit(offscreenSlot,List.of(offscreen),true);var before=journal.snapshot(1);
        journal.beginSelection();var raster=observe(journal,selectedSlot,List.of(old),true);
        journal.commit(selectedSlot,List.of(),true); // Vanilla's empty compile can publish outside copyLock.
        var selection=new TerrainReceiverSelection();selection.begin();selection.beginSection();selection.add(raster.getFirst());
        var frozen=selection.apply(journal.snapshot(2));
        assertSame(before.sections(),frozen.sections());assertEquals(List.of(old),frozen.receivers());assertTrue(frozen.complete());
        journal.beginSelection();assertTrue(observe(journal,selectedSlot,List.of(),true).isEmpty());var empty=journal.snapshot(3);
        assertEquals(List.of(offscreen),empty.sections());assertEquals(List.of(old),empty.delta().removals());assertTrue(empty.delta().upserts().isEmpty());
        assertSame(frozen.sections(),empty.delta().base());
    }
    @Test void sameSlotReplacementCannotAppendTwoGeometryVersionsAndUsesExactPublishedDeltaBase() {
        var journal=new TerrainCommitJournal();var slot=new Object();journal.own(slot);
        var old=section(0,-1);var next=section(0,12);journal.commit(slot,List.of(old),true);var first=journal.snapshot(1);
        journal.beginSelection();observe(journal,slot,List.of(old),true);journal.commit(slot,List.of(next),true);var selectedOld=journal.snapshot(2);
        assertSame(first.sections(),selectedOld.sections());assertEquals(1,selectedOld.sections().size());
        journal.beginSelection();observe(journal,slot,List.of(next),true);var selectedNew=journal.snapshot(3);
        assertEquals(List.of(next),selectedNew.sections());assertEquals(List.of(old),selectedNew.delta().removals());
        assertEquals(List.of(next),selectedNew.delta().upserts());assertSame(selectedOld.sections(),selectedNew.delta().base());
    }
    @Test void observingEmptyOverridesBothAnOldPublicationAndALaterNonemptyCommitOnlyForThisFrame() {
        var journal=new TerrainCommitJournal();var slot=new Object();journal.own(slot);
        var old=section(0,-1);var next=section(0,12);journal.commit(slot,List.of(old),true);journal.snapshot(1);
        journal.beginSelection();observe(journal,slot,List.of(),true);journal.commit(slot,List.of(next),true);var empty=journal.snapshot(2);
        assertTrue(empty.sections().isEmpty());assertEquals(List.of(old),empty.delta().removals());assertTrue(empty.delta().upserts().isEmpty());
        // Leaving the selection must converge to the live off-screen fact even without another commit.
        journal.beginSelection();var offscreen=journal.snapshot(3);
        assertEquals(List.of(next),offscreen.sections());assertEquals(List.of(next),offscreen.delta().upserts());
        assertTrue(offscreen.delta().removals().isEmpty());assertSame(empty.sections(),offscreen.delta().base());
    }
    @Test void completeSlotObservationIncludesTransparentSecondaryLayersDuringConcurrentReplacement() {
        var journal=new TerrainCommitJournal();var slot=new Object();var otherSlot=new Object();journal.own(slot);journal.own(otherSlot);
        var translucent=java.util.Arrays.stream(ChunkSectionLayer.values()).filter(ChunkSectionLayer::translucent).findFirst().orElseThrow();
        var solid=section(0,-1);var glass=TerrainMeshTest.quadSnapshot(0,-1,translucent).section(0,0,0,1);
        var nextSolid=section(0,12);var nextGlass=TerrainMeshTest.quadSnapshot(0,12,translucent).section(0,0,0,1);var offscreen=section(8192,-1);
        journal.commit(slot,List.of(solid,glass),true);journal.commit(otherSlot,List.of(offscreen),true);journal.snapshot(1);
        journal.beginSelection();observe(journal,slot,List.of(solid,glass),true);journal.commit(slot,List.of(nextSolid,nextGlass),true);
        var selected=journal.snapshot(2);assertEquals(Set.of(solid,glass,offscreen),Set.copyOf(selected.sections()));
        journal.beginSelection();var next=journal.snapshot(3);assertEquals(Set.of(nextSolid,nextGlass,offscreen),Set.copyOf(next.sections()));
        assertEquals(Set.of(solid,glass),Set.copyOf(next.delta().removals()));assertEquals(Set.of(nextSolid,nextGlass),Set.copyOf(next.delta().upserts()));
    }
    @Test void incompleteObservedCaptureRetriesOnTheNextCompleteObservationWithoutPinningFailure() {
        var journal=new TerrainCommitJournal();var slot=new Object();journal.own(slot);var mesh=section(0,-1);
        journal.commit(slot,List.of(mesh),true);journal.snapshot(1);journal.beginSelection();observe(journal,slot,List.of(mesh),false);
        var incomplete=journal.snapshot(2);assertFalse(incomplete.complete());
        journal.beginSelection();observe(journal,slot,List.of(mesh),true);var recovered=journal.snapshot(3);
        assertTrue(recovered.complete());assertEquals(List.of(mesh),recovered.sections());assertSame(incomplete.sections(),recovered.delta().base());
        assertTrue(recovered.delta().upserts().isEmpty());assertTrue(recovered.delta().removals().isEmpty());
    }
    @Test void unchangedObservationReusesPerSlotAndPublishedFactsAndRetirementCannotResurrectThem() {
        var journal=new TerrainCommitJournal();var slot=new Object();journal.own(slot);var mesh=section(0,-1);
        journal.commit(slot,List.of(mesh),true);var first=journal.snapshot(1);List<TerrainFrame.Section> perSlot=null;
        for(int frame=2;frame<102;frame++) {
            journal.beginSelection();var selected=observe(journal,slot,List.of(mesh),true);
            if(perSlot!=null)assertSame(perSlot,selected);perSlot=selected;assertSame(first.sections(),journal.snapshot(frame).sections());
        }
        journal.beginSelection();observe(journal,slot,List.of(mesh),true);journal.retire(slot);
        assertNull(observe(journal,slot,List.of(mesh),true));var retired=journal.snapshot(102);
        assertTrue(retired.sections().isEmpty());assertEquals(List.of(mesh),retired.delta().removals());assertEquals(1,journal.work().commits());
    }
}

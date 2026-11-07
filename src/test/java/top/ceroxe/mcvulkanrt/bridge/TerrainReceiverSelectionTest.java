package top.ceroxe.mcvulkanrt.bridge;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainReceiverSelectionTest {
    private static TerrainFrame.Section section(int x) {
        return TerrainMeshTest.quadSnapshot(0,-1,false).section(x,0,0,1);
    }
    @Test void nativeVisibilityNeverShrinksCommittedShadowResidencyOrCreatesAGeometryDelta() {
        var visible=section(0);var offscreen=section(8192);
        var resident=new TerrainFrame(1,true,List.of(visible,offscreen));
        var selection=new TerrainReceiverSelection();selection.begin();selection.beginSection();selection.add(visible);
        var first=selection.apply(resident);
        assertSame(resident.sections(),first.sections());assertEquals(List.of(visible),first.receivers());assertNull(first.delta());
        selection.begin();selection.beginSection();selection.add(offscreen);
        var turned=selection.apply(resident);
        assertSame(first.sections(),turned.sections());assertEquals(2,turned.sections().size());
        assertEquals(List.of(offscreen),turned.receivers());assertNull(turned.delta());
        assertEquals(List.of(visible),first.receivers(),"Previous exact frame owns immutable receiver facts");
    }
    @Test void nativeFadeAppliesOnlyToTheCurrentSectionAndStableSelectionRetainsIdentity() {
        var a=section(0);var b=section(16);var resident=new TerrainFrame(1,true,List.of(a,b));
        var selection=new TerrainReceiverSelection();selection.begin();selection.beginSection();selection.add(a);selection.visibility(.25f);
        selection.beginSection();selection.add(b);selection.visibility(1);var first=selection.apply(resident);
        assertEquals(.25f,first.receivers().getFirst().visibility());assertEquals(1,first.receivers().getLast().visibility());
        assertEquals(1,resident.sections().getFirst().visibility());
        selection.begin();selection.beginSection();selection.add(a);selection.visibility(.25f);
        selection.beginSection();selection.add(b);var same=selection.apply(resident);
        assertSame(first.receivers(),same.receivers());
        selection.begin();selection.beginSection();selection.add(a);selection.visibility(0);
        assertEquals(0,selection.apply(resident).receivers().getFirst().visibility(),"Native zero fade remains a selected receiver");
    }
    @Test void unsupportedVisibleCaptureAndResidentIncompletenessBothBlockExactFrame() {
        var mesh=section(0);var resident=new TerrainFrame(1,true,List.of(mesh));
        var selection=new TerrainReceiverSelection();selection.begin();selection.incomplete();
        assertFalse(selection.apply(resident).complete());
        selection.begin();selection.beginSection();selection.add(mesh);
        assertFalse(selection.apply(new TerrainFrame(2,false,List.of(mesh))).complete());
        assertTrue(selection.apply(resident).complete());
    }
    @Test void exactRasterCountStillRejectsMissingAndMismatchedCaptures() {
        var mesh=section(0);var resident=new TerrainFrame(1,true,List.of(mesh));
        var selection=new TerrainReceiverSelection();selection.begin();selection.beginSection();
        selection.add(mesh,mesh.mesh().rasterIndexCount());assertTrue(selection.apply(resident).complete());
        selection.begin();selection.add(mesh,mesh.mesh().rasterIndexCount()+6);assertFalse(selection.apply(resident).complete());
        selection.begin();selection.add(null,6);assertFalse(selection.apply(resident).complete());
    }
    @Test void clearDropsOnlySelectionAndRejectsInvalidFade() {
        var mesh=section(0);var resident=new TerrainFrame(1,true,List.of(mesh));
        var selection=new TerrainReceiverSelection();selection.begin();selection.beginSection();selection.add(mesh);
        assertThrows(IllegalArgumentException.class,()->selection.visibility(Float.NaN));
        assertThrows(IllegalArgumentException.class,()->selection.visibility(-1));
        assertThrows(IllegalArgumentException.class,()->selection.visibility(1.01f));
        selection.clear();var cleared=selection.apply(resident);
        assertTrue(cleared.receivers().isEmpty());assertSame(resident.sections(),cleared.sections());
    }
    @Test void commitsAfterSelectionFreezeCannotReplaceTheCurrentRasterReceiverFacts() {
        var journal=new TerrainCommitJournal();var slot=new Object();journal.own(slot);
        var first=section(0);journal.commit(slot,List.of(first),true);
        var selection=new TerrainReceiverSelection();selection.begin();selection.beginSection();selection.add(first);
        var frozen=selection.apply(journal.snapshot(1));
        // A completed upload after MC unlocks belongs to the next native draw selection.
        var replacement=TerrainMeshTest.quadSnapshot(0,12,false).section(0,0,0,1);
        journal.commit(slot,List.of(replacement),true);var later=journal.snapshot(2);
        assertEquals(List.of(first),frozen.sections());assertEquals(List.of(first),frozen.receivers());
        assertEquals(List.of(replacement),later.sections());assertTrue(frozen.complete());
        selection.begin();selection.beginSection();selection.add(replacement);var next=selection.apply(later);
        assertEquals(List.of(replacement),next.receivers());assertSame(later.sections(),next.sections());
        assertNotSame(frozen.sections(),next.sections());
    }
}

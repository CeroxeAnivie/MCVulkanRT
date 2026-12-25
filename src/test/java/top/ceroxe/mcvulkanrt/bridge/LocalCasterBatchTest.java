package top.ceroxe.mcvulkanrt.bridge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.renderer.CasterFrustum;
import top.ceroxe.mcvulkanrt.renderer.ShadowSampling;
import top.ceroxe.rt.renderer.api.SparseLightSource;

import static org.junit.jupiter.api.Assertions.*;

class LocalCasterBatchTest {
    private static final int LIMIT = 1024;
    private static final int POS_X = 1, POS_Y = 2, POS_Z = 4;
    private static final int NEG_X = 8, NEG_Y = 16, NEG_Z = 32;

    @Test
    void projectionBudgetFollowsDeliveredGridRatherThanMenuPreset(){
        int previous=129;
        for(int d=1;d<=5;d++){
            int budget=ShadowSampling.samplesPerBlock(Math.ceilDiv(2560,d),Math.ceilDiv(1494,d),2560,1494);
            assertTrue(budget<previous);
            assertEquals(Math.round(16f/d),budget);
            assertEquals(budget,ShadowSampling.samplesPerBlock(Math.ceilDiv(1919,d),Math.ceilDiv(1079,d),1919,1079));
            previous=budget;
        }
        assertEquals(10,ShadowSampling.samplesPerBlock(1200,675,1920,1080));
        assertEquals(16,ShadowSampling.samplesPerBlock(640,374,640,374));
    }

    @Test
    void restoreOnlyOverwrittenAndRepublishedPagesIncludingDormantLayers() {
        var pages=new LocalFeatureCasters.RestorePages();
        pages.allocate(16);
        assertEquals(0,pages.next(0,10));
        assertEquals(10,pages.end(0,10));
        pages.restored(10);
        assertEquals(-1,pages.next(0,10));
        pages.write(6);pages.write(7);pages.write(9);
        assertEquals(6,pages.next(0,10));assertEquals(8,pages.end(6,10));
        assertEquals(9,pages.next(8,10));
        pages.restored(8);
        assertEquals(-1,pages.next(0,8));
        assertEquals(9,pages.next(0,14));assertEquals(14,pages.end(9,14));
        pages.restored(14);pages.write(2);
        assertEquals(2,pages.next(0,8));assertEquals(3,pages.end(2,8));
        pages.allocate(32);
        assertEquals(0,pages.next(0,32));assertEquals(32,pages.end(0,32));
    }

    @Test
    void dynamicCandidatesRespectWorldBoundsAndFollowReassignedLights() {
        var random=new java.util.Random(1098);
        var lights=new ArrayList<SparseLightSource>();
        for(int i=0;i<320;i++)lights.add(light(i,random.nextInt(97)-48,0,random.nextInt(97)-48,12));
        int[] hits=new int[LIMIT],masks=new int[LIMIT];
        try(var local=new LocalCasterField()){
            var empty=new LocalFeatureCasters.Part(null,null,new double[]{-401,0,0,-400,1,1});
            for(var scene:List.of(lights,lights.subList(57,200),lights.reversed())){
                local.indexLights(scene);
                assertNotNull(empty.candidates(local));assertTrue(empty.candidates(local).isEmpty());
                for(int i=0;i<500;i++){
                    double x=random.nextInt(100)-50,z=random.nextInt(100)-50,d=i%5==0?24:.75;
                    var p=new LocalFeatureCasters.Part(null,null,new double[]{x-d,-1,z-d,x+d,1,z+d});
                    var candidates=p.candidates(local);
                    if(d<1){assertNotNull(candidates);assertTrue(candidates.size()<local.activeCount());}
                    else assertNull(candidates);
                    int count=LocalFeatureCasters.packPart(p,local,hits,masks),j=0;
                    for(int k=0;k<local.activeCount();k++){
                        int page=local.pageAt(k),mask=p.faces(local.owner(page));
                        if(mask!=0){assertEquals(page,hits[j]);assertEquals(mask,masks[j++]);}
                    }
                    assertEquals(j,count);
                }
            }
        }
    }

    @Test
    void sectionCandidatesMatchExhaustiveLightsAcrossPageChanges() {
        var random = new java.util.Random(49071);
        var lights = new ArrayList<SparseLightSource>();
        for (int i = 0; i < 96; i++) lights.add(light(i, random.nextInt(130)-65,
                random.nextInt(75)-37, random.nextInt(130)-65, 1+random.nextInt(15)));
        lights.add(light(125, -17.59, -8, -8, 0.1f));
        try (var local = new LocalCasterField()) {
            for (var scene : List.of(lights, lights.subList(54, lights.size()), lights.reversed())) {
                local.indexLights(scene);
                for (int x=-112; x<112; x+=16) for (int y=-80; y<80; y+=16) for (int z=-112; z<112; z+=16) {
                    var pages=local.pages(x,y,z);
                    int count=0;
                    for (int j=0; j<local.activeCount(); j++) {
                        int page=local.pageAt(j);
                        if (LocalCasterField.intersects(local.owner(page),x,y,z)) {
                            assertNotNull(pages);
                            assertEquals(page,pages.getInt(count++));
                        }
                    }
                    assertEquals(count,pages==null?0:pages.size());
                    assertEquals(count>0,local.reaches(x,y,z));
                }
            }
        }
    }

    @Test
    void packsEachIntersectingSlotOnceInLayerOrderAfterReorderingAndRecycling() {
        var camera = CameraFrame.create(1, 32, 32,
                new Matrix4f().setPerspective((float) Math.toRadians(65), 1, 1000, .05f, true),
                new Matrix4f(), 0, 0, 0);
        var frustum = new CasterFrustum(camera);
        // At z=-8 the right edge of the viewport is around x=5.1. The box emitter
        // stays offscreen, but its long-range variant reaches this part and the view.
        var offscreen = light(1, 11, 0, -8, 14);
        var tooShort = light(2, 11, 0, -8, 1);
        var outsidePart = light(3, 0, 0, -30, 4);
        var diagonal = light(4, -2, -2, -10, 5);
        var coincident = light(5, 0, 0, -8, 4);
        var replacement = light(6, 0, 2, -6, 5);
        assertTrue(frustum.reachesView(offscreen));
        assertFalse(frustum.reachesView(tooShort));
        var visible = List.of(offscreen, outsidePart, diagonal, tooShort, diagonal, coincident)
                .stream().filter(frustum::reachesView).toList();
        assertEquals(List.of(offscreen, outsidePart, diagonal, diagonal, coincident), visible);

        var part = new LocalFeatureCasters.Part(null, null, new double[]{-.5, -.5, -8.5, .5, .5, -7.5});
        int[] hits = new int[LIMIT], masks = new int[LIMIT];
        try (var local = new LocalCasterField()) {
            local.indexLights(visible);
            assertEquals(visible, local.lights(), "indexed keeps duplicate records for receiver lookup");
            int offscreenSlot = local.slot(offscreen), freeLater = local.slot(outsidePart);
            int diagonalSlot = local.slot(diagonal), coincidentSlot = local.slot(coincident);
            assertEquals(-1, local.slot(tooShort));
            assertPacked(part, local, hits, masks, new int[]{offscreenSlot, diagonalSlot, coincidentSlot},
                    new int[]{NEG_X, POS_X | POS_Y | POS_Z, 63});

            var reordered = List.of(coincident, diagonal, replacement, offscreen, coincident);
            local.indexLights(reordered);
            assertEquals(reordered, local.lights());
            assertEquals(-1, local.slot(outsidePart));
            assertEquals(freeLater, local.slot(replacement), "reuses the released page before allocating a new one");
            assertEquals(offscreenSlot, local.slot(offscreen));
            assertEquals(diagonalSlot, local.slot(diagonal));
            assertEquals(coincidentSlot, local.slot(coincident));
            assertPacked(part, local, hits, masks, new int[]{offscreenSlot, freeLater, diagonalSlot, coincidentSlot},
                    new int[]{NEG_X, NEG_Y | NEG_Z, POS_X | POS_Y | POS_Z, 63});

            local.indexLights(List.of());
            assertTrue(local.lights().isEmpty());
            assertEquals(-1, local.slot(replacement));
            assertEquals(-1, local.slot(offscreen));
            assertEquals(0, LocalFeatureCasters.packPart(part, local, hits, masks), "empty field cannot reuse stale hits");
        }
    }

    @Test
    void receiverIndexExcludesOnlyUnallocatedPagesAndRebuildsAfterRecycling(){
        var lights=new ArrayList<SparseLightSource>();
        for(int i=0;i<LIMIT+10;i++)lights.add(light(i, (i%64)*32-15.5,0,(i/64)*32-12,2));
        try(var field=new LocalCasterField()){
            var grid=new ReceiverLightGrid();
            for(var visible:List.of(lights,lights.subList(100,1034),lights.reversed(),lights.subList(0,0))){
                field.indexLights(visible);
                var bytes=grid.update(visible,field);
                assertEquals(visible.size(),bytes.getInt(8));
                int mask=bytes.getInt(0),base=bytes.getInt(4);
                for(int i=0;i<lights.size();i++){
                    int key=ReceiverLightGrid.key((int)Math.floor(lights.get(i).x()/8),0,(i/64)*4-2);
                    int slot=ReceiverLightGrid.hash(key)&mask;
                    int found=-1;
                    for(int j=0;j<=mask;j++,slot=(slot+1)&mask){
                        int k=16+12*slot;
                        if(bytes.getInt(k+8)==0)break;
                        if(bytes.getInt(k)!=key)continue;
                        assertEquals(1,bytes.getInt(k+8));
                        int address=bytes.getInt(4*bytes.getInt(k+4));
                        assertEquals(base+12*visible.indexOf(lights.get(i)),address);
                        found=(bytes.getInt(4*(address+11))&65535)-1;
                        assertTrue(found>=0,"slotless entry incorrectly scheduled for shading");
                        break;
                    }
                    assertEquals(field.slot(lights.get(i)),found);
                }
            }
        }
    }

    @Test
    void keepsFullReceiverSnapshotButBatchesOnlyTheFirst1024Records() {
        var visible = new ArrayList<SparseLightSource>();
        for (int i = 0; i <= LIMIT; i++) visible.add(light(i, 2, 0, -8, 4));
        var part = new LocalFeatureCasters.Part(null, null, new double[]{-.5, -.5, -8.5, .5, .5, -7.5});
        var expected = List.copyOf(visible);
        var rejected = expected.getLast();
        try (var local = new LocalCasterField()) {
            local.indexLights(visible);
            visible.clear();
            assertEquals(expected, local.lights(), "the receiver snapshot includes the slotless tail and owns its list");
            assertEquals(-1, local.slot(rejected));
            int[] hits = new int[LIMIT], masks = new int[LIMIT];
            assertEquals(LIMIT, LocalFeatureCasters.packPart(part, local, hits, masks));
            for (int i = 0; i < LIMIT; i++) {
                assertEquals(i, hits[i], "layer at packed index " + i);
                assertEquals(NEG_X, masks[i], "mask at packed index " + i);
                assertEquals(i, local.slot(expected.get(i)), "slot of selected light " + i);
            }

            // Advancing the selection boundary must promote the formerly slotless light.
            local.indexLights(expected.subList(1, expected.size()));
            assertEquals(-1, local.slot(expected.getFirst()));
            assertEquals(0, local.slot(rejected));
            assertEquals(LIMIT, LocalFeatureCasters.packPart(part, local, hits, masks));
            for (int i = 0; i < LIMIT; i++) {
                assertEquals(i, hits[i], "layer after promotion at packed index " + i);
                assertEquals(NEG_X, masks[i], "mask after promotion at packed index " + i);
            }
        }
    }

    private static void assertPacked(LocalFeatureCasters.Part part, LocalCasterField local, int[] hits, int[] masks,
            int[] expectedHits, int[] expectedMasks) {
        int count = LocalFeatureCasters.packPart(part, local, hits, masks);
        assertEquals(expectedHits.length, count);
        assertArrayEquals(expectedHits, Arrays.copyOf(hits, count));
        assertArrayEquals(expectedMasks, Arrays.copyOf(masks, count));
    }

    private static SparseLightSource light(long id, double x, double y, double z, float range) {
        return new SparseLightSource(id, SparseLightSource.Shape.BOX, x, y, z, .5f, .5f, .5f, 0, -1, 0,
                1, .5f, .25f, range / 15f, range, 1, 1, -1,
                SparseLightSource.Composition.VISIBLE_GROUP_CHANNEL_MAX, 0, true, SparseLightSource.Layer.STATIC,
                SparseLightSource.Attenuation.MANHATTAN_LINEAR, SparseLightSource.Visibility.CENTER_BOX_SUPPORT_V1, -1, -1);
    }
}

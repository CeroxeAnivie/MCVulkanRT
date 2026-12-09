package top.ceroxe.mcvulkanrt.renderer;

import java.nio.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.lighting.*;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

class NativeLightSourcesTest {
    @Test void torchSupportSurvivesSectionScanAndReplacementWithoutChangingTheLightField(){
        var translator=new NativeLightSources();var index=new BlockLightIndex();
        byte[] levels=new byte[4096];int[] colors=new int[4096];levels[0]=14;colors[0]=0xffc780|BlockLightIndex.TORCH_SUPPORT;
        index.replaceSection(0,0,0,levels,colors);
        var torch=translator.blocks(packed(index)).getFirst();
        assertEquals(SparseLightSource.Visibility.CENTER_SPHERE_SUPPORT_V1,torch.visibility());
        assertEquals(.5f,torch.halfX());
        assertEquals(1f/16f,torch.emitterRadius());
        var point=torch.withEmitterRadius(0);
        assertEquals(torch.visibilityRadius(),point.visibilityRadius());
        assertEquals(torch.intensity(),point.intensity());
        assertEquals(torch.attenuation(),point.attenuation());
        assertThrows(IllegalArgumentException.class,()->torch.withEmitterRadius(.5f));
        assertTrue(torch.visibilityRadius()>0 && torch.visibilityRadius()+.005f<.5f);
        index.set(0,0,0,14,0xffc780);var cube=translator.blocks(packed(index)).getFirst();
        assertEquals(-1f,cube.emitterRadius());
        assertEquals(torch.withVisibility(SparseLightSource.Visibility.CENTER_BOX_SUPPORT_V1),cube);
        index.set(0,0,0,14,colors[0]);assertEquals(torch,translator.blocks(packed(index)).getFirst());
    }
    private static ResourceData packed(BlockLightIndex index){return new ResourceData(ByteBuffer.wrap(index.pack().bytes()).order(ByteOrder.LITTLE_ENDIAN));}
    private static SparseLightSource at(List<SparseLightSource> sources,double x){return sources.stream().filter(source->source.x()==x).findFirst().orElseThrow();}
    @Test void unchangedSnapshotReusesItsListAndOverlappingPositionKeepsItsIdentity() {
        var translator=new NativeLightSources();var index=new BlockLightIndex();
        index.set(-17,32,63,12,0x804020);index.set(1,2,3,15);
        var firstBytes=packed(index);var first=translator.blocks(firstBytes);
        assertSame(first,translator.blocks(firstBytes));
        var source=at(first,-16.5);assertEquals(32.5,source.y());assertEquals(63.5,source.z());
        assertEquals(128/255f,source.red());assertEquals(64/255f,source.green());assertEquals(32/255f,source.blue());
        assertEquals(.5f,source.halfX());assertEquals(SparseLightSource.Layer.STATIC,source.layer());
        index.set(-17,32,63,9,0x123456);index.set(1,2,3,0);index.set(100,2,3,7);
        var second=translator.blocks(packed(index));assertEquals(source.id(),at(second,-16.5).id());
        assertNotEquals(source.red(),at(second,-16.5).red());assertEquals(2,second.size());
        assertThrows(UnsupportedOperationException.class,()->first.clear());
    }
    @Test void equalRepackedSnapshotsReuseOwnersAndALocalEditKeepsOtherSources() {
        var translator=new NativeLightSources();var index=new BlockLightIndex();
        index.set(0,0,0,15);index.set(1,0,0,14);index.set(64,0,0,13);
        var first=translator.blocks(packed(index));
        assertSame(first,translator.blocks(packed(index)),"A fresh byte wrapper is not a light mutation");
        var a=at(first,.5);var b=at(first,1.5);var c=at(first,64.5);
        index.set(0,0,0,12,0xff0000);
        var next=translator.blocks(packed(index));
        assertNotSame(a,at(next,.5));assertEquals(a.id(),at(next,.5).id());
        assertSame(b,at(next,1.5));assertSame(c,at(next,64.5));
        assertEquals(15,a.range(),"Previously submitted immutable snapshots stay intact");
        index.set(1,0,0,0);translator.blocks(packed(index));
        index.set(1,0,0,14);
        assertNotEquals(b.id(),at(translator.blocks(packed(index)),1.5).id(),"A retired position gets a fresh source lifetime");
    }
    @Test void orderingSurvivesHolesSparseLifetimesAndLavaSplits() {
        var translator=new NativeLightSources();
        var index=new BlockLightIndex();
        for(int x=-16;x<32;x++)index.set(x,0,0,15);
        var initial=translator.blocks(packed(index));
        for(int i=0;i<initial.size();i++)assertEquals(i,initial.get(i).id());
        var first=initial.getFirst();var last=initial.getLast();
        index.set((int)Math.floor(initial.get(7).x()),0,0,0);
        var dense=translator.blocks(packed(index));
        assertEquals(initial.stream().filter(s->s!=initial.get(7)).toList(),dense);
        for(var light:initial)if(light!=first&&light!=last)index.set((int)Math.floor(light.x()),0,0,0);
        var sparse=translator.blocks(packed(index));
        assertEquals(List.of(first,last),sparse);assertSame(first,sparse.getFirst());
        for(int x=80;x<84;x++)index.set(x,0,0,15,BlockLightIndex.LAVA_PATCH|0xff8010);
        var merged=translator.blocks(packed(index));
        assertEquals(3,merged.size());assertEquals(2f,merged.getLast().halfX());
        index.set(81,0,0,0);
        var split=translator.blocks(packed(index));
        assertEquals(4,split.size());
        assertEquals(split.stream().map(SparseLightSource::id).sorted().distinct().toList(),
                split.stream().map(SparseLightSource::id).toList());
        assertEquals(2f,merged.getLast().halfX());
        assertSame(split,translator.blocks(packed(index)));
        index.clear();assertTrue(translator.blocks(packed(index)).isEmpty());
    }
    @Test void aLongFlightRetainsOnlyCurrentPositionsAndReturningSourcesGetFreshIds() throws Exception {
        var translator=new NativeLightSources();var index=new BlockLightIndex();
        var ids=NativeLightSources.class.getDeclaredField("blockSections");ids.setAccessible(true);
        var scratch=NativeLightSources.class.getDeclaredField("blockSectionScratch");scratch.setAccessible(true);
        long first=-1;
        for(int step=0;step<512;step++) {
            index.clear();index.set(step*16,0,0,15);
            var current=translator.blocks(packed(index));if(step==0)first=current.getFirst().id();
            assertEquals(1,((Map<?,?>)ids.get(translator)).size(),"Retired chunks must not accumulate source identities");
            assertEquals(0,((Map<?,?>)scratch.get(translator)).size());
        }
        index.clear();assertTrue(translator.blocks(packed(index)).isEmpty());
        assertEquals(0,((Map<?,?>)ids.get(translator)).size());
        index.set(0,0,0,15);assertNotEquals(first,translator.blocks(packed(index)).getFirst().id());
        translator.reset();assertEquals(0,((Map<?,?>)ids.get(translator)).size());
    }
    @Test void dynamicMovementAndRetirementDoNotRebuildTheStaticSnapshot() {
        var translator=new NativeLightSources();var index=new BlockLightIndex();index.set(0,0,0,15);
        var bytes=packed(index);var blocks=translator.blocks(bytes);var dynamic=new DynamicLightBuffer();
        dynamic.begin();dynamic.add(-32.25,16.5,.125,12,0xff4080,.125f);
        var firstBytes=dynamic.finish(null);var first=translator.dynamic(firstBytes);assertSame(first,translator.dynamic(firstBytes));
        var source=first.getFirst();assertEquals(-32.25,source.x());assertEquals(16.5,source.y());assertEquals(.125,source.z());
        assertEquals(.125f,source.halfX());assertEquals(12,source.range());assertEquals(.8f,source.intensity());
        assertEquals(SparseLightSource.Layer.DYNAMIC,source.layer());assertTrue(source.id()>blocks.getFirst().id());
        assertEquals(SparseLightSource.Visibility.CENTER_SPHERE_SUPPORT_V1,source.visibility());
        dynamic.begin();dynamic.add(20,1,1,15,0xffffff,0);
        assertEquals(20,translator.dynamic(dynamic.finish(null)).getFirst().x());assertSame(blocks,translator.blocks(bytes));
        dynamic.begin();assertTrue(translator.dynamic(dynamic.finish(null)).isEmpty());assertSame(blocks,translator.blocks(bytes));
    }
    @Test void sourceRecordsPreserveV5ManhattanReachAndPerChannelMaximumComposition() {
        for(boolean dynamic:new boolean[]{false,true})for(float level:new float[]{1,7,15})for(float radius:new float[]{0,.125f,.5f}) {
            var source=NativeLightSources.source(1,0,0,0,radius,level,1,.5f,.25f,dynamic);
            assertEquals(SparseLightSource.Shape.BOX,source.shape());assertEquals(SparseLightSource.Attenuation.MANHATTAN_LINEAR,source.attenuation());
            assertEquals(SparseLightSource.Composition.VISIBLE_GROUP_CHANNEL_MAX,source.composition());assertEquals(0,source.group());
            assertEquals(dynamic?SparseLightSource.Visibility.CENTER_SPHERE_SUPPORT_V1:SparseLightSource.Visibility.CENTER_BOX_SUPPORT_V1,source.visibility());
            for(float x:new float[]{0,.1f,1,4,16})for(float y:new float[]{0,.5f,3}) {
                double old=Math.max(0,level-Math.max(Math.abs(x)-radius,0)-Math.max(Math.abs(y)-radius,0))/15;
                double distance=Math.max(Math.abs(x-source.x())-source.halfX(),0)+Math.max(Math.abs(y-source.y())-source.halfY(),0);
                double api=source.intensity()*Math.max(1-distance/source.range(),0);
                assertEquals(old,api,1e-7,"Source conversion changed V5 falloff");
            }
        }
    }
}

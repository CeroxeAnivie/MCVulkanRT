package top.ceroxe.mcvulkanrt.lighting;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LightTransitionTest {
    private static final long START = 1_000_000_000L, HALF = LightTransition.DURATION_NS / 2;

    @Test void stateChangesInterpolateSublevelsAndSettleWithoutFrameHistory() {
        var index = new BlockLightIndex();
        index.set(0,0,0,5,0xff0000);
        index.setSmooth(0,0,0,15,0x0000ff,START);
        assertEquals(15,index.level(0,0,0),"State queries are authoritative, not smoothed");
        var initial = sample(index,START);
        var middle = sample(index,START+HALF);
        assertEquals(5,initial[0]); assertEquals(10,middle[0],.0001);
        assertEquals(.5,middle[1],.0001); assertEquals(.5,middle[3],.0001);
        assertEquals(15,sample(index,START+HALF*2)[0]);
        assertFalse(index.transitioning(),"Completed transitions release their memory");
    }

    @Test void interruptedTogglesContinueFromDisplayedEnergyAndUnloadsHaveNoGhosts() {
        var index = new BlockLightIndex();
        index.set(0,0,0,15,0xff8800);
        index.setSmooth(0,0,0,0,0xffffff,START);
        float fading = sample(index,START+HALF)[0];
        index.setSmooth(0,0,0,15,0x0088ff,START+HALF);
        assertEquals(fading,sample(index,START+HALF)[0],.0001,"Rapid toggles must not reset to either endpoint");
        index.removeChunk(0,0);
        assertFalse(index.transitioning()); assertEquals(0,index.pack(null,START+HALF,true).sources());
        index.set(0,0,0,15); index.setSmooth(0,0,0,0,0xffffff,START);
        assertEquals(0,index.sourceCount()); assertEquals(1,index.pack(null,START+HALF,true).sources());
        assertEquals(0,index.pack(null,START+HALF*2,true).sources());
    }

    @Test void repeatedTargetDoesNotRestartTransitionAndCaptureReadinessIsExplicit() {
        var index = new BlockLightIndex();
        index.setSmooth(0,0,0,15,0xff00ff,START);
        index.setSmooth(0,0,0,15,0xff00ff,START+HALF);
        assertEquals(7.5,sample(index,START+HALF)[0],.0001);
        assertEquals(1,bytes(index.pack(null,START,true)).getInt(16));
        assertEquals(0,bytes(index.pack(null,START,false)).getInt(16));
        index.clear(); assertFalse(index.transitioning());
    }

    @Test void retiringOnlyAFadingSourceInvalidatesAnAlreadyUploadedFrame() {
        for(int cleanup=0;cleanup<4;cleanup++) {
            var index=new BlockLightIndex();
            index.set(0,0,0,15);index.setSmooth(0,0,0,0,0xffffff,START);
            assertEquals(0,index.sourceCount()); assertEquals(1,index.pack(null,START+HALF,true).sources());
            long uploadedRevision=index.revision();
            switch(cleanup) {
                case 0 -> index.removeChunk(0,0);
                case 1 -> index.clear();
                case 2 -> index.replaceSection(0,0,0,null);
                case 3 -> index.set(0,0,0,0);
            }
            assertTrue(index.revision()>uploadedRevision,"Cleanup must invalidate GPU light data: "+cleanup);
            assertFalse(index.transitioning());assertEquals(0,index.pack(null,START+HALF,true).sources());
        }
    }

    private static ByteBuffer bytes(BlockLightIndex.Packed packed) {
        return ByteBuffer.wrap(packed.bytes()).order(ByteOrder.LITTLE_ENDIAN);
    }

    @Test void gpuTrajectoriesStayImmutableUntilAnActualStateChangeAndRetireOnce() {
        var index = new BlockLightIndex();
        index.set(0,0,0,5,0xff0000);
        index.setSmooth(0,0,0,15,0x0000ff,START);
        var first = index.packTimeline(null,START,true);
        long revision = index.revision();
        assertArrayEquals(first.bytes(),index.packTimeline(null,START+HALF,true).bytes(),
                "Progress belongs to the GPU clock, not a new CPU payload");
        assertEquals(revision,index.revision());
        var data = bytes(first);
        assertEquals(BlockLightIndex.TIMELINE_MAGIC,data.getInt(0));
        int source = 0;
        for (int bucket=0;bucket<=data.getInt(4);bucket++) {
            int record=(BlockLightIndex.HEADER_WORDS+bucket*8)*4;
            if(data.getInt(record+16)!=0) { source=data.getInt(record+12)*4; break; }
        }
        assertTrue(source>0); assertEquals(5,data.getFloat(source+8));
        assertEquals(START,data.getLong(source+24));
        assertEquals(15,(data.getInt(source)>>>12)&15);
        index.advance(START+LightTransition.DURATION_NS);
        assertFalse(index.transitioning()); assertTrue(index.revision()>revision);
        long retired=index.revision(); index.advance(START+LightTransition.DURATION_NS+1);
        assertEquals(retired,index.revision(),"Final-mask invalidation must happen once");
        index.setSmooth(0,0,0,0,0xffffff,START+LightTransition.DURATION_NS);
        assertEquals(1,index.packTimeline(null,START+LightTransition.DURATION_NS,true).sources());
        index.removeChunk(0,0);
        assertEquals(0,index.packTimeline(null,START+LightTransition.DURATION_NS,true).sources());
    }
    @Test void timelinePagesKeepOldSnapshotsAndIgnoreChangesOutsideTheEnvelope() {
        var index=new BlockLightIndex();
        for(int x=0;x<32;x++) index.set(x,0,0,8,0x123456);
        var range=new BlockLightIndex.SectionRange(0,0,0,1,0,0);
        var timeline=new BlockLightTimeline();
        var first=timeline.capture(index,range,START,true);
        byte[] original=new byte[first.data().byteSize()];first.data().bytes().get(original);
        index.set(1600,0,0,15,0xffffff);
        var outside=timeline.capture(index,range,START,true);
        assertSame(first.data(),outside.data());assertEquals(0,outside.changedBytes());
        index.setSmooth(0,0,0,15,0x0099ff,START);
        var changed=timeline.capture(index,range,START,true);
        assertTrue(changed.changedBytes()>0 && changed.changedBytes()<changed.data().byteSize());
        var midpoint=timeline.capture(index,range,START+HALF,true);
        assertSame(changed.data(),midpoint.data());
        byte[] retained=new byte[first.data().byteSize()];first.data().bytes().get(retained);
        assertArrayEquals(original,retained,"Submitting later pages must preserve in-flight snapshots");
        index.removeChunk(0,0);
        assertEquals(16,timeline.capture(index,range,START+HALF,true).sources());
        index.clear();assertEquals(0,timeline.capture(index,range,START+HALF,true).sources());
    }
    @Test void pageSnapshotsMatchDenseTimelineAcrossMutationAndOwnershipChanges() {
        var random=new java.util.Random(631807);
        var timeline=new BlockLightTimeline();
        var index=new BlockLightIndex();
        long now=START;
        for(int step=0;step<240;step++) {
            now+=5_000_000L;
            int x=random.nextInt(-20,21),z=random.nextInt(-20,21),level=random.nextInt(16),rgb=random.nextInt(1<<24);
            switch(step%8) {
                case 0,1 -> index.set(x,0,z,level,rgb);
                case 2 -> index.setSmooth(x,0,z,level,rgb,now);
                case 3 -> {
                    byte[] levels=new byte[4096];
                    for(int i=0;i<48;i++) levels[random.nextInt(4096)]=(byte)random.nextInt(16);
                    index.replaceSection(x>>4,0,z>>4,levels);
                }
                case 4 -> index.removeChunk(x>>4,z>>4);
                case 5 -> index.advance(now+LightTransition.DURATION_NS);
                case 6 -> {
                    if(step%24==6) index.clear();
                    else { index.set(0,0,0,15);index.setSmooth(0,0,0,0,0xffffff,now); }
                }
                case 7 -> { index=new BlockLightIndex();index.set(0,0,0,15,rgb); }
            }
            var range=step%3==0 ? new BlockLightIndex.SectionRange(-1,0,-1,0,0,0) : null;
            boolean complete=step%2==0;
            var actual=timeline.capture(index,range,now,complete);
            var expected=index.packTimeline(range,now,complete);
            assertEquals(expected.sources(),actual.sources(),"source count at step "+step);
            assertEquals(expected.sections(),actual.sections(),"section count at step "+step);
            var dense=bytes(expected);
            var pages=actual.data().bytes().order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(dense.getInt(16),pages.getInt(16),"capture readiness at step "+step);
            assertEquals(timelineLights(dense),timelineLights(pages),"GPU trajectories at step "+step);
        }
    }

    private static java.util.Map<String,java.util.List<Integer>> timelineLights(ByteBuffer data) {
        var result=new java.util.HashMap<String,java.util.List<Integer>>();
        for(int bucket=0;bucket<=data.getInt(4);bucket++) {
            int record=(BlockLightIndex.HEADER_WORDS+bucket*8)*4,count=data.getInt(record+16);
            int offset=data.getInt(record+12)*4;
            for(int i=0;i<count;i++) {
                int light=offset+i*BlockLightIndex.TIMELINE_STRIDE*4,local=data.getInt(light)&4095;
                String key=(data.getInt(record)*16+(local&15))+","+
                        (data.getInt(record+4)*16+((local>>4)&15))+","+
                        (data.getInt(record+8)*16+((local>>8)&15));
                var words=new java.util.ArrayList<Integer>();
                for(int word=0;word<BlockLightIndex.TIMELINE_STRIDE;word++) words.add(data.getInt(light+word*4));
                assertNull(result.put(key,words),"duplicate GPU source "+key);
            }
        }
        return result;
    }

    private static float[] sample(BlockLightIndex index, long now) {
        var data = bytes(index.pack(null,now,true));
        assertEquals(1,data.getInt(8));
        for(int bucket=0;bucket<=data.getInt(4);bucket++) {
            int record=(BlockLightIndex.HEADER_WORDS+bucket*8)*4;
            if(data.getInt(record+16)==0) continue;
            int source=data.getInt(record+12)*4;
            return new float[]{data.getFloat(source+8),data.getFloat(source+12),data.getFloat(source+16),data.getFloat(source+20)};
        }
        throw new AssertionError("Missing transitional source");
    }
}

package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RetainedFeatureCaptureTest {
    private static final VertexFormat FORMAT=VertexFormat.builder(0)
            .addAttribute("Position",GpuFormat.RGB32_FLOAT).addAttribute("UV0",GpuFormat.RG32_FLOAT)
            .addAttribute("Color",GpuFormat.RGBA8_UNORM).addAttribute("UV2",GpuFormat.RG16_SINT)
            .addAttribute("Normal",GpuFormat.RGBA8_SNORM).build();
    private static final FeatureGeometry.Material MATERIAL=new FeatureGeometry.Material(null,true,false);
    private static final Object STREAM=new Object();
    private static ByteBuffer quad(float x,float y,float z){
        int stride=FORMAT.getVertexSize();
        var source=ByteBuffer.allocateDirect(4*stride).order(ByteOrder.LITTLE_ENDIAN);
        int uv=FORMAT.getElement("UV0").offset(),color=FORMAT.getElement("Color").offset();
        int light=FORMAT.getElement("UV2").offset(),normal=FORMAT.getElement("Normal").offset();
        for(int i=0;i<4;i++){
            int at=i*stride;float u=i==1||i==2?1:0,v=i>=2?1:0;
            source.putFloat(at,x+u).putFloat(at+4,y+v).putFloat(at+8,z);
            source.putFloat(at+uv,u).putFloat(at+uv+4,v).putInt(at+color,0xffaabbcc);
            source.putInt(at+light,120|(240<<16)).putInt(at+normal,127<<16);
        }
        return source;
    }
    private static FeatureGeometry.Part capture(RetainedFeatureCapture cache,Object owner,ByteBuffer source,int x,int y,int z){
        return cache.capture(owner,STREAM,MATERIAL,source,FORMAT,PrimitiveTopology.QUADS,0,4,0,0,0,x,y,z,2);
    }
    private static void assertWorldMatches(FeatureGeometry.Part part,ByteBuffer source,int x,int y,int z){
        var expected=FeatureVertices.decode(source,FORMAT,PrimitiveTopology.QUADS,4,0,0,0);
        int[] origin={x,y,z};
        for(int i=0;i<expected.positions().length;i++){
            float world=expected.positions()[i]+origin[i%3];
            float actual=part.vertices().positions()[i]+part.transform().element(i%3*4+3);
            assertEquals(Float.floatToRawIntBits(world),Float.floatToRawIntBits(actual),"world coordinate "+i);
        }
        assertArrayEquals(expected.uv(),part.vertices().uv());
        assertArrayEquals(expected.colors(),part.vertices().colors());
        assertArrayEquals(expected.light(),part.vertices().light());
        assertArrayEquals(expected.normals(),part.vertices().normals());
        assertArrayEquals(expected.indices(),part.vertices().indices());
    }

    @Test void identicalAndTranslatedOwnersShareGeometryButKeepIndependentMotionIdentities(){
        var cache=new RetainedFeatureCapture(1<<20);Object a=new Object(),b=new Object();
        cache.begin();
        var first=capture(cache,a,quad(3,4,5),16,32,-16);
        var second=capture(cache,b,quad(20,30,40),16,32,-16);
        assertSame(first.vertices(),second.vertices());
        assertNotSame(first.identity(),second.identity());
        var published=first.vertices().asset(1,2);
        float[] oldPositions=first.vertices().positions().clone();
        cache.end();

        cache.begin();
        var movedB=capture(cache,b,quad(21,30,40),16,32,-16);
        var movedA=capture(cache,a,quad(3.5f,4,5),16,32,-16);
        assertSame(first.vertices(),movedA.vertices());assertSame(first.vertices(),movedB.vertices());
        assertSame(first.identity(),movedA.identity());assertSame(second.identity(),movedB.identity());
        assertWorldMatches(movedA,quad(3.5f,4,5),16,32,-16);
        assertWorldMatches(movedB,quad(21,30,40),16,32,-16);
        assertEquals(19f,first.transform().element(3));assertEquals(19.5f,movedA.transform().element(3));
        assertArrayEquals(oldPositions,first.vertices().positions());
        for(int i=0;i<oldPositions.length;i++)assertEquals(oldPositions[i],published.positions().get(i));
        cache.end();
    }

    @Test void stationaryCaptureAndSectionCrossingReuseTheExactPublishedPart(){
        var cache=new RetainedFeatureCapture(1<<20);Object owner=new Object();
        cache.begin();var first=capture(cache,owner,quad(15,2,-1),16,0,0);cache.end();
        cache.begin();assertSame(first,capture(cache,owner,quad(15,2,-1),16,0,0));cache.end();
        cache.begin();var crossed=capture(cache,owner,quad(-1,2,-1),32,0,0);cache.end();
        assertSame(first,crossed);
        assertWorldMatches(crossed,quad(-1,2,-1),32,0,0);
    }

    @Test void lateDeformationReconstructsTheCheckedPrefixAndLeavesBorrowedMeshUntouched(){
        var cache=new RetainedFeatureCapture(1<<20);Object owner=new Object();
        cache.begin();var first=capture(cache,owner,quad(3,4,5),16,0,0);cache.end();
        var old=first.vertices().asset(1,2);float[] original=first.vertices().positions().clone();
        var source=quad(4,4,5);int last=3*FORMAT.getVertexSize();source.putFloat(last,4.125f);
        cache.begin();var changed=capture(cache,owner,source,16,0,0);cache.end();
        assertSame(first.identity(),changed.identity());assertNotSame(first.vertices(),changed.vertices());
        assertSame(first.transform(),changed.transform(),"deformation keeps the previous pose basis");
        assertSame(first.vertices().uv(),changed.vertices().uv());
        assertSame(first.vertices().light(),changed.vertices().light());
        assertSame(first.vertices().normals(),changed.vertices().normals());
        assertWorldMatches(changed,source,16,0,0);
        assertArrayEquals(original,first.vertices().positions());
        for(int i=0;i<original.length;i++)assertEquals(original[i],old.positions().get(i));
    }

    @Test void translationThatChangesWorldRoundingRebuildsInsteadOfMovingAnyVertex(){
        int origin=1<<24;var cache=new RetainedFeatureCapture(1<<20);Object owner=new Object();
        cache.begin();var first=capture(cache,owner,quad(0,0,0),origin,0,0);cache.end();
        var source=quad(1.5f,0,0);
        cache.begin();var changed=capture(cache,owner,source,origin,0,0);cache.end();
        assertSame(first.identity(),changed.identity());assertNotSame(first.vertices(),changed.vertices());
        assertEquals(2f,changed.vertices().positions()[0]);
        assertWorldMatches(changed,source,origin,0,0);
        assertWorldMatches(first,quad(0,0,0),origin,0,0);
    }

    @Test void everyMaterialChannelInvalidatesSharingWithoutDroppingTheLastCorner(){
        for(String channel:new String[]{"UV0","Color","UV2","Normal"}){
            var cache=new RetainedFeatureCapture(1<<20);Object owner=new Object();
            cache.begin();var first=capture(cache,owner,quad(0,0,0),0,0,0);cache.end();
            var source=quad(0,0,0);int at=3*FORMAT.getVertexSize()+FORMAT.getElement(channel).offset();
            if(channel.equals("UV0"))source.putFloat(at,.875f);
            else if(channel.equals("Color"))source.putInt(at,0x7f998877);
            else if(channel.equals("UV2"))source.putInt(at,80|(160<<16));
            else source.putInt(at,127<<8);
            cache.begin();var changed=capture(cache,owner,source,0,0,0);cache.end();
            assertSame(first.identity(),changed.identity());assertNotSame(first.vertices(),changed.vertices(),channel);
            assertWorldMatches(changed,source,0,0,0);
            assertWorldMatches(first,quad(0,0,0),0,0,0);
        }
    }

    // Camera-relative RGB32_FLOAT input as stored by BufferBuilder. Add the camera back in
    // decodeRange, exactly as captureShadowRange does. Corner 3 can move without changing the AABB.
    private static ByteBuffer cameraQuad(double camera,float lastX){
        var data=quad(0,0,0);
        for(int i=0;i<4;i++){
            float world=i==3?lastX:i==0?-67f:-66f;
            data.putFloat(i*FORMAT.getVertexSize(),(float)(world-camera));
        }
        return data;
    }
    private static FeatureGeometry.Part cameraCapture(RetainedFeatureCapture cache,Object owner,double camera,ByteBuffer data){
        int origin=(int)Math.floor(camera/16)*16;
        cache.begin();var part=cache.capture(owner,STREAM,MATERIAL,data,FORMAT,PrimitiveTopology.QUADS,
                0,4,camera-origin,0,0,origin,0,0,FeatureGeometry.SHADOW_CASTER);cache.end();return part;
    }
    @Test void cameraReadditionThatRoundsBackToThePublishedMeshReusesBothPoseAndVertices(){
        var cache=new RetainedFeatureCapture(1<<20);var owner=new Object();
        var first=cameraCapture(cache,owner,-64,cameraQuad(-64,-67));
        var data=cameraQuad(-63.93,-67);
        assertNotEquals(-2f,(float)(data.getFloat(FORMAT.getVertexSize())+(-63.93+64)),
                "The right corner really changed in section-local floats");
        for(int i=0;i<100;i++){
            double camera=i%2==0?-63.93:-64;
            var current=cameraCapture(cache,owner,camera,cameraQuad(camera,-67));
            assertSame(first,current);assertSame(first.vertices(),current.vertices());assertSame(first.transform(),current.transform());
        }
        // The same rounded positions with a different vertex payload are not the old mesh.
        int lastUv=3*FORMAT.getVertexSize()+FORMAT.getElement("UV0").offset();data.putFloat(lastUv,.375f);
        var painted=cameraCapture(cache,owner,-63.93,data);
        assertNotSame(first.vertices(),painted.vertices());assertEquals(.375f,painted.vertices().uv()[6]);
    }
    @Test void oneUlpOfRealMotionAtTheLastCornerIsNotJitterEvenWithUnchangedBounds(){
        var cache=new RetainedFeatureCapture(1<<20);var owner=new Object();
        var initial=cameraCapture(cache,owner,-64,cameraQuad(-64,-67));
        var original=initial.vertices().positions().clone();float last=-67;
        // Capture several draws without any submit acknowledgement. Every one must stand on
        // its own: skipping an intermediate publication must not hide subpixel motion.
        for(int i=0;i<16;i++){
            last=Math.nextUp(last);double camera=i%2==0?-63.93:-64;
            var current=cameraCapture(cache,owner,camera,cameraQuad(camera,last));
            assertNotSame(initial.vertices(),current.vertices());assertSame(initial.transform(),current.transform());
            for(int k=0;k<4;k++)assertEquals(k==3?last:k==0?-67f:-66f,
                    current.vertices().positions()[3*k]+current.transform().element(3));
        }
        assertArrayEquals(original,initial.vertices().positions());
    }

    @Test void newOwnerSharesUnchangedChannelsAndKeepsAnIndependentPose(){
        var cache=new RetainedFeatureCapture(1<<20);
        var firstSource=quad(1,2,3);
        var otherSource=quad(4,5,6);
        int lastUv=3*FORMAT.getVertexSize()+FORMAT.getElement("UV0").offset();
        otherSource.putFloat(lastUv,.375f);
        cache.begin();
        var first=capture(cache,new Object(),firstSource,0,0,0);
        var other=capture(cache,new Object(),otherSource,16,32,48);
        cache.end();

        assertNotSame(first.identity(),other.identity());
        assertNotSame(first.transform(),other.transform());
        assertSame(first.vertices().positions(),other.vertices().positions());
        assertSame(first.vertices().colors(),other.vertices().colors());
        assertNotSame(first.vertices().uv(),other.vertices().uv());
        assertWorldMatches(first,firstSource,0,0,0);
        assertWorldMatches(other,otherSource,16,32,48);
    }

    @Test void countAndByteLimitsEvictUnusedOwnersWithoutReusingAnOverflowIdentity(){
        for(var cache:List.of(new RetainedFeatureCapture(1<<20,1),new RetainedFeatureCapture(0,8))){
            Object owner=new Object();cache.begin();
            var first=capture(cache,owner,quad(0,0,0),0,0,0);
            var overflow=capture(cache,owner,quad(1,0,0),0,0,0);
            var nextOverflow=capture(cache,owner,quad(2,0,0),0,0,0);
            assertNotSame(first.identity(),overflow.identity());assertNotSame(overflow.identity(),nextOverflow.identity());
            assertTrue(cache.rangeCount()<=1);assertTrue(cache.retainedBytes()<=1<<20);cache.end();
            cache.begin();cache.end();
            cache.begin();var returned=capture(cache,owner,quad(0,0,0),0,0,0);cache.end();
            assertNotSame(first.identity(),returned.identity());
        }
    }

    @Test void ownershipSlicesSkipRigidGeometryOnceEvenWhenItCrossesSourceBoundaries(){
        Object fallback=new Object(),a=new Object(),b=new Object();
        var actual=new ArrayList<RetainedFeatureCapture.Span>();
        RetainedFeatureCapture.visitRanges(fallback,32,4,
                List.of(new RetainedFeatureCapture.Span(a,4,12),new RetainedFeatureCapture.Span(b,16,28)),
                List.of(new RigidFeatureCapture.Span(8,20,true),new RigidFeatureCapture.Span(24,28,false)),
                (owner,first,end)->actual.add(new RetainedFeatureCapture.Span(owner,first,end)));
        assertEquals(List.of(new RetainedFeatureCapture.Span(fallback,0,4),new RetainedFeatureCapture.Span(a,4,8),
                new RetainedFeatureCapture.Span(b,20,24),new RetainedFeatureCapture.Span(b,24,28),
                new RetainedFeatureCapture.Span(fallback,28,32)),actual);
    }

    @Test void customSubmitThatFinishesAnotherSubmitsPrimitiveKeepsItsCombinedDecode(){
        var actual=new ArrayList<RetainedFeatureCapture.Span>();Object fallback=new Object();
        RetainedFeatureCapture.visitRanges(fallback,8,4,List.of(new RetainedFeatureCapture.Span(new Object(),0,2),
                new RetainedFeatureCapture.Span(new Object(),2,8)),List.of(),
                (owner,first,end)->actual.add(new RetainedFeatureCapture.Span(owner,first,end)));
        assertEquals(List.of(new RetainedFeatureCapture.Span(fallback,0,8)),actual);
    }
}

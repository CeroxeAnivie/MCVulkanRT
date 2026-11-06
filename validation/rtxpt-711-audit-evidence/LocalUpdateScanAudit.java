package top.ceroxe.rt.renderer.rtxpt;

import java.nio.file.*;
import java.lang.management.ManagementFactory;
import java.util.*;
import top.ceroxe.rt.renderer.api.*;

/** Counts actual published-code list visits for one independent local edit. */
public final class LocalUpdateScanAudit {
    static final class Counted<T> extends AbstractList<T> {
        final List<T> values; long reads;
        Counted(List<T> values){this.values=values;}
        public int size(){return values.size();}
        public T get(int index){reads++;return values.get(index);}
    }
    public static void main(String[] args) throws Exception {
        var thread=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
        thread.setThreadAllocatedMemoryEnabled(true);
        var out=Path.of("local-scan-output").toAbsolutePath();Files.createDirectories(out);
        var rows=new ArrayList<Object>();
        for(int size:new int[]{256,4096}) {
            var original=new RtxptScene();var tx=SceneTransaction.builder(1).resetScene();
            for(long id=1;id<=size;id++)tx.upsert(MaterialAsset.builder(id).roughness(.8f).build())
                .upsert(MeshAsset.builder(id,new float[]{0,0,0,1,0,0,0,1,0},new int[]{0,1,2},new long[]{id}).build())
                .upsert(SceneInstance.builder(id,id).build());
            original.retain(tx.build());var request=RtxptNativeLightingMatrixNativeSelfTest.frame(0,1);
            var previous=original.items(request);var changed=new RtxptScene(original);
            changed.retain(SceneTransaction.builder(2).upsert(MaterialAsset.builder(1).roughness(.7f).build()).build());
            var current=changed.items(request);
            if(current!=previous)throw new AssertionError("Expected shared cached items for material-only edit");
            var stable=new Counted<>(previous);
            if(!RtxptScene.sameStructure(stable,stable))throw new AssertionError("Stable structure");
            long[] cpu=new long[5],allocated=new long[5];long oldVisits=0,newVisits=0;
            for(int sample=-2;sample<5;sample++) {
                var oldList=new Counted<>(previous);var newList=new Counted<>(current);
                var dir=Files.createTempDirectory(out,"n"+size+"-");
                long bytes=thread.getThreadAllocatedBytes(Thread.currentThread().threadId()),start=thread.getCurrentThreadCpuTime();
                var delta=RtxptDelta.prepare(dir,original,changed,oldList,newList,Map.of());
                long elapsed=thread.getCurrentThreadCpuTime()-start,used=thread.getThreadAllocatedBytes(Thread.currentThread().threadId())-bytes;
                if(delta.materials()!=1||delta.meshes()!=0||delta.textures()!=0)throw new AssertionError("Fixture is not a one-material edit: "+delta);
                if(sample>=0){cpu[sample]=elapsed;allocated[sample]=used;}
                oldVisits=oldList.reads;newVisits=newList.reads;
            }
            Arrays.sort(cpu);Arrays.sort(allocated);
            var row=RtxptJson.object("meshes",size,"changedMaterials",1,"changedGeometry",0,
                "sameListStructureReadsPerCall",stable.reads,"deltaPreviousItemReads",oldVisits,"deltaCurrentItemReads",newVisits,
                "ownerAllocatedBytesP50",allocated[2],"threadCpuNanosP50",cpu[2]);rows.add(row);
            System.out.println("LOCAL_SCAN_ACTUAL "+RtxptJson.encode(row));
        }
        Files.writeString(out.resolve("result.json"),RtxptJson.encode(RtxptJson.object("observationalAudit",true,"rows",rows,
            "scope","Published RtxptDelta.prepare only; includes translation and file writes; no GPU/FPS claim; five measured CPU samples after two warmups")));
        System.out.println("LOCAL_SCAN_AUDIT PASS observationOnly=true");
    }
}

import java.nio.file.*;
import java.util.*;
import jdk.jfr.consumer.*;

/** Stream existing recordings without retaining JFR's class-loader graph. */
class RendererJfrEvidence {
    static String quote(String value) { return "\""+Objects.toString(value,"").replace("\"","\"\"").replace('\n',' ').replace('\r',' ')+"\""; }
    static String stack(RecordedEvent event) {
        if(event.getStackTrace()==null)return "";
        var text=new StringBuilder();int count=0;
        for(var frame:event.getStackTrace().getFrames()) {
            if(count++==12)break;
            if(!text.isEmpty())text.append(" <- ");
            var method=frame.getMethod();text.append(method.getType().getName()).append('.').append(method.getName()).append(':').append(frame.getLineNumber());
        }
        return text.toString();
    }
    public static void main(String[] args)throws Exception {
        var names=Set.of("Render thread","MCVulkanRT-lighting-owner","MCVulkanRT-flight-writer","MCVulkanRT-cost-writer");
        try(var recording=new RecordingFile(Path.of(args[0]));var out=Files.newBufferedWriter(Path.of(args[1]))) {
            out.write("type,epoch_ns,duration_ns,thread,os_thread,details,stack\n");
            while(recording.hasMoreEvents()) {
                var event=recording.readEvent();String type=event.getEventType().getName();
                boolean sample=type.equals("jdk.ExecutionSample")||type.equals("jdk.NativeMethodSample");
                var thread=sample?event.getThread("sampledThread"):event.getThread();
                boolean relevant=type.equals("jdk.GCPhasePause")||type.equals("jdk.GarbageCollection")
                    ||type.equals("jdk.GCHeapSummary")||type.equals("jdk.ObjectAllocationSample")
                    ||type.equals("jdk.DirectBufferStatistics")
                    ||type.equals("jdk.NativeMemoryUsage")||type.equals("jdk.NativeMemoryUsageTotal")
                    ||type.equals("top.ceroxe.rt.renderer.rtxpt.ResourcePacketMemory")
                    ||type.equals("mcvulkanrt.BenchmarkWindow")||type.equals("mcvulkanrt.SlowFrame")
                    ||type.equals("mcvulkanrt.ReuseDecision")||type.equals("mcvulkanrt.CostState")||type.equals("mcvulkanrt.SceneChange")
                    ||type.equals("mcvulkanrt.NativeSubmit")
                    ||type.equals("top.ceroxe.rt.FrameDispatch")
                    ||((sample||type.equals("jdk.ThreadPark")||type.equals("jdk.JavaMonitorEnter"))
                       &&thread!=null&&thread.getJavaName()!=null&&names.contains(thread.getJavaName()));
                if(!relevant)continue;
                var details=new StringBuilder();
                for(String key:List.of("sequence","revision","frame","intervalMs","rayTracing","streaming","frames","fps","gcId","name","cause",
                        "sceneRevision","submittedSequence","completedSequence","blockLights","pendingLightChunks","loadedChunks",
                        "terrainTriangles","residentMeshes","rtWidth","rtHeight","reused","focused","iconified","throttle",
                        "when","heapUsed","weight","objectClass","count","totalCapacity","memoryUsed",
                        "type","reserved","committed",
                        "action","pool","usedBytes","capacityBytes","releasedBytes",
                        "x","y","z","cameraSequence","terrainBytes","residentInstances",
                        "nativeWidth","nativeHeight","cpuFrameNs","session","submission","startJavaNs",
                        "terrainCommits","terrainExactMeshReuses","terrainUnchangedCommits",
                        "operation","payloadBytes","reasonMask","meshUploads","meshBaselineUpdates","meshReplacements",
                        "meshRemovals","newInstances","maskChanges","fadeOnlyChanges","sceneApplied")) {
                    if(event.hasField(key)){
                        Object value=event.getValue(key);
                        if(value instanceof RecordedClass recordedClass)value=recordedClass.getName();
                        if(!details.isEmpty())details.append(';');details.append(key).append('=').append(value);
                    }
                }
                if(type.equals("jdk.GCHeapSummary")) {
                    RecordedObject space=event.getValue("heapSpace");
                    for(String key:List.of("committedSize","reservedSize"))
                        if(space.hasField(key))details.append(';').append("heap_").append(key).append('=').append((Object)space.getValue(key));
                }
                var start=event.getStartTime();long epoch=start.getEpochSecond()*1_000_000_000L+start.getNano();
                out.write(type+","+epoch+","+event.getDuration().toNanos()+","+quote(thread==null?"":thread.getJavaName())+","+(thread==null?0:thread.getOSThreadId())+","+quote(details.toString())+","+quote(stack(event))+"\n");
            }
        }
    }
}

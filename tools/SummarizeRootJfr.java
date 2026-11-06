import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.io.*;
import jdk.jfr.consumer.*;

/** Streaming reduction: retains useful stacks without recursively serializing JFR class loaders. */
class SummarizeRootJfr {
    public static void main(String[] args) throws Exception {
        try(var input=new RecordingFile(Path.of(args[0]));var out=Files.newBufferedWriter(Path.of(args[1]),StandardCharsets.UTF_8)) {
            out.write("type,epoch_ns,duration_ns,os_thread,stack\n");
            while(input.hasMoreEvents()) {
                var e=input.readEvent();String type=e.getEventType().getName();
                if(!type.equals("jdk.GCPhasePause")&&!type.equals("jdk.ExecutionSample")&&!type.equals("jdk.NativeMethodSample"))continue;
                long tid=e.hasField("sampledThread")&&e.getThread("sampledThread")!=null?e.getThread("sampledThread").getOSThreadId():0;
                if(!type.equals("jdk.GCPhasePause")&&tid!=Long.parseLong(args[2]))continue;
                StringBuilder stack=new StringBuilder();
                if(e.getStackTrace()!=null)for(var f:e.getStackTrace().getFrames()) {
                    var m=f.getMethod();if(stack.length()>0)stack.append(";");
                    stack.append(m.getType().getName()).append('.').append(m.getName()).append(':').append(f.getLineNumber());
                }
                var time=e.getStartTime();long epoch=time.getEpochSecond()*1_000_000_000L+time.getNano();
                out.write(type+","+epoch+","+e.getDuration().toNanos()+","+tid+",\""+stack.toString().replace("\"","\"\"")+"\"\n");
            }
        }
    }
}

import jdk.jfr.consumer.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
class McMotionHotspots {
    public static void main(String[] args) throws Exception {
        Path file=Path.of(args[0]);Instant start=null,end=null;
        try(var r=new RecordingFile(file)) {while(r.hasMoreEvents()) {var e=r.readEvent();
            if(e.getEventType().getName().equals("mcvulkanrt.BenchmarkWindow")&&e.getBoolean("rayTracing")&&e.getBoolean("streaming")) {
                start=e.getStartTime();end=e.getEndTime();System.out.println("Motion window "+start+" .. "+end+" fps="+e.getDouble("fps"));
            }
        }}
        if(start==null) throw new IllegalStateException("No moving RT sample");
        Map<String,Long> samples=new HashMap<>(),phaseNs=new HashMap<>(),phaseCount=new HashMap<>();
        long samplesN=0,oldN=0,newN=0,oldSum=0,newSum=0;
        try(var r=new RecordingFile(file)) {while(r.hasMoreEvents()) {var e=r.readEvent();String name=e.getEventType().getName();
            if(name.equals("mcvulkanrt.GpuTiming")) {
                long n=e.getLong("completedSamples"),sum=n*e.getLong("averageTraceNanos");
                if(!e.getStartTime().isAfter(start)) {oldN=n;oldSum=sum;}
                if(!e.getStartTime().isAfter(end)) {newN=n;newSum=sum;}
            }
            if(e.getStartTime().isBefore(start)||e.getStartTime().isAfter(end)) continue;
            if(name.equals("mcvulkanrt.RenderPhase")) {
                String key=e.getString("operation");phaseNs.merge(key,e.getDuration().toNanos(),Long::sum);phaseCount.merge(key,1L,Long::sum);
            }
            if(name.equals("jdk.ExecutionSample")||name.equals("jdk.NativeMethodSample")) {
                var t=e.getThread("sampledThread");var stack=e.getStackTrace();
                if(t==null||!t.getJavaName().equals("Render thread")||stack==null||stack.getFrames().isEmpty()) continue;
                samplesN++;
                String key=String.join(" <- ",stack.getFrames().stream().limit(5).map(f->f.getMethod().getType().getName()+"."+f.getMethod().getName()).toList());
                samples.merge(key,1L,Long::sum);
            }
        }}
        System.out.printf(Locale.ROOT,"Moving GPU trace average (lifetime deltas): %.4f ms across %d frames%n",(newSum-oldSum)/1e6/(newN-oldN),newN-oldN);
        final long total=samplesN;
        samples.entrySet().stream().sorted(Map.Entry.<String,Long>comparingByValue().reversed()).limit(20).forEach(e->System.out.printf(Locale.ROOT,"%4d %5.1f%% %s%n",e.getValue(),100.0*e.getValue()/total,e.getKey()));
        phaseNs.entrySet().stream().sorted(Map.Entry.<String,Long>comparingByValue().reversed()).forEach(e->System.out.printf(Locale.ROOT,"Phase %s total %.2f ms count %d mean %.3f ms (thresholded)%n",e.getKey(),e.getValue()/1e6,phaseCount.get(e.getKey()),e.getValue()/1e6/phaseCount.get(e.getKey())));
    }
}

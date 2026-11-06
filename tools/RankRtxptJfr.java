import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.regex.*;
import jdk.jfr.consumer.*;

/** Bounded streaming JFR stack ranks for the real-time showcase intervals. */
class RankRtxptJfr {
    public static void main(String[] args) throws Exception {
        String log=Files.readString(Path.of(args[1]));
        var ranges=new LinkedHashMap<String,Instant[]>();
        var pattern=Pattern.compile("MCVULKANRT_PERF_(BEGIN|END): label=([^,]+),[^\\n]*?utc=([^,]+)");
        var matcher=pattern.matcher(log);
        while(matcher.find()) ranges.computeIfAbsent(matcher.group(2),k->new Instant[2])[matcher.group(1).equals("BEGIN")?0:1]=Instant.parse(matcher.group(3));
        var counts=new LinkedHashMap<String,Map<String,Long>>();
        for(var label:ranges.keySet()) counts.put(label,new HashMap<>());
        try(var file=new RecordingFile(Path.of(args[0]))) {
            while(file.hasMoreEvents()) {
                var e=file.readEvent();String type=e.getEventType().getName();
                if(!type.equals("jdk.ExecutionSample")&&!type.equals("jdk.NativeMethodSample")) continue;
                var thread=e.getThread("sampledThread");
                if(thread==null||!thread.getJavaName().equals("Render thread")||e.getStackTrace()==null) continue;
                var key=new StringBuilder(type+": ");
                int depth=0;
                for(var frame:e.getStackTrace().getFrames()) {
                    if(depth++==14) break;
                    if(depth>1) key.append(" ← ");
                    var m=frame.getMethod();key.append(m.getType().getName()).append('.').append(m.getName()).append(':').append(frame.getLineNumber());
                }
                for(var entry:ranges.entrySet()) {
                    var bounds=entry.getValue();var time=e.getStartTime();
                    if(bounds[0]!=null&&bounds[1]!=null&&!time.isBefore(bounds[0])&&!time.isAfter(bounds[1])) {
                        var rank=counts.get(entry.getKey());
                        if(rank.size()<10000||rank.containsKey(key.toString())) rank.merge(key.toString(),1L,Long::sum);
                    }
                }
            }
        }
        var report=new StringBuilder("# Render-thread Java/JNI stack samples\n\nCounts indicate sampled stack occupancy; they are not exact durations. Native-driver symbols require the paired native sampler.\n");
        for(var entry:counts.entrySet()) {
            long total=entry.getValue().values().stream().mapToLong(Long::longValue).sum();
            report.append("\n## ").append(entry.getKey()).append("\n\nSamples: ").append(total).append("\n\n|Samples|Share|Stack|\n|---:|---:|---|\n");
            entry.getValue().entrySet().stream().sorted(Map.Entry.<String,Long>comparingByValue().reversed()).limit(30)
                    .forEach(row->report.append(String.format(Locale.ROOT,"|%d|%.2f%%|%s|%n",row.getValue(),100.0*row.getValue()/Math.max(1,total),row.getKey())));
        }
        Files.writeString(Path.of(args[2]),report);System.out.println(args[2]);
    }
}

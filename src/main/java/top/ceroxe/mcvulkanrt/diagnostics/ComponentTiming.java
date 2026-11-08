package top.ceroxe.mcvulkanrt.diagnostics;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

/** Opt-in CPU accounting. Worker work and render-thread wall time are never added together. */
public final class ComponentTiming {
    public static final boolean ENABLED=Boolean.getBoolean("mcvulkanrt.componentTiming");
    private static final class Counter { final LongAdder nanos=new LongAdder(),calls=new LongAdder(),units=new LongAdder(); }
    private record Sample(long nanos,long calls,long units) {}
    private static final Map<String,Counter> counters=new ConcurrentHashMap<>();
    private static Map<String,Sample> before=Map.of();
    private static String window;
    private static final boolean TRACE=Boolean.getBoolean("mcvulkanrt.frameTrace");
    private static Map<String,Sample> traceBefore=Map.of();
    private static final StringBuilder traceRows=new StringBuilder();
    private static int traceFrame;
    public static void nameWindow(String value){if(ENABLED)window=value;}
    public static void traceFrame(long interval,float yaw,float pitch){
        if(!ENABLED||!TRACE||window==null)return;
        var now=snapshot();
        if(interval>=16_666_667L){
            for(var entry:now.entrySet()){
                var a=entry.getValue();var b=traceBefore.getOrDefault(entry.getKey(),new Sample(0,0,0));
                long ns=a.nanos-b.nanos,calls=a.calls-b.calls,units=a.units-b.units;
                if(ns==0&&calls==0&&units==0)continue;
                traceRows.append(window).append(',').append(traceFrame).append(',').append(interval/1e6).append(',')
                    .append(yaw).append(',').append(pitch).append(',').append(entry.getKey().replace('|',','))
                    .append(',').append(ns).append(',').append(calls).append(',').append(units).append('\n');
            }
        }
        traceBefore=now;traceFrame++;
    }
    private static void flushTrace(){
        if(!TRACE)return;
        String output=System.getProperty("mcvulkanrt.frameTraceFile");
        if(output!=null)try{
            Path path=Path.of(output);if(path.getParent()!=null)Files.createDirectories(path.getParent());
            if(!Files.exists(path))Files.writeString(path,"window,frame,interval_ms,yaw,pitch,stage,thread,nanos,calls,units\n",StandardCharsets.UTF_8);
            Files.writeString(path,traceRows,StandardCharsets.UTF_8,StandardOpenOption.APPEND);
        }catch(java.io.IOException failure){throw new IllegalStateException("Cannot write frame trace",failure);}
        traceRows.setLength(0);traceBefore=Map.of();
    }
    private ComponentTiming() {}
    public static long start(){return ENABLED?System.nanoTime():0;}
    private static String key(String stage){return stage+"|"+(Thread.currentThread().getName().equals("Render thread")?"render":"worker");}
    public static void end(String stage,long started){
        if(!ENABLED||started==0)return;long elapsed=System.nanoTime()-started;
        var counter=counters.computeIfAbsent(key(stage),k->new Counter());counter.nanos.add(elapsed);counter.calls.increment();
    }
    public static void count(String name,long amount){if(ENABLED)counters.computeIfAbsent(key(name),k->new Counter()).units.add(amount);}
    public static void addNanos(String stage,long nanos){if(ENABLED){var counter=counters.computeIfAbsent(key(stage),k->new Counter());counter.nanos.add(nanos);counter.calls.increment();}}
    private static Map<String,Sample> snapshot(){
        Map<String,Sample> values=new TreeMap<>();counters.forEach((k,c)->values.put(k,new Sample(c.nanos.sum(),c.calls.sum(),c.units.sum())));return values;
    }
    public static void beginWindow(boolean rt,boolean streaming){
        if(!ENABLED)return;window=(streaming?"flight":"stationary")+(rt?"-rt":"-native");before=snapshot();if(TRACE){traceBefore=before;traceRows.setLength(0);traceFrame=0;}
    }
    public static void endWindow(int frames){
        if(!ENABLED||window==null)return;var after=snapshot();String name=window;window=null;
        var csv=new StringBuilder();
        for(var entry:after.entrySet()){
            var a=entry.getValue();var b=before.getOrDefault(entry.getKey(),new Sample(0,0,0));
            long ns=a.nanos-b.nanos,calls=a.calls-b.calls,units=a.units-b.units;if(ns==0&&calls==0&&units==0)continue;
            String[] key=entry.getKey().split("\\|");double totalMs=ns/1e6,perFrame=totalMs/Math.max(1,frames);
            String line=String.format(Locale.ROOT,"%s,%d,%s,%s,%d,%d,%d,%.6f,%.9f%n",name,frames,key[0],key[1],ns,calls,units,totalMs,perFrame);csv.append(line);
            MCVulkanRTClient.LOG.info("COMPONENT_TIMING window={} frames={} stage={} thread={} totalMs={} msPerFrame={} calls={} units={}",name,frames,key[0],key[1],totalMs,perFrame,calls,units);
        }
        String output=System.getProperty("mcvulkanrt.componentTimingFile");if(output!=null)try{
            Path path=Path.of(output);if(path.getParent()!=null)Files.createDirectories(path.getParent());
            if(!Files.exists(path))Files.writeString(path,"window,frames,stage,thread,nanos,calls,units,total_ms,ms_per_frame\n",StandardCharsets.UTF_8);
            Files.writeString(path,csv,StandardCharsets.UTF_8,StandardOpenOption.APPEND);
        }catch(java.io.IOException failure){throw new IllegalStateException("Cannot write component timing",failure);}
        flushTrace();before=Map.of();
    }
}

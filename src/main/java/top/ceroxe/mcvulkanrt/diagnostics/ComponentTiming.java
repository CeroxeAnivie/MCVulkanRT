package top.ceroxe.mcvulkanrt.diagnostics;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.LongAdder;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

/** Opt-in CPU accounting. Worker work and render-thread wall time are never added together. */
public final class ComponentTiming {
    public static final boolean ENABLED=Boolean.getBoolean("mcvulkanrt.componentTiming");
    private static final class Counter {
        final String stage,thread;
        final LongAdder nanos=new LongAdder(),calls=new LongAdder(),units=new LongAdder();
        int index;
        Counter(String stage,String thread){this.stage=stage;this.thread=thread;}
    }
    private static final Map<String,Counter> renderCounters=new ConcurrentHashMap<>(),workerCounters=new ConcurrentHashMap<>();
    private static final Object counterLock=new Object();
    private static volatile Counter[] counters=new Counter[0];
    private static long[] samples=new long[0],windowBefore=new long[0],traceBefore=new long[0];
    private static volatile String window;
    private static final List<Runnable> windowEndListeners = new CopyOnWriteArrayList<>();
    private static final boolean TRACE=Boolean.getBoolean("mcvulkanrt.frameTrace");
    private static final StringBuilder traceRows=new StringBuilder();
    private static int traceFrame;
    private static final Comparator<Counter> COUNTER_ORDER=Comparator.comparing((Counter counter)->counter.stage).thenComparing(counter->counter.thread);
    public static void nameWindow(String value){if(ENABLED)window=value;}
    /** The asynchronous renderer uses the same formal sampling window as the frame trace. */
    public static boolean windowActive(){return window!=null;}
    /** Registers a window-end notification and returns an action that unregisters it. */
    public static Runnable onWindowEnd(Runnable listener) {
        windowEndListeners.add(listener);
        return () -> windowEndListeners.remove(listener);
    }
    public static void traceFrame(long interval,float yaw,float pitch){
        if(!ENABLED||!TRACE||window==null)return;
        var now=snapshot();
        if(interval>=16_666_667L){
            for(var counter:now){
                int offset=counter.index*3;
                long ns=samples[offset]-traceBefore[offset],calls=samples[offset+1]-traceBefore[offset+1],units=samples[offset+2]-traceBefore[offset+2];
                if(ns==0&&calls==0&&units==0)continue;
                traceRows.append(window).append(',').append(traceFrame).append(',').append(interval/1e6).append(',')
                    .append(yaw).append(',').append(pitch).append(',').append(counter.stage).append(',').append(counter.thread)
                    .append(',').append(ns).append(',').append(calls).append(',').append(units).append('\n');
            }
        }
        System.arraycopy(samples,0,traceBefore,0,now.length*3);traceFrame++;
    }
    private static void flushTrace(){
        if(!TRACE)return;
        String output=System.getProperty("mcvulkanrt.frameTraceFile");
        if(output!=null)try{
            Path path=Path.of(output);if(path.getParent()!=null)Files.createDirectories(path.getParent());
            if(!Files.exists(path))Files.writeString(path,"window,frame,interval_ms,yaw,pitch,stage,thread,nanos,calls,units\n",StandardCharsets.UTF_8);
            Files.writeString(path,traceRows,StandardCharsets.UTF_8,StandardOpenOption.APPEND);
        }catch(java.io.IOException failure){throw new IllegalStateException("Cannot write frame trace",failure);}
        traceRows.setLength(0);
    }
    private ComponentTiming() {}
    public static long start(){return ENABLED?System.nanoTime():0;}
    private static Counter counter(String stage){
        boolean renderThread=Thread.currentThread().getName().equals("Render thread");
        var table=renderThread?renderCounters:workerCounters;
        Counter existing=table.get(stage);
        if(existing!=null)return existing;
        return table.computeIfAbsent(stage,key->{
            var counter=new Counter(key,renderThread?"render":"worker");
            synchronized(counterLock){
                Counter[] current=counters;counter.index=current.length;var updated=Arrays.copyOf(current,current.length+1);
                updated[counter.index]=counter;counters=updated;
            }
            return counter;
        });
    }
    public static void end(String stage,long started){
        if(!ENABLED||started==0)return;long elapsed=System.nanoTime()-started;
        var counter=counter(stage);counter.nanos.add(elapsed);counter.calls.increment();
    }
    public static void count(String name,long amount){if(ENABLED)counter(name).units.add(amount);}
    public static void addNanos(String stage,long nanos){if(ENABLED){var counter=counter(stage);counter.nanos.add(nanos);counter.calls.increment();}}
    private static Counter[] snapshot(){
        Counter[] current=counters;
        int required=current.length*3;
        if(samples.length<required){
            samples=Arrays.copyOf(samples,required);windowBefore=Arrays.copyOf(windowBefore,required);traceBefore=Arrays.copyOf(traceBefore,required);
        }
        for(var counter:current){
            int offset=counter.index*3;samples[offset]=counter.nanos.sum();samples[offset+1]=counter.calls.sum();samples[offset+2]=counter.units.sum();
        }
        return current;
    }
    public static void beginWindow(boolean rt,boolean streaming){
        if(!ENABLED)return;window=(streaming?"flight":"stationary")+(rt?"-rt":"-native");
        var current=snapshot();System.arraycopy(samples,0,windowBefore,0,current.length*3);
        if(TRACE){System.arraycopy(samples,0,traceBefore,0,current.length*3);traceRows.setLength(0);traceFrame=0;}
    }
    public static void endWindow(int frames){
        if(!ENABLED||window==null)return;var after=snapshot();String name=window;window=null;
        for (var listener : windowEndListeners) listener.run();
        var ordered=Arrays.copyOf(after,after.length);Arrays.sort(ordered,COUNTER_ORDER);
        var csv=new StringBuilder();
        for(var counter:ordered){
            int offset=counter.index*3;long ns=samples[offset]-windowBefore[offset],calls=samples[offset+1]-windowBefore[offset+1],units=samples[offset+2]-windowBefore[offset+2];
            if(ns==0&&calls==0&&units==0)continue;
            double totalMs=ns/1e6,perFrame=totalMs/Math.max(1,frames);
            String line=String.format(Locale.ROOT,"%s,%d,%s,%s,%d,%d,%d,%.6f,%.9f%n",name,frames,counter.stage,counter.thread,ns,calls,units,totalMs,perFrame);csv.append(line);
            MCVulkanRTClient.LOG.debug("Component timing sample: window={}, frames={}, stage={}, thread={}, totalMs={}, msPerFrame={}, calls={}, units={}",name,frames,counter.stage,counter.thread,totalMs,perFrame,calls,units);
        }
        String output=System.getProperty("mcvulkanrt.componentTimingFile");if(output!=null)try{
            Path path=Path.of(output);if(path.getParent()!=null)Files.createDirectories(path.getParent());
            if(!Files.exists(path))Files.writeString(path,"window,frames,stage,thread,nanos,calls,units,total_ms,ms_per_frame\n",StandardCharsets.UTF_8);
            Files.writeString(path,csv,StandardCharsets.UTF_8,StandardOpenOption.APPEND);
        }catch(java.io.IOException failure){throw new IllegalStateException("Cannot write component timing",failure);}
        flushTrace();
    }
}

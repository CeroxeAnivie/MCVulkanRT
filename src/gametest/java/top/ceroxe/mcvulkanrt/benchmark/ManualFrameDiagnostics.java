package top.ceroxe.mcvulkanrt.benchmark;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.locks.LockSupport;
import jdk.jfr.*;
import net.minecraft.client.Minecraft;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.mcvulkanrt.RenderStatus;

/** Opt-in manual diagnosis: bounded SPSC ring; no disk IO, snapshots or formatting in frame callback. */
public final class ManualFrameDiagnostics {
    private static final int CAPACITY=65536, MASK=CAPACITY-1;
    private static final long[] times=new long[CAPACITY], intervals=new long[CAPACITY];
    private static final float[] rtMs=new float[CAPACITY], yaw=new float[CAPACITY], pitch=new float[CAPACITY];
    private static final int[] sections=new int[CAPACITY], states=new int[CAPACITY];
    private static final byte[] context=new byte[CAPACITY];
    private static final String[] screens=new String[CAPACITY];
    private static final long originNs=System.nanoTime(), originMs=System.currentTimeMillis();
    private static final Path output=Path.of(System.getProperty("mcvulkanrt.manualDiagnosticsDirectory","manual-diagnostics"));
    private static volatile long published;
    private static volatile boolean closing;
    private static long previous;
    private static final SlowFrame event=new SlowFrame();
    private static final Thread writer;
    @Name("mcvulkanrt.ManualSlowFrame") @Label("Manual slow completed frame")
    @Category({"MCVulkanRT","Manual"}) @StackTrace(false) @Threshold("0 ns")
    public static final class SlowFrame extends Event {
        public long frame, wallEpochMs;
        public double intervalMs, rtMilliseconds;
        public int sections;
        public float yaw, pitch;
        public boolean focused, paused;
        public String screen, mode;
    }
    static {
        writer=new Thread(ManualFrameDiagnostics::write,"Manual diagnostic writer");
        writer.setDaemon(true); writer.setPriority(Thread.MIN_PRIORITY); writer.start();
        Runtime.getRuntime().addShutdownHook(new Thread(()->{
            closing=true; LockSupport.unpark(writer);
            try{writer.join(5000);}catch(InterruptedException ex){Thread.currentThread().interrupt();}
        },"Manual diagnostic close"));
        MCVulkanRTClient.LOG.info("MANUAL_DIAGNOSTICS_READY: boundedRing={}, fullFrameSnapshots=false, componentTiming=false, backgroundDiskIO=true, slowThresholdMs=16.667, severeThresholdMs=50, output={}",CAPACITY,output);
    }
    private ManualFrameDiagnostics(){}
    public static void frame(){
        long now=System.nanoTime();
        if(previous==0){previous=now;return;}
        long ns=now-previous;previous=now;
        long sequence=published;int index=(int)(sequence&MASK);
        var state=RenderStatus.current();
        times[index]=now;intervals[index]=ns;rtMs[index]=(float)state.milliseconds();
        sections[index]=state.sections();states[index]=state.mode().ordinal();
        var client=Minecraft.getInstance();
        boolean focused=client.getWindow().isFocused(),paused=client.isPaused(),screen=client.gui.screen()!=null;
        context[index]=(byte)((focused?1:0)|(paused?2:0)|(screen?4:0));screens[index]=null;
        if(ns>=16_666_667L){
            screens[index]=screen?client.gui.screen().getClass().getSimpleName():"game";
            yaw[index]=client.player==null?0:client.player.getYRot();
            pitch[index]=client.player==null?0:client.player.getXRot();
            if(event.isEnabled()){
                event.frame=sequence;event.wallEpochMs=originMs+(now-originNs)/1_000_000L;
                event.intervalMs=ns/1e6;event.rtMilliseconds=state.milliseconds();
                event.sections=state.sections();event.yaw=yaw[index];event.pitch=pitch[index];
                event.focused=focused;event.paused=paused;
                event.screen=screens[index];
                event.mode=state.mode().name();event.commit();
            }
        }else{yaw[index]=0;pitch[index]=0;}
        published=sequence+1;
    }
    private static void write(){
        long consumed=0,dropped=0,totalFrames=0,slow=0,severe=0;
        double totalNs=0,maxMs=0;
        try{
            Files.createDirectories(output);
            try(var csv=Files.newBufferedWriter(output.resolve("frames.csv"),StandardCharsets.UTF_8);
                var slowCsv=Files.newBufferedWriter(output.resolve("slow-frames.csv"),StandardCharsets.UTF_8)){
                String header="frame,epoch_ms,interval_ms,rt_ms,sections,mode,yaw,pitch,focused,paused,screen_open,screen\n";
                csv.write(header);slowCsv.write(header);csv.flush();slowCsv.flush();
                while(!closing||consumed<published){
                    long limit=published;
                    if(limit-consumed>CAPACITY){dropped+=limit-consumed-CAPACITY;consumed=limit-CAPACITY;}
                    long first=consumed;double batchTotal=0,batchMax=0;int batchSlow=0,batchSevere=0;
                    while(consumed<limit){
                        int i=(int)(consumed&MASK);long ns=intervals[i];double ms=ns/1e6;
                        String row=consumed+","+(originMs+(times[i]-originNs)/1_000_000L)+","+ms+","+rtMs[i]+","+sections[i]+","+RenderStatus.Mode.values()[states[i]].name()+","+yaw[i]+","+pitch[i]+","+((context[i]&1)!=0)+","+((context[i]&2)!=0)+","+((context[i]&4)!=0)+","+(screens[i]==null?"":screens[i])+"\n";
                        csv.write(row);if(ns>=16_666_667L){slowCsv.write(row);batchSlow++;}
                        if(ns>=50_000_000L)batchSevere++;
                        batchTotal+=ns;batchMax=Math.max(batchMax,ms);consumed++;
                    }
                    csv.flush();slowCsv.flush();
                    long n=consumed-first;totalFrames+=n;totalNs+=batchTotal;slow+=batchSlow;severe+=batchSevere;maxMs=Math.max(maxMs,batchMax);
                    if(batchSevere>0)MCVulkanRTClient.LOG.info("MANUAL_STALL: frames={}..{}, maxMs={}, over16_7ms={}, over50ms={}, writerThread=true",first,consumed,batchMax,batchSlow,batchSevere);
                    String json="{\"frames\":"+totalFrames+",\"meanMs\":"+(totalFrames==0?0:totalNs/1e6/totalFrames)+",\"maxMs\":"+maxMs+",\"over16_7ms\":"+slow+",\"over50ms\":"+severe+",\"droppedRecords\":"+dropped+",\"closing\":"+closing+"}\n";
                    Files.writeString(output.resolve("summary.json"),json,StandardCharsets.UTF_8);
                    if(!closing)LockSupport.parkNanos(2_000_000_000L);
                }
            }
        }catch(Throwable failure){MCVulkanRTClient.LOG.error("MANUAL_DIAGNOSTICS_WRITE_FAILED",failure);}
    }
}

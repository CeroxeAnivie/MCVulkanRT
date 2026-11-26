package top.ceroxe.mcvulkanrt.benchmark;

import java.util.LinkedHashMap;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import static org.lwjgl.opengl.GL33.*;

/** Test-only nonblocking CPU/GPU stage timings. Never synchronizes the GPU. */
public final class LiquidPassTiming {
    public static final boolean ENABLED=Boolean.getBoolean("mcvulkanrt.liquidPassTiming");
    private static final LinkedHashMap<String,Timer> TIMERS=new LinkedHashMap<>();
    public static void begin(String name){if(ENABLED)TIMERS.computeIfAbsent(name,k->new Timer()).begin();}
    public static void end(String name){if(ENABLED)TIMERS.get(name).end();}
    public static void reset(){TIMERS.values().forEach(t->{t.cpuNs=t.gpuNs=t.cpuCount=t.gpuCount=t.cpuMax=t.gpuMax=0;});}
    public static void report(String label){TIMERS.forEach((k,t)->MCVulkanRTClient.LOG.info("LIQUID_PASS_TIMING: case={}, stage={}, cpuMs={}, gpuMs={}, cpuSamples={}, gpuSamples={}, cpuMax={}, gpuMax={}",label,k,t.cpuNs/1e6/Math.max(1,t.cpuCount),t.gpuNs/1e6/Math.max(1,t.gpuCount),t.cpuCount,t.gpuCount,t.cpuMax/1e6,t.gpuMax/1e6));}
    private static final class Timer {
        final int start=glGenQueries(),finish=glGenQueries();long cpuStart,cpuNs,gpuNs,cpuCount,gpuCount,cpuMax,gpuMax;int calls;boolean pending,active;
        void begin(){
            cpuStart=System.nanoTime();active=false;if(++calls%7!=0)return;
            if(pending){if(glGetQueryObjecti(finish,GL_QUERY_RESULT_AVAILABLE)==0)return;long ns=glGetQueryObjectui64(finish,GL_QUERY_RESULT)-glGetQueryObjectui64(start,GL_QUERY_RESULT);if(ns>=0&&ns<1_000_000_000L){gpuNs+=ns;gpuMax=Math.max(gpuMax,ns);gpuCount++;}pending=false;}
            glQueryCounter(start,GL_TIMESTAMP);active=true;
        }
        void end(){long cpu=System.nanoTime()-cpuStart;cpuNs+=cpu;cpuMax=Math.max(cpuMax,cpu);cpuCount++;if(active){glQueryCounter(finish,GL_TIMESTAMP);pending=true;active=false;}}
    }
}

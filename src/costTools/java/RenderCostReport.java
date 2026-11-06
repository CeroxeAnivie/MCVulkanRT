import jdk.jfr.consumer.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Streaming analysis: never materializes an entire recording or its stack traces as JSON. */
public final class RenderCostReport {
    private static final String[] CPU={"resourcePrepNanos","frameUniformNanos","dynamicScenePackNanos","dynamicSceneCommandsNanos",
        "preTraceBarriersNanos","traceCommandNanos","traceToTransferNanos","outputToTransferNanos","imageBlitNanos",
        "outputToGeneralNanos","traceToGeneralNanos","readbackCommandNanos","commandPoolAcquireNanos","commandRecordNanos",
        "queueLockWaitNanos","vkQueueSubmitNanos","commandWrapperAndSubmitNanos","bookkeepingNanos"};
    public static void main(String[] args) throws Exception {
        if(args.length!=1) throw new IllegalArgumentException("Usage: RenderCostReport <render-cost.jfr or containing folder>");
        Path input=Path.of(args[0]);if(Files.isDirectory(input)) input=input.resolve("render-cost.jfr");
        Path dir=input.toAbsolutePath().getParent();
        Map<String,Stats> cpu=new TreeMap<>(),gpu=new TreeMap<>(),workers=new TreeMap<>(),pauses=new TreeMap<>();
        Map<String,Long> leaf=new HashMap<>(),allocated=new HashMap<>(),reasons=new TreeMap<>();
        long sampleCount=0,lostEvents=0,dispatchDropped=0;
        try(var recording=new RecordingFile(input);
            var states=Files.newBufferedWriter(dir.resolve("state-timeline.csv"));
            var decisions=Files.newBufferedWriter(dir.resolve("reuse-decisions.csv"));
            var changes=Files.newBufferedWriter(dir.resolve("scene-changes.csv"));
            var exact=Files.newBufferedWriter(dir.resolve("gpu-dispatches.csv"))) {
            boolean stateHeader=false,decisionHeader=false,changeHeader=false;
            exact.write("completion_time,sequence,scene_revision,polls,trace_gpu_ns,post_trace_gpu_ns,total_gpu_ns\n");
            while(recording.hasMoreEvents()) {
                var e=recording.readEvent();String name=e.getEventType().getName();
                switch(name) {
                    case "top.ceroxe.rt.FrameDispatch" -> {
                        int outcome=e.getInt("outcome");
                        if(outcome==1) for(String field:CPU) add(cpu,field,e.getLong(field));
                        else if(outcome==2) {
                            long trace=e.getLong("traceGpuNanos"),post=e.getLong("postTraceGpuNanos"),total=e.getLong("totalGpuNanos");
                            if(total>0) {add(gpu,"RT trace",trace);add(gpu,"post trace (transfer/barriers)",post);add(gpu,"GPU total (inclusive)",total);}
                            exact.write(e.getStartTime()+","+e.getLong("frameStateSequence")+","+e.getLong("dynamicSceneRevision")+","+e.getLong("pollCount")+","+trace+","+post+","+total+"\n");
                        }
                        dispatchDropped=Math.max(dispatchDropped,e.getLong("droppedBefore"));
                    }
                    case "mcvulkanrt.CostState" -> {writeEvent(states,e,!stateHeader);stateHeader=true;add(workers,"diagnostic-state-collection",e.getDuration().toNanos());}
                    case "mcvulkanrt.SceneChange" -> {writeEvent(changes,e,!changeHeader);changeHeader=true;}
                    case "mcvulkanrt.ReuseDecision" -> {
                        writeEvent(decisions,e,!decisionHeader);decisionHeader=true;
                        String lane=e.getBoolean("hand")?"hand":"world";
                        if(e.getBoolean("reused")) reasons.merge(lane+": cached",1L,Long::sum);
                        else {
                            reasons.merge(lane+": fresh",1L,Long::sum);
                            int mask=e.getInt("reasonBits");
                            for(int i=0;i<REASONS.length;i++) if((mask&(1<<i))!=0) reasons.merge(lane+": "+REASONS[i],1L,Long::sum);
                        }
                    }
                    case "mcvulkanrt.MediumWorker" -> add(workers,"medium-meshing-worker",e.getDuration().toNanos());
                    case "jdk.GCPhasePause" -> add(pauses,"GC pause",e.getDuration().toNanos());
                    case "jdk.ThreadPark", "jdk.JavaMonitorEnter" -> {
                        var thread=e.getThread();String threadName=thread==null?"unknown":thread.getJavaName();
                        add(pauses,name+" / "+threadName,e.getDuration().toNanos());
                    }
                    case "jdk.ExecutionSample", "jdk.NativeMethodSample" -> {
                        var stack=e.getStackTrace();
                        if(stack!=null&&!stack.getFrames().isEmpty()) {
                            var method=stack.getFrames().getFirst().getMethod();var t=e.getThread("sampledThread");
                            String key=(t==null?"unknown":t.getJavaName())+" / "+method.getType().getName()+"."+method.getName();
                            if(leaf.size()<40_000||leaf.containsKey(key)) leaf.merge(key,1L,Long::sum);sampleCount++;
                        }
                    }
                    case "jdk.ObjectAllocationSample" -> {
                        String key=e.getClass("objectClass").getName();
                        if(allocated.size()<20_000||allocated.containsKey(key)) allocated.merge(key,e.getLong("weight"),Long::sum);
                    }
                    case "jdk.DataLoss" -> lostEvents+=e.getLong("amount");
                    default -> { }
                }
            }
        }
        var text=new StringBuilder("# 渲染诊断：实测排序\n\n");
        text.append("CPU、GPU、后台工作线程分别排序，禁止相加或将 GPU 等待当成 CPU 运算。API 的父阶段与子阶段可能重叠；MC 自身耗时的可加总表见 costs.md。分位数保留最近最多 8192 个样本，均值/最大值覆盖整个记录。\n\n");
        text.append("JFR 丢失字节：").append(lostEvents).append("；API 诊断事件丢失下界：").append(dispatchDropped).append("。\n\n");
        table(text,"历史 FrameDispatch GPU 事件（无事件时为空，不代表当前路线无 GPU 工作）",gpu);
        table(text,"API CPU 阶段（按均值排序，父子项不能加总）",cpu);
        table(text,"后台任务与诊断自身开销",workers);table(text,"GC / 阻塞（不同线程不能加总）",pauses);
        text.append("## 复用与重算原因（抽样帧；原因可能同时成立）\n\n|原因|次数|\n|---|---:|\n");
        reasons.entrySet().stream().sorted(Map.Entry.<String,Long>comparingByValue().reversed()).forEach(e->text.append('|').append(e.getKey()).append('|').append(e.getValue()).append("|\n"));
        text.append("\n## CPU 栈抽样热点（次数，不是精确耗时）\n\n|线程 / 叶函数|样本数|占比|\n|---|---:|---:|\n");
        final long allSamples=sampleCount;
        leaf.entrySet().stream().sorted(Map.Entry.<String,Long>comparingByValue().reversed()).limit(100).forEach(e->text.append(String.format(Locale.ROOT,"|%s|%d|%.3f%%|%n",e.getKey(),e.getValue(),e.getValue()*100.0/Math.max(1,allSamples))));
        text.append("\n## 分配抽样（加权估计，非存活内存）\n\n|类型|估计 MiB|\n|---|---:|\n");
        allocated.entrySet().stream().sorted(Map.Entry.<String,Long>comparingByValue().reversed()).limit(60).forEach(e->text.append(String.format(Locale.ROOT,"|%s|%.3f|%n",e.getKey(),e.getValue()/1048576.0)));
        text.append("\nstate-timeline.csv 记录场景与介质发布、三角形与内存、灯光数量、质量参数、窗口焦点和节流。reuse-decisions.csv 区分世界/手部重算；gpu-dispatches.csv 保留逐帧真实 GPU 耗时。渲染线程 CSV 和 GPU 记录请按序号/时间关联，不要假定异步完成顺序等于当前帧。\n\n");
        text.append("本报告仅汇总 JFR 中实际存在的事件。当前 RTXPT 原生光照的 GPU 时间见 rtxpt-native-gpu.csv，逐射线 workStatistics 是否启用须查同轮状态，不能从本报告的空表推断。逐射线计数不等于内部阶段精确时间；融合 dispatch 未暴露的源遍历、阴影或 BVH 子阶段仍标为未展开，不能据此声称找到全部内部根因。\n");
        Files.writeString(dir.resolve("render-cost-report.md"),text);System.out.println(dir.resolve("render-cost-report.md"));
    }
    private static final String[] REASONS={"forced fresh","transitioning light","camera/projection","scene revision","environment","fog","lightmap identity","shader-data identity","cache unavailable","reserved","block-light data","surface data","dynamic-light data","quality/medium data"};
    private static void add(Map<String,Stats> map,String name,long nanos) {map.computeIfAbsent(name,k->new Stats()).add(nanos);}
    private static void table(StringBuilder text,String heading,Map<String,Stats> values) {
        text.append("## ").append(heading).append("\n\n|阶段|平均 ms|P95 ms|P99 ms|最大 ms|样本|\n|---|---:|---:|---:|---:|---:|\n");
        values.entrySet().stream().sorted(Comparator.comparingDouble((Map.Entry<String,Stats> e)->e.getValue().mean()).reversed()).forEach(e->{var s=e.getValue();text.append(String.format(Locale.ROOT,"|%s|%.6f|%.6f|%.6f|%.6f|%d|%n",e.getKey(),s.mean()/1e6,s.quantile(.95)/1e6,s.quantile(.99)/1e6,s.max/1e6,s.count));});text.append('\n');
    }
    private static void writeEvent(Writer out,RecordedEvent e,boolean header) throws IOException {
        var fields=e.getFields().stream().filter(f->!f.getName().equals("stackTrace")&&!f.getName().equals("eventThread")).toList();
        if(header) {out.write("event_time");for(var f:fields) out.write(","+f.getName());out.write('\n');}
        out.write(e.getStartTime().toString());
        for(var f:fields) {Object v=e.getValue(f.getName());String s=String.valueOf(v).replace("\"","\"\"");out.write(",\""+s+"\"");}out.write('\n');
    }
    private static final class Stats {
        final long[] samples=new long[8192];long count,max;double total;
        void add(long nanos) {if(nanos<0) return;samples[(int)(count++%samples.length)]=nanos;total+=nanos;max=Math.max(max,nanos);}
        double mean() {return total/Math.max(1,count);}
        long quantile(double q) {int n=(int)Math.min(count,samples.length);if(n==0) return 0;long[] sorted=Arrays.copyOf(samples,n);Arrays.sort(sorted);return sorted[(int)Math.ceil(n*q)-1];}
    }
}

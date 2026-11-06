package top.ceroxe.mcvulkanrt.renderer;

import java.lang.management.ManagementFactory;
import java.util.Optional;
import java.util.concurrent.*;
import java.util.function.Supplier;
import top.ceroxe.rt.renderer.api.LightingFrameLease;

/** One API owner, bounded work queue, and synchronous lease acknowledgements on that owner. */
final class LightingOwner implements AutoCloseable {
    private final boolean asynchronous;
    private ThreadPoolExecutor executor;
    private volatile Thread owner;
    LightingOwner(boolean asynchronous){this.asynchronous=asynchronous;}
    static final class Work<T> extends FutureTask<T> {
        private static final java.lang.management.ThreadMXBean CPU=ManagementFactory.getThreadMXBean();
        final long queued;
        volatile long started,completed,cpu,thread;
        private long cpuBefore;
        Work(Callable<T> action,boolean measured){super(action);queued=measured?System.nanoTime():0;}
        @Override public void run(){
            if(queued==0){super.run();return;}
            cpuBefore=CPU.isCurrentThreadCpuTimeSupported()?CPU.getCurrentThreadCpuTime():-1;
            started=System.nanoTime();thread=Thread.currentThread().threadId();
            super.run();
        }
        private void finish(){if(queued!=0){completed=System.nanoTime();cpu=cpuBefore<0?-1:Math.max(0,CPU.getCurrentThreadCpuTime()-cpuBefore);}}
        @Override protected void set(T value){finish();super.set(value);}
        @Override protected void setException(Throwable failure){finish();super.setException(failure);}
    }
    <T> Work<T> submit(Callable<T> action,boolean measured){
        var work=new Work<>(action,measured);
        if(!asynchronous||Thread.currentThread()==owner)work.run();
        else executor().execute(work);
        return work;
    }
    private ThreadPoolExecutor executor(){
        if(executor==null){
            executor=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(4),task->{
                var thread=new Thread(task,"MCVulkanRT-lighting-owner");owner=thread;thread.setDaemon(true);return thread;
            },new ThreadPoolExecutor.AbortPolicy());
        }
        return executor;
    }
    static <T> T await(Work<T> work){
        try{return work.get();}
        catch(InterruptedException failure){Thread.currentThread().interrupt();throw new IllegalStateException("Interrupted while waiting for lighting owner",failure);}
        catch(ExecutionException failure){
            var cause=failure.getCause();
            if(cause instanceof RuntimeException runtime)throw runtime;
            if(cause instanceof Error error)throw error;
            throw new IllegalStateException("Lighting owner failed",cause);
        }
    }
    <T> T call(Callable<T> action){return await(submit(action,false));}
    void run(Runnable action){call(()->{action.run();return null;});}
    private record Packet(LightingFrameLease lease,LightingFrameLease.Frame frame) {}
    Optional<LightingFrameLease> acquire(Supplier<Optional<LightingFrameLease>> action){
        var packet=call(()->action.get().map(lease->new Packet(lease,lease.frame())));
        return packet.map(value->new ConsumerLease(value));
    }
    private final class ConsumerLease implements LightingFrameLease {
        private final Thread consumer=Thread.currentThread();
        private final Packet packet;
        ConsumerLease(Packet packet){this.packet=packet;}
        private void check(){if(Thread.currentThread()!=consumer)throw new IllegalStateException("Lighting consumer changed threads");}
        @Override public Frame frame(){check();return packet.frame();}
        @Override public void markImported(){check();run(packet.lease()::markImported);}
        @Override public void completionSignalEnqueued(){check();run(packet.lease()::completionSignalEnqueued);}
        @Override public void close(){check();run(packet.lease()::close);}
    }
    @Override public void close(){
        if(executor==null)return;
        executor.shutdown();
        try{if(!executor.awaitTermination(5,TimeUnit.SECONDS))throw new IllegalStateException("Lighting owner did not retire");}
        catch(InterruptedException failure){Thread.currentThread().interrupt();throw new IllegalStateException("Lighting owner retirement interrupted",failure);}
        executor=null;owner=null;
    }
}

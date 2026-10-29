package top.ceroxe.mcvulkanrt.renderer;

import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.Platform;
import org.lwjgl.system.windows.Kernel32;

/** Per-thread short waits, without changing Windows' process/system timer resolution. */
final class FrameWait implements AutoCloseable {
    private static final ThreadLocal<FrameWait> CURRENT = new ThreadLocal<>();
    private static final FrameWait FALLBACK = new FrameWait(0,0,0,0);
    private final long setTimer, waitForSingleObject, closeHandle;
    private long handle;

    private FrameWait(long handle, long setTimer, long waitForSingleObject, long closeHandle) {
        this.handle=handle;this.setTimer=setTimer;this.waitForSingleObject=waitForSingleObject;this.closeHandle=closeHandle;
    }

    static FrameWait open() {
        if (Platform.get()!=Platform.WINDOWS) return null;
        var library=Kernel32.getLibrary();
        long create=library.getFunctionAddress("CreateWaitableTimerExW");
        long set=library.getFunctionAddress("SetWaitableTimer");
        long wait=library.getFunctionAddress("WaitForSingleObject");
        long close=library.getFunctionAddress("CloseHandle");
        if(create==0||set==0||wait==0||close==0) return null;
        // Auto-reset, high-resolution timer; SYNCHRONIZE | TIMER_MODIFY_STATE.
        long handle=JNI.invokePPP(0L,0L,2,0x00100002,create);
        return handle==0 ? null : new FrameWait(handle,set,wait,close);
    }

    static void pause(long nanos) {
        var timer=CURRENT.get();
        if(timer==null) {
            timer=open();
            CURRENT.set(timer==null ? FALLBACK : timer);
        }
        if(timer==null||!timer.await(nanos)) java.util.concurrent.locks.LockSupport.parkNanos(nanos);
    }

    boolean await(long nanos) {
        if(handle==0) return false;
        try(var stack=MemoryStack.stackPush()) {
            // Negative 100ns units are relative. Round upward, and bound a frame-loop wait.
            var due=stack.longs(-Math.max(1L,(Math.clamp(nanos,1L,1_000_000L)+99L)/100L));
            if(JNI.invokePPPPI(handle,MemoryUtil.memAddress(due),0,0L,0L,0,setTimer)!=0
                    &&JNI.invokePI(handle,10,waitForSingleObject)==0) return true;
        }
        close();
        return false;
    }

    static void closeCurrentThread() {
        var timer=CURRENT.get();
        if(timer!=null) timer.close();
        CURRENT.remove();
    }

    @Override public void close() {
        if(handle!=0) {JNI.invokePI(handle,closeHandle);handle=0;}
    }
}

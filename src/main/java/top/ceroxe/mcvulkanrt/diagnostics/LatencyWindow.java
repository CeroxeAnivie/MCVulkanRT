package top.ceroxe.mcvulkanrt.diagnostics;

import java.util.Arrays;
import java.util.Locale;

/** Writer-thread-only quantiles with bounded storage and lifetime long-tail counters. */
final class LatencyWindow {
    private final long[] values;
    private long count,maximum,over50,over100,over1000;
    LatencyWindow(int capacity) { if(capacity<1) throw new IllegalArgumentException();values=new long[capacity]; }
    void add(long nanos) {
        values[(int)(count%values.length)]=nanos;count++;maximum=Math.max(maximum,nanos);
        if(nanos>50_000_000)over50++;if(nanos>100_000_000)over100++;if(nanos>1_000_000_000)over1000++;
    }
    long count(){return count;}
    long percentile(double fraction) {
        int size=(int)Math.min(count,values.length);if(size==0)return 0;
        long[] sorted=Arrays.copyOf(values,size);Arrays.sort(sorted);
        return sorted[Math.clamp((int)Math.ceil(size*fraction)-1,0,size-1)];
    }
    String markdown(String name) {
        return String.format(Locale.ROOT,"|%s|%d|%.4f|%.4f|%.4f|%.4f|%d|%d|%d|%n",name,count,
                percentile(.5)/1e6,percentile(.95)/1e6,percentile(.99)/1e6,maximum/1e6,over50,over100,over1000);
    }
}

package top.ceroxe.mcvulkanrt.diagnostics;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import top.ceroxe.rt.renderer.api.NativeLightingControl;
import top.ceroxe.rt.renderer.api.SparseLightingControl;

/** Optional sampled diagnostics, so the same MC sources can still run a 7.1.7 baseline. */
public final class SpatialLightingDiagnostics {
    public record Query(boolean available,long sequence,long revision,long queries,long indexedQueries,
            long emptyCells,long fullTreeFallbacks,long treelets,long globalTreelets) {}
    public record Index(long builds,long coverageChanges,long treelets,long cells,long links,
            long globalTreelets,long packedBytes,long hashProbeOverflows,long uploadedBytes) {}
    public record Snapshot(boolean querySupported,boolean indexSupported,Query query,Index index) {}
    private static final long[] ZERO=new long[9];
    private static final Snapshot EMPTY=new Snapshot(false,false,
            new Query(false,0,0,0,0,0,0,0,0),new Index(0,0,0,0,0,0,0,0,0));
    private static final Probe QUERY=Probe.find(NativeLightingControl.class,"lightingSpatialQueryStatistics",
            "available","sequence","sceneRevision","queries","indexedQueries","emptyCells","fullTreeFallbacks","treelets","globalTreelets");
    private static final Probe INDEX=Probe.find(SparseLightingControl.class,"sparseSpatialIndexStatistics",
            "builds","coverageChanges","treelets","cells","links","globalTreelets","packedBytes","hashProbeOverflows","uploadedBytes");
    private SpatialLightingDiagnostics() {}

    /** Called only by the existing bounded diagnostic poll, never by individual rays or lights. */
    public static Snapshot capture(NativeLightingControl lighting,SparseLightingControl sparse) {
        if(QUERY.method==null&&INDEX.method==null)return EMPTY;
        long[] q=QUERY.read(lighting),i=INDEX.read(sparse);
        return new Snapshot(QUERY.method!=null,INDEX.method!=null,
                new Query(q[0]!=0,q[1],q[2],q[3],q[4],q[5],q[6],q[7],q[8]),
                new Index(i[0],i[1],i[2],i[3],i[4],i[5],i[6],i[7],i[8]));
    }

    private record Probe(Method method,Method[] fields) {
        static Probe find(Class<?> type,String name,String... names) {
            Method method;
            try{method=type.getMethod(name);}catch(NoSuchMethodException absent){return new Probe(null,new Method[0]);}
            Method[] fields=new Method[names.length];
            try{for(int i=0;i<names.length;i++)fields[i]=method.getReturnType().getMethod(names[i]);}
            catch(NoSuchMethodException malformed){throw new IllegalStateException("Renderer spatial diagnostic contract changed: "+name,malformed);}
            return new Probe(method,fields);
        }
        long[] read(Object owner) {
            if(method==null)return ZERO;
            try {
                Object value=method.invoke(owner);long[] result=new long[fields.length];
                for(int i=0;i<fields.length;i++) {
                    Object field=fields[i].invoke(value);
                    result[i]=field instanceof Boolean flag?(flag?1:0):((Number)field).longValue();
                }
                return result;
            } catch(InvocationTargetException failure) {
                Throwable cause=failure.getCause();
                if(cause instanceof RuntimeException runtime)throw runtime;
                if(cause instanceof Error error)throw error;
                throw new IllegalStateException("Renderer spatial diagnostic query failed",cause);
            } catch(IllegalAccessException failure) {
                throw new IllegalStateException("Renderer spatial diagnostic query is inaccessible",failure);
            }
        }
    }
}

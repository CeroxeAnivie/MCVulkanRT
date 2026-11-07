package top.ceroxe.mcvulkanrt.bridge;

import java.util.HashMap;
import java.util.IdentityHashMap;

/** Current-frame submit provenance; poses and frame list order are never identities. */
public final class FeatureIdentity {
    private FeatureIdentity() {}
    private record Subject(Object owner,Object model,Object pass) {
        @Override public boolean equals(Object other) {
            return other instanceof Subject s && owner==s.owner && model==s.model && pass==s.pass;
        }
        @Override public int hashCode() {
            return (System.identityHashCode(owner)*31+System.identityHashCode(model))*31+System.identityHashCode(pass);
        }
    }
    private record Key(Subject subject,int passOrdinal,Object geometry,int partOrdinal) {
        @Override public boolean equals(Object other) {
            return other instanceof Key k && subject.equals(k.subject) && passOrdinal==k.passOrdinal
                    && geometry==k.geometry && partOrdinal==k.partOrdinal;
        }
        @Override public int hashCode() {
            return ((subject.hashCode()*31+passOrdinal)*31+System.identityHashCode(geometry))*31+partOrdinal;
        }
    }
    public static final class Scope {
        private final Subject subject;
        private final int ordinal;
        private final IdentityHashMap<Object,Integer> parts=new IdentityHashMap<>();
        private Scope(Subject subject,int ordinal) {this.subject=subject;this.ordinal=ordinal;}
    }
    private static final HashMap<Subject,Integer> passes=new HashMap<>();
    private static Scope current;
    public static void clear() {passes.clear();current=null;}
    /** Null ownership deliberately retains the exact final-vertex fallback path. */
    public static Scope begin(Object owner,Object model,Object pass) {
        Scope previous=current;
        if(owner==null) {current=null;return previous;}
        var subject=new Subject(owner,model,pass);
        int ordinal=passes.getOrDefault(subject,0);passes.put(subject,ordinal+1);
        current=new Scope(subject,ordinal);return previous;
    }
    public static void restore(Scope previous) {current=previous;}
    public static Object part(Object geometry) {
        if(current==null)return null;
        int ordinal=current.parts.getOrDefault(geometry,0);current.parts.put(geometry,ordinal+1);
        return new Key(current.subject,current.ordinal,geometry,ordinal);
    }
}

package top.ceroxe.mcvulkanrt.diagnostics;

import java.util.Objects;

/** Exact owner/acceleration-generation certificate. It does not retain native resource ownership. */
public final class FrameTlasLifetime {
    public static final boolean ENABLED = Boolean.getBoolean("mcvulkanrt.certifiedFrameTlasUpdates");
    private static final ThreadLocal<Certificate> RESOLVED = new ThreadLocal<>();
    private FrameTlasLifetime() {}
    public record Certificate(Object owner, Object token, long sceneRevision) {
        public Certificate {
            Objects.requireNonNull(owner,"owner"); Objects.requireNonNull(token,"token");
            if (sceneRevision < 0) throw new IllegalArgumentException("negative revision");
        }
    }
    public static final class Epoch {
        private Object token = new Object();
        public void invalidate() { token = new Object(); }
        public Certificate capture(Object owner,long revision) { return new Certificate(owner,token,revision); }
    }
    public static boolean sameLiveGeneration(Certificate source,Certificate resolved,long incomingRevision) {
        return source != null && resolved != null && resolved.sceneRevision() == incomingRevision
                && source.owner() == resolved.owner() && source.token() == resolved.token();
    }
    public static void publish(Certificate certificate) { RESOLVED.set(Objects.requireNonNull(certificate)); }
    public static Certificate peek() { return RESOLVED.get(); }
    public static Certificate take() { var value=RESOLVED.get(); RESOLVED.remove(); return value; }
    public static void clear() { RESOLVED.remove(); }
}

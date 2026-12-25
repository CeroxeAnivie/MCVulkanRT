import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarFile;

/** Verify and install the candidate's bundled DLLs before the external test host starts. */
class PrepareManualRuntime {
    public static void main(String[] args) throws Exception {
        var renderer = Files.createTempFile("mcvulkanrt-manual-renderer-", ".jar");
        try {
            try (var mod = new JarFile(args[0])) {
                var candidates = mod.stream().filter(entry -> entry.getName().matches(
                        "META-INF/jars/renderer-rtxpt-adapter-[^/]+\\.jar")).toList();
                if (candidates.size() != 1) throw new IllegalArgumentException("Expected one packaged renderer in " + args[0]);
                try (var input = mod.getInputStream(candidates.getFirst()); var output = Files.newOutputStream(renderer)) {
                    input.transferTo(output);
                }
            }
            try (var loader = new URLClassLoader(new java.net.URL[]{renderer.toUri().toURL()}, ClassLoader.getPlatformClassLoader())) {
                var runtime = loader.loadClass("top.ceroxe.rt.renderer.rtxpt.RtxptRuntime");
                var bin = (Path) runtime.getMethod("binDirectory", Path.class).invoke(null, Path.of(args[1]));
                // Only the ASCII bundle ID crosses the native process output stream.
                System.out.println(bin.getParent().getFileName());
            }
        } finally {
            Files.deleteIfExists(renderer);
        }
    }
}

package top.ceroxe.mcvulkanrt;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Options;
import static java.nio.file.StandardCopyOption.*;

/** Redirect only this menu's invocation of Options.save. Vanilla still owns every serialized field. */
public final class GraphicsSave {
    private static final ThreadLocal<File> OUTPUT = new ThreadLocal<>();
    private GraphicsSave() {}
    public static File destination(File original) {
        var output = OUTPUT.get();
        return output == null ? original : output;
    }

    static void commit(Options options, List<GraphicsOption<?>> vanilla, Map<RenderSettings,Integer> changes) throws IOException {
        Path file = options.getFile().toPath();
        Path tmp = Files.createTempFile(file.getParent(), "options-", ".tmp");
        Path backup = null;
        try {
            OUTPUT.set(tmp.toFile());
            try { options.save(); } finally { OUTPUT.remove(); }
            var fields = new HashMap<String,String>();
            try (var input = Files.newBufferedReader(tmp)) {
                for (String line; (line = input.readLine()) != null;) {
                    int separator = line.indexOf(':');
                    if (separator > 0) fields.put(line.substring(0, separator), line.substring(separator + 1));
                }
            }
            // PrintWriter swallows write errors. Require both the header and vanilla's last group.
            if (!fields.containsKey("version") || !("true".equals(fields.get("modelPart_hat")) || "false".equals(fields.get("modelPart_hat"))))
                throw new IOException("Incomplete Minecraft options output");
            for (var option : vanilla) option.verifySaved(fields);
            if (Files.exists(file) && !changes.isEmpty()) {
                backup = Files.createTempFile(file.getParent(), "options-before-graphics-", ".bak");
                Files.copy(file, backup, REPLACE_EXISTING);
            }
            Files.move(tmp, file, ATOMIC_MOVE, REPLACE_EXISTING);
            if (!changes.isEmpty()) try {
                RenderSettings.saveAll(changes);
            } catch (IOException | RuntimeException failure) {
                try {
                    if (backup == null) Files.deleteIfExists(file);
                    else Files.move(backup, file, ATOMIC_MOVE, REPLACE_EXISTING);
                } catch (IOException | RuntimeException rollback) {
                    failure.addSuppressed(new IOException("Could not restore Minecraft options from " + backup, rollback));
                    backup = null; // Leave recovery data for the player.
                }
                throw failure;
            }
        } finally {
            cleanup(tmp);
            if (backup != null) cleanup(backup);
        }
    }
    private static void cleanup(Path path) {
        try { Files.deleteIfExists(path); }
        catch (IOException failure) { MCVulkanRTClient.LOG.warn("Could not clean up graphics transaction: {}", path, failure); }
    }
}

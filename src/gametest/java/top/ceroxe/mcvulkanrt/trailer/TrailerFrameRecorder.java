package top.ceroxe.mcvulkanrt.trailer;

import com.mojang.blaze3d.opengl.GlTexture;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL45;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

/**
 * Lossless / near-lossless OpenGL framebuffer recorder for deterministic 60fps trailer master shots.
 *
 * <p>Three sink modes, in priority order:
 * <ol>
 *   <li><b>External FFmpeg sink (preferred, {@code sinkPort > 0})</b> — an FFmpeg process launched
 *       <em>outside</em> the game host listens on {@code tcp://127.0.0.1:sinkPort} and this recorder streams
 *       raw RGBA frames straight into it. The RTXPT native JVM host forbids child process creation
 *       ({@code CreateProcess error=367}), so FFmpeg can never be spawned from inside the game process.</li>
 *   <li><b>Spawned FFmpeg</b> — used only when no sink port is configured and process creation is allowed.</li>
 *   <li><b>Raw RGBA8 file</b> — last-resort fallback (very large: ~8.3 MB per 1080p frame).</li>
 * </ol>
 */
public final class TrailerFrameRecorder implements AutoCloseable {
    /** How long to wait for an externally launched FFmpeg sink to start listening. */
    private static final long SINK_CONNECT_TIMEOUT_NANOS = 300_000_000_000L;
    private static final long SINK_RETRY_INTERVAL_MILLIS = 250L;

    private final String shotId;
    private final Path outputPath;
    private final String format;
    private final int width;
    private final int height;
    private final int fps;
    private final ByteBuffer nativeBuffer;
    private final byte[] transferBytes;
    private final Process ffmpegProcess;
    private final OutputStream ffmpegStdin;
    private final FileChannel rawChannel;
    private final SocketChannel sinkChannel;
    private int capturedFrames;

    public TrailerFrameRecorder(Path shotsDir, String shotId, int width, int height, int fps, int sinkPort)
            throws IOException {
        Files.createDirectories(shotsDir);
        this.shotId = shotId;
        this.width = width;
        this.height = height;
        this.fps = fps;
        int byteCount = Math.multiplyExact(Math.multiplyExact(width, height), 4);
        this.nativeBuffer = MemoryUtil.memAlloc(byteCount);

        Path mp4 = shotsDir.resolve(shotId + ".mp4");
        Path raw = shotsDir.resolve(shotId + ".rgba");

        // Mode 1: externally launched FFmpeg listening on loopback TCP.
        if (sinkPort > 0) {
            this.transferBytes = null;
            this.ffmpegProcess = null;
            this.ffmpegStdin = null;
            this.rawChannel = null;
            this.sinkChannel = connectToExternalSink(shotId, sinkPort);
            this.outputPath = mp4;
            this.format = "mp4";
            MCVulkanRTClient.LOG.info(
                    "TRAILER_RECORDER_OPEN: shot={}, format=mp4 (external sink), extent={}x{}@{}fps, sink=127.0.0.1:{}, file={}",
                    shotId, width, height, fps, sinkPort, mp4);
            return;
        }

        // Mode 2: try to spawn FFmpeg directly (blocked inside the RTXPT native host).
        String ffmpegExe = resolveFfmpegExecutable();
        Process proc = null;
        if (ffmpegExe != null) {
            Path logFile = shotsDir.resolve(shotId + ".ffmpeg.log");
            List<String> cmd = List.of(
                    ffmpegExe, "-y",
                    "-f", "rawvideo",
                    "-pixel_format", "rgba",
                    "-video_size", width + "x" + height,
                    "-framerate", Integer.toString(fps),
                    "-i", "-",
                    "-vf", "vflip",
                    "-c:v", "libx264",
                    "-preset", "fast",
                    "-crf", "14",
                    "-pix_fmt", "yuv420p",
                    "-movflags", "+faststart",
                    mp4.toAbsolutePath().toString()
            );
            try {
                proc = new ProcessBuilder(cmd)
                        .redirectError(logFile.toFile())
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .start();
            } catch (IOException spawnFailure) {
                MCVulkanRTClient.LOG.warn(
                        "TRAILER_FFMPEG_SPAWN_BLOCKED: shot={}, exe={}, reason={} -> falling back to raw RGBA",
                        shotId, ffmpegExe, spawnFailure.getMessage());
                proc = null;
            }
        }

        if (proc != null) {
            this.ffmpegProcess = proc;
            this.ffmpegStdin = proc.getOutputStream();
            this.transferBytes = new byte[byteCount];
            this.rawChannel = null;
            this.sinkChannel = null;
            this.outputPath = mp4;
            this.format = "mp4";
            MCVulkanRTClient.LOG.info("TRAILER_RECORDER_OPEN: shot={}, format=mp4, extent={}x{}@{}fps, file={}",
                    shotId, width, height, fps, mp4);
        } else {
            // Mode 3: raw RGBA8 stream.
            this.ffmpegProcess = null;
            this.ffmpegStdin = null;
            this.transferBytes = null;
            this.sinkChannel = null;
            this.rawChannel = FileChannel.open(raw, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE);
            this.outputPath = raw;
            this.format = "rgba";
            MCVulkanRTClient.LOG.warn("TRAILER_RECORDER_OPEN: shot={}, format=rgba (raw fallback), extent={}x{}@{}fps, file={}",
                    shotId, width, height, fps, raw);
        }
    }

    /**
     * Connects to an externally launched FFmpeg sink, retrying until it starts listening.
     * The sink is started by the capture driver after it reads {@code trailer-plan.json}, so the
     * socket may not be open yet when the first shot begins recording.
     */
    private static SocketChannel connectToExternalSink(String shotId, int port) throws IOException {
        long deadlineNanos = System.nanoTime() + SINK_CONNECT_TIMEOUT_NANOS;
        IOException lastFailure = null;
        while (System.nanoTime() < deadlineNanos) {
            try {
                return SocketChannel.open(new InetSocketAddress("127.0.0.1", port));
            } catch (IOException notYetListening) {
                lastFailure = notYetListening;
                try {
                    Thread.sleep(SINK_RETRY_INTERVAL_MILLIS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted while waiting for FFmpeg sink on port " + port, interrupted);
                }
            }
        }
        throw new IOException("Timed out waiting for external FFmpeg sink for shot " + shotId
                + " on 127.0.0.1:" + port, lastFailure);
    }

    public int capturedFrames() { return capturedFrames; }
    public Path outputPath() { return outputPath; }
    public String format() { return format; }
    public String shotId() { return shotId; }

    /** Capture one full-resolution RGBA8 frame from the given OpenGL color texture on the render thread. */
    public void captureFrame(GlTexture texture) throws IOException {
        int prevPbo = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int prevAlign = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT);
        int prevRowLen = GL11.glGetInteger(GL11.GL_PACK_ROW_LENGTH);
        int prevSkipRows = GL11.glGetInteger(GL11.GL_PACK_SKIP_ROWS);
        int prevSkipPixels = GL11.glGetInteger(GL11.GL_PACK_SKIP_PIXELS);
        int prevImgH = GL11.glGetInteger(GL12.GL_PACK_IMAGE_HEIGHT);
        int prevSkipImg = GL11.glGetInteger(GL12.GL_PACK_SKIP_IMAGES);
        int prevSwap = GL11.glGetInteger(GL11.GL_PACK_SWAP_BYTES);
        try {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0);
            GL11.glPixelStorei(GL12.GL_PACK_IMAGE_HEIGHT, 0);
            GL11.glPixelStorei(GL12.GL_PACK_SKIP_IMAGES, 0);
            GL11.glPixelStorei(GL11.GL_PACK_SWAP_BYTES, 0);

            nativeBuffer.clear();
            GL45.glGetTextureSubImage(texture.glId(), 0, 0, 0, 0, width, height, 1,
                    GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, nativeBuffer);
            int glError = GL11.glGetError();
            if (glError != GL11.GL_NO_ERROR) {
                throw new IOException("GL error during trailer frame readback: 0x" + Integer.toHexString(glError));
            }
        } finally {
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, prevAlign);
            GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, prevRowLen);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, prevSkipRows);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, prevSkipPixels);
            GL11.glPixelStorei(GL12.GL_PACK_IMAGE_HEIGHT, prevImgH);
            GL11.glPixelStorei(GL12.GL_PACK_SKIP_IMAGES, prevSkipImg);
            GL11.glPixelStorei(GL11.GL_PACK_SWAP_BYTES, prevSwap);
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, prevPbo);
        }

        nativeBuffer.rewind();
        if (sinkChannel != null) {
            // Zero-copy straight into the external FFmpeg socket.
            while (nativeBuffer.hasRemaining()) {
                sinkChannel.write(nativeBuffer);
            }
        } else if (ffmpegStdin != null) {
            nativeBuffer.get(transferBytes);
            ffmpegStdin.write(transferBytes);
        } else if (rawChannel != null) {
            while (nativeBuffer.hasRemaining()) {
                rawChannel.write(nativeBuffer);
            }
        }
        capturedFrames++;
    }

    @Override
    public void close() throws IOException {
        try {
            if (sinkChannel != null) {
                // Closing the socket signals EOF so FFmpeg can finalize the MP4.
                sinkChannel.close();
            }
            if (ffmpegStdin != null) {
                ffmpegStdin.flush();
                ffmpegStdin.close();
            }
            if (ffmpegProcess != null) {
                try {
                    int exit = ffmpegProcess.waitFor();
                    if (exit != 0) {
                        MCVulkanRTClient.LOG.warn("TRAILER_FFMPEG_NONZERO: shot={}, exit={}", shotId, exit);
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    ffmpegProcess.destroyForcibly();
                }
            }
            if (rawChannel != null) {
                rawChannel.close();
            }
        } finally {
            MemoryUtil.memFree(nativeBuffer);
        }
        MCVulkanRTClient.LOG.info("TRAILER_RECORDER_CLOSE: shot={}, frames={}, format={}, file={}",
                shotId, capturedFrames, format, outputPath);
    }

    private static String resolveFfmpegExecutable() {
        String configured = System.getProperty("mcvulkanrt.trailerFfmpeg");
        if (configured != null && !configured.isBlank() && Files.isRegularFile(Path.of(configured))) {
            return configured;
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String dir : pathEnv.split(java.io.File.pathSeparator)) {
                Path candidate = Path.of(dir, "ffmpeg.exe");
                if (Files.isRegularFile(candidate)) return candidate.toString();
                Path unixCandidate = Path.of(dir, "ffmpeg");
                if (Files.isRegularFile(unixCandidate)) return unixCandidate.toString();
            }
        }
        return null;
    }
}

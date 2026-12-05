package top.ceroxe.mcvulkanrt.trailer;

import com.mojang.blaze3d.opengl.GlTexture;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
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
 * Pipes directly to FFmpeg (CRF 14 H.264) when available to avoid multi-gigabyte raw RGBA files,
 * falling back cleanly to raw RGBA8 streams when FFmpeg is absent.
 */
public final class TrailerFrameRecorder implements AutoCloseable {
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
    private int capturedFrames;

    public TrailerFrameRecorder(Path shotsDir, String shotId, int width, int height, int fps) throws IOException {
        Files.createDirectories(shotsDir);
        this.shotId = shotId;
        this.width = width;
        this.height = height;
        this.fps = fps;
        int byteCount = Math.multiplyExact(Math.multiplyExact(width, height), 4);
        this.nativeBuffer = MemoryUtil.memAlloc(byteCount);

        String ffmpegExe = resolveFfmpegExecutable();
        if (ffmpegExe != null) {
            Path mp4 = shotsDir.resolve(shotId + ".mp4");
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
            Process proc = new ProcessBuilder(cmd)
                    .redirectError(logFile.toFile())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
            this.ffmpegProcess = proc;
            this.ffmpegStdin = proc.getOutputStream();
            this.transferBytes = new byte[byteCount];
            this.rawChannel = null;
            this.outputPath = mp4;
            this.format = "mp4";
            MCVulkanRTClient.LOG.info("TRAILER_RECORDER_OPEN: shot={}, format=mp4, extent={}x{}@{}fps, file={}",
                    shotId, width, height, fps, mp4);
        } else {
            Path raw = shotsDir.resolve(shotId + ".rgba");
            this.ffmpegProcess = null;
            this.ffmpegStdin = null;
            this.transferBytes = null;
            this.rawChannel = FileChannel.open(raw, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            this.outputPath = raw;
            this.format = "rgba";
            MCVulkanRTClient.LOG.info("TRAILER_RECORDER_OPEN: shot={}, format=rgba (no ffmpeg found), extent={}x{}@{}fps, file={}",
                    shotId, width, height, fps, raw);
        }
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
        if (ffmpegStdin != null) {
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
        MCVulkanRTClient.LOG.info("TRAILER_RECORDER_CLOSE: shot={}, frames={}, file={}", shotId, capturedFrames, outputPath);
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

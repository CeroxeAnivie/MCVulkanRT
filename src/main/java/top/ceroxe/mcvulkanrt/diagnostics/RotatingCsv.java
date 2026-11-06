package top.ceroxe.mcvulkanrt.diagnostics;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

/** Writer-thread-only bounded UTF-8 CSV segments. Every retained segment includes its header. */
final class RotatingCsv implements AutoCloseable {
    private final Path path;
    private final long limit;
    private final int segments;
    private BufferedWriter writer;
    private String header;
    private long bytes, headerBytes;
    RotatingCsv(Path path,long limit,int segments) throws IOException {
        if(limit<1 || segments<1) throw new IllegalArgumentException("Invalid CSV retention budget");
        this.path=path;this.limit=limit;this.segments=segments;
        writer=Files.newBufferedWriter(path,StandardCharsets.UTF_8);
    }
    void write(String text) throws IOException {
        long size=text.getBytes(StandardCharsets.UTF_8).length;
        if(header==null) {header=text;headerBytes=size;}
        else if(bytes>headerBytes && bytes+size>limit) rotate();
        writer.write(text);bytes+=size;
    }
    private Path segment(int index) {return index==0?path:path.resolveSibling(path.getFileName()+"."+index);}
    private void rotate() throws IOException {
        writer.close();
        Files.deleteIfExists(segment(segments-1));
        for(int i=segments-2;i>=0;i--) if(Files.exists(segment(i)))
            Files.move(segment(i),segment(i+1),StandardCopyOption.REPLACE_EXISTING);
        writer=Files.newBufferedWriter(path,StandardCharsets.UTF_8);
        writer.write(header);bytes=headerBytes;
    }
    void flush() throws IOException {writer.flush();}
    @Override public void close() throws IOException {writer.close();}
}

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
    private final char[] characters=new char[1024];
    RotatingCsv(Path path,long limit,int segments) throws IOException {
        if(limit<1 || segments<1) throw new IllegalArgumentException("Invalid CSV retention budget");
        this.path=path;this.limit=limit;this.segments=segments;
        writer=Files.newBufferedWriter(path,StandardCharsets.UTF_8);
    }
    void write(String text) throws IOException {
        write((CharSequence)text);
    }
    void write(CharSequence text) throws IOException {
        long size=utf8Length(text);
        if(header==null) {header=text.toString();headerBytes=size;}
        else if(bytes>headerBytes && bytes+size>limit) rotate();
        if(text instanceof String string)writer.write(string);
        else for(int offset=0;offset<text.length();offset+=characters.length) {
            int count=Math.min(characters.length,text.length()-offset);
            if(text instanceof StringBuilder builder)builder.getChars(offset,offset+count,characters,0);
            else for(int i=0;i<count;i++)characters[i]=text.charAt(offset+i);
            writer.write(characters,0,count);
        }
        bytes+=size;
    }
    /** Match the previous String.getBytes UTF-8 size without allocating its byte array. */
    static long utf8Length(CharSequence text) {
        long size=0;
        for(int i=0;i<text.length();i++) {
            char c=text.charAt(i);
            if(c<=0x7f)size++;
            else if(c<=0x7ff)size+=2;
            else if(Character.isHighSurrogate(c)&&i+1<text.length()&&Character.isLowSurrogate(text.charAt(i+1))) {size+=4;i++;}
            else if(Character.isSurrogate(c))size++;
            else size+=3;
        }
        return size;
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

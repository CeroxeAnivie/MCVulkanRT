package top.ceroxe.mcvulkanrt.diagnostics;

import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

final class RotatingCsvTest {
    @TempDir Path directory;
    @Test void reusableRowsPreserveUtf8AcrossTheScratchBufferBoundary() throws Exception {
        Path path=directory.resolve("reused.csv");
        var row=new StringBuilder("x".repeat(1023)).append("🔥彩光\n");
        String first=row.toString();
        try(var out=new RotatingCsv(path,10000,1)) {
            out.write("value\n");out.write(row);
            row.setLength(0);row.append("next,灯\n");out.write(row);
        }
        assertEquals("value\n"+first+"next,灯\n",Files.readString(path));
    }
    @Test void countsExactUtf8BytesWithoutAnEncodedCopy() {
        for(String value:new String[]{"ascii","彩色光源","🔥","\ud800","\udc00","a\ud800b🔥灯"})
            assertEquals(value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length,RotatingCsv.utf8Length(value));
    }
    @Test void retainsBoundedUtf8SegmentsWithHeadersAndNewestRows() throws Exception {
        Path path=directory.resolve("frames.csv");
        try(var out=new RotatingCsv(path,64,3)) {
            out.write("frame,label\n");
            for(int i=0;i<100;i++) out.write(i+",彩色光源\n");
        }
        try(var files=Files.list(directory)) {
            var retained=files.toList();assertEquals(3,retained.size());
            for(var file:retained) {
                assertTrue(Files.size(file)<=64);
                var text=Files.readString(file);assertTrue(text.startsWith("frame,label\n"));
                assertFalse(text.contains("�"));
            }
        }
        assertTrue(Files.readString(path).contains("99,彩色光源\n"));
        assertFalse(Files.readString(path.resolveSibling("frames.csv.2")).contains("0,彩色光源\n"));
    }
}

package top.ceroxe.mcvulkanrt.diagnostics;

import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

final class RotatingCsvTest {
    @TempDir Path directory;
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

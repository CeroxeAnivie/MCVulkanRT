package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.VertexFormat;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FeatureVerticesTest {
    @Test void semanticOffsetsKeepOverlayNormalColorAndLightSeparateAndOwnTheCopy() {
        var format=VertexFormat.builder(0).addAttribute("Color",GpuFormat.RGBA8_UNORM)
                .addAttribute("Normal",GpuFormat.RGBA8_SNORM).addAttribute("UV1",GpuFormat.RG16_SINT)
                .addAttribute("Position",GpuFormat.RGB32_FLOAT).addAttribute("UV0",GpuFormat.RG32_FLOAT)
                .addAttribute("UV2",GpuFormat.RG16_SINT).build();
        var data=ByteBuffer.allocate(format.getVertexSize()*4).order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<4;i++) {
            int b=i*format.getVertexSize();
            data.putInt(b,0x7f332211).putInt(b+4,0x00007f00).putInt(b+8,-1);
            data.putFloat(b+12,i+.25f).putFloat(b+16,i+.5f).putFloat(b+20,-i);
            data.putFloat(b+24,.2f).putFloat(b+28,.8f).putShort(b+32,(short)120).putShort(b+34,(short)240);
        }
        var copy=FeatureVertices.decode(data,format,PrimitiveTopology.QUADS,4,2,3,4);
        data.putFloat(12,1000);
        assertEquals(2.25,copy.positions()[0]); assertEquals(3.5,copy.positions()[1]); assertEquals(4,copy.positions()[2]);
        assertEquals(.2f,copy.uv()[0]); assertEquals(.5f,copy.light()[0]); assertEquals(1,copy.light()[1]);
        assertArrayEquals(new float[]{0,1,0},java.util.Arrays.copyOf(copy.normals(),3));
        assertEquals(0x7f332211,copy.colors()[0]); assertArrayEquals(new int[]{0,1,2,2,3,0},copy.indices());
    }
    @Test void rejectsInvalidGeometryBeforeUploadingIt() {
        var format=VertexFormat.builder(0).addAttribute("Position",GpuFormat.RGB32_FLOAT).build();
        var data=ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN); data.putFloat(0,Float.NaN);
        assertThrows(IllegalArgumentException.class,()->FeatureVertices.decode(data,format,PrimitiveTopology.TRIANGLES,3,0,0,0));
        assertThrows(IllegalArgumentException.class,()->FeatureVertices.decode(data,format,PrimitiveTopology.QUADS,3,0,0,0));
    }
}

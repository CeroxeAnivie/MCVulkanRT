package top.ceroxe.mcvulkanrt;

final class ReadbackPack implements AutoCloseable {
    private final int[] names={0x0D05,0x0D02,0x0D03,0x0D04,0x806C,0x806B};
    private final int[] saved=new int[names.length];
    ReadbackPack(){for(int i=0;i<names.length;i++){saved[i]=org.lwjgl.opengl.GL11.glGetInteger(names[i]);org.lwjgl.opengl.GL11.glPixelStorei(names[i],i==0?1:0);}}
    @Override public void close(){for(int i=0;i<names.length;i++)org.lwjgl.opengl.GL11.glPixelStorei(names[i],saved[i]);}
}

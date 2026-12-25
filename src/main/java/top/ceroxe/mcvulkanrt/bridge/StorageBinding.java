package top.ceroxe.mcvulkanrt.bridge;

import static org.lwjgl.opengl.GL45C.*;

/** Owns one SSBO and preserves the caller's indexed binding, including ranges. */
final class StorageBinding implements AutoCloseable {
    private final int slot;
    private int buffer,old;
    private long start,size;

    StorageBinding(int slot){this.slot=slot;}
    int id(){if(buffer==0)buffer=glCreateBuffers();return buffer;}
    boolean allocate(long bytes){
        if(bytes<=0)return false;
        int replacement=glCreateBuffers();
        if(replacement==0)return false;
        try{
            glNamedBufferData(replacement,bytes,GL_DYNAMIC_DRAW);
            if(glGetNamedBufferParameteri64(replacement,GL_BUFFER_SIZE)!=bytes)return false;
            int previous=buffer;buffer=replacement;replacement=0;
            if(previous!=0)glDeleteBuffers(previous);
            return true;
        }finally{if(replacement!=0)glDeleteBuffers(replacement);}
    }
    void bind(){
        if(buffer==0)return;
        old=glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING,slot);
        if(old!=0){
            start=glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START,slot);
            size=glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE,slot);
        }
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER,slot,buffer);
    }
    void restore(){
        if(buffer==0)return;
        if(old==0||size==0)glBindBufferBase(GL_SHADER_STORAGE_BUFFER,slot,old);
        else glBindBufferRange(GL_SHADER_STORAGE_BUFFER,slot,old,start,size);
    }
    @Override public void close(){if(buffer!=0)glDeleteBuffers(buffer);buffer=0;}
}

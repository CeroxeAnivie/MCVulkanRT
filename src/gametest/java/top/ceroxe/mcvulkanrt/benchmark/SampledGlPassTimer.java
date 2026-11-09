package top.ceroxe.mcvulkanrt.benchmark;

import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import static org.lwjgl.opengl.GL33.*;

/** Test-only asynchronous GPU sampling, once every sixteen draws. */
public final class SampledGlPassTimer {
        private final String stage;
        private final int begin=glGenQueries(),end=glGenQueries();
        private int frame;
        private boolean pending,active;
        public SampledGlPassTimer(String stage){this.stage=stage;}
        public void begin(){
            active=false;
            if((++frame&15)!=0)return;
            if(pending){
                if(glGetQueryObjecti(end,GL_QUERY_RESULT_AVAILABLE)==0)return;
                long elapsed=glGetQueryObjectui64(end,GL_QUERY_RESULT)-glGetQueryObjectui64(begin,GL_QUERY_RESULT);
                if(elapsed>=0&&elapsed<2_000_000_000L)ComponentTiming.addNanos(stage,elapsed);
                pending=false;
            }
            glQueryCounter(begin,GL_TIMESTAMP);active=true;
        }
        public void end(){if(active){glQueryCounter(end,GL_TIMESTAMP);pending=true;active=false;}}
        public void close(){glDeleteQueries(begin);glDeleteQueries(end);}
    }

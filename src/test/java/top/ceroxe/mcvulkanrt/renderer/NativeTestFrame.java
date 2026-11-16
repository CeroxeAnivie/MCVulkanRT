package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;
import top.ceroxe.rt.renderer.api.*;

/** Fixture inputs stay in the test adapter; the public API receives only supported values. */
record NativeTestFrame(RenderFrameRequest request,List<ResourceData> data){
    NativeTestFrame{data=List.copyOf(data);}
    static Builder builder(long sequence,int width,int height,CameraState camera){
        return new Builder(RenderFrameRequest.builder(sequence,width,height,camera));
    }
    static final class Builder{
        private final RenderFrameRequest.Builder request;
        private List<ResourceData> data=List.of();
        Builder(RenderFrameRequest.Builder request){this.request=request;}
        Builder minimumSceneRevision(long value){request.minimumSceneRevision(value);return this;}
        Builder primitiveBatch(FramePrimitiveBatch value){request.primitiveBatch(value);return this;}
        Builder lightingInputs(List<ResourceData> value){data=value;return this;}
        NativeTestFrame build(){return new NativeTestFrame(request.build(),data);}
    }
}

package top.ceroxe.rt.renderer.rtxpt;

import java.nio.LongBuffer;
import java.util.List;
import java.util.Set;
import top.ceroxe.rt.renderer.api.*;
import static top.ceroxe.rt.renderer.rtxpt.RtxptNativeLightingMatrixNativeSelfTest.*;

/** Isolated correctness audit of authored vertex tint in native one-bounce GI. */
public final class VertexTintAudit {
    private static MeshAsset bounce(int color) {
        return plane(2,2,4,1,0,0,false).toBuilder()
            .vertexColorsRgba8(new int[]{color,color,color,color}).build();
    }
    public static void main(String[] args)throws Exception {
        java.nio.file.Files.createDirectories(OUT);
        double[] red,green;
        try(var renderer=new RtxptRenderer(RtxptLightTreeNativeSelfTest.config(4),true)) {
            renderer.nativeLightingPlan(plan(Set.of(NativeLightingPlan.Signal.INDIRECT_DIFFUSE),2,SUN_OFF,true));
            renderer.apply(SceneTransaction.builder(1).resetScene()
                .upsert(material(1,128,128,128)).upsert(material(2,255,255,255))
                .upsert(plane(1,1,2,0,0,0,false)).upsert(bounce(rgba(255,0,0)))
                .upsert(SceneInstance.builder(1,1).build()).upsert(SceneInstance.builder(2,2).build()).build(),
                List.of(source(1,0,0,.5,8,false)),LongBuffer.allocate(0));
            publication(renderer,1,new NativeLightingPublication.Instance(2,4,1,0,1,1,0,0));
            renderer.submit(frame(0,1));red=capture(renderer,"vertex-red-bounce",1);
            packet(renderer,0,1,FrameClock.of(0,0));
            renderer.apply(SceneTransaction.builder(2).upsert(bounce(rgba(0,255,0))).build());
            renderer.submit(frame(1,2));green=capture(renderer,"vertex-green-bounce",1);
            packet(renderer,1,2,FrameClock.of(0,0));
        }
        System.out.printf(java.util.Locale.ROOT,"VERTEX_TINT_ACTUAL red=[%.9f,%.9f,%.9f] green=[%.9f,%.9f,%.9f]%n",
            red[CENTER],red[CENTER+1],red[CENTER+2],green[CENTER],green[CENTER+1],green[CENTER+2]);
        near(red[CENTER],giOracle(128/255.0),.003,"Red vertex tint retains red GI");
        near(red[CENTER+1],0,1e-6,"Red vertex tint removes green GI");
        near(red[CENTER+2],0,1e-6,"Red vertex tint removes blue GI");
        near(green[CENTER],0,1e-6,"Green vertex tint removes red GI");
        near(green[CENTER+1],giOracle(128/255.0),.003,"Green vertex tint retains green GI");
        near(green[CENTER+2],0,1e-6,"Green vertex tint removes blue GI");
        System.out.println("VERTEX_TINT_AUDIT PASS");
    }
}

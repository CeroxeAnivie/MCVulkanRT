package top.ceroxe.mcvulkanrt.renderer;
import top.ceroxe.mcvulkanrt.bridge.FeatureVertices;
import top.ceroxe.rt.renderer.api.AffineTransform;
final class FeatureBounds {
    private FeatureBounds(){}
    static double[] local(FeatureVertices vertices){
        double[] box={Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY};
        for(int i=0;i<vertices.positions().length;i+=3)for(int a=0;a<3;a++){double v=vertices.positions()[i+a];box[a]=Math.min(box[a],v);box[a+3]=Math.max(box[a+3],v);}return box;
    }
    static double[] transform(double[] local,AffineTransform transform){
        double[] out={Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY};
        for(int c=0;c<8;c++){double x=local[(c&1)==0?0:3],y=local[(c&2)==0?1:4],z=local[(c&4)==0?2:5];
            for(int a=0;a<3;a++){double v=transform.element(a*4)*x+transform.element(a*4+1)*y+transform.element(a*4+2)*z+transform.element(a*4+3);out[a]=Math.min(out[a],v);out[a+3]=Math.max(out[a+3],v);}}
        return out;
    }
}

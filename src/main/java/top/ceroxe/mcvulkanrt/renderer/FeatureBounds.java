package top.ceroxe.mcvulkanrt.renderer;
import top.ceroxe.mcvulkanrt.bridge.FeatureVertices;
import top.ceroxe.rt.renderer.api.AffineTransform;
final class FeatureBounds {
    private FeatureBounds(){}
    static double[] local(FeatureVertices vertices){
        double[] box={Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY};
        float[] positions=vertices.positions();
        for(int i=0;i<positions.length;i+=3){
            double x=positions[i],y=positions[i+1],z=positions[i+2];
            box[0]=Math.min(box[0],x);box[1]=Math.min(box[1],y);box[2]=Math.min(box[2],z);
            box[3]=Math.max(box[3],x);box[4]=Math.max(box[4],y);box[5]=Math.max(box[5],z);
        }
        return box;
    }
    static double[] transform(double[] local,AffineTransform transform){
        double[] out=new double[6];
        transform(local,transform,out);
        return out;
    }
    static void transform(double[] local,AffineTransform transform,double[] out){
        // Each affine row is monotonic per axis; the signs select its two extreme corners.
        for(int a=0;a<3;a++){
            double x=transform.element(a*4),y=transform.element(a*4+1),z=transform.element(a*4+2),t=transform.element(a*4+3);
            out[a]=x*local[x<0?3:0]+y*local[y<0?4:1]+z*local[z<0?5:2]+t;
            out[a+3]=x*local[x<0?0:3]+y*local[y<0?1:4]+z*local[z<0?2:5]+t;
        }
    }
}

package top.ceroxe.mcvulkanrt.bridge;

/** One exposed, level pool per section. Anchor the light on an actual top face, even for a crescent. */
final class EmittingPool {
    private static final int MIN_FACES=8;
    private final int[] faces=new int[256];
    private int count,sumX,sumZ;
    int area,x,y,z;

    void reset(){area=count=sumX=sumZ=0;}
    void add(int x,int z){faces[count++]=z*16+x;sumX+=x;sumZ+=z;}
    void finishLayer(int height){
        if(count>=MIN_FACES && count>area){
            int best=0,bestDistance=Integer.MAX_VALUE;
            for(int i=0;i<count;i++){
                int dx=(faces[i]%16)*count-sumX,dz=(faces[i]/16)*count-sumZ;
                int distance=dx*dx+dz*dz;
                if(distance<bestDistance){bestDistance=distance;best=faces[i];}
            }
            area=count;x=best%16;y=height;z=best/16;
        }
        count=sumX=sumZ=0;
    }
}

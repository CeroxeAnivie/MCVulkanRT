package top.ceroxe.mcvulkanrt.bridge;

import java.util.Arrays;

/** Low-frequency incident light, separate from visibility of the direct light source. */
final class DiffuseTransport {
    // 8 sections on each side: enough for the visible receiver, its interpolation
    // taps and 8 four-block transport steps even at a camera-section boundary.
    static final int X=68, Y=68, Z=68, CELLS=X*Y*Z;
    private static final int[] STRIDE={1,-1,X,-X,X*Y,-X*Y};
    static final class Brick {
        final int[] seed=new int[64];
        final short[] port=new short[6*64];
        final byte[] sky=new byte[64];
    }
    static final Brick AIR=new Brick();
    static {Arrays.fill(AIR.port,(short)-1);}

    // A face bit identifies the same one-block opening on both sides of a probe boundary.
    static void open(Brick b,int cell,int x,int y,int z){
        int i=6*cell;
        if(x==3)b.port[i]|=(short)(1<<(y+4*z)); if(x==0)b.port[i+1]|=(short)(1<<(y+4*z));
        if(y==3)b.port[i+2]|=(short)(1<<(x+4*z)); if(y==0)b.port[i+3]|=(short)(1<<(x+4*z));
        if(z==3)b.port[i+4]|=(short)(1<<(x+4*y)); if(z==0)b.port[i+5]|=(short)(1<<(x+4*y));
    }

    static int[] solve(Brick[] bricks){
        int[] a=new int[CELLS], b=new int[CELLS], sky=new int[CELLS];
        byte[] links=new byte[CELLS*6];
        for(int z=0;z<Z;z++)for(int y=0;y<Y;y++)for(int x=0;x<X;x++){
            int i=x+X*(y+Y*z), k=(x&3)+4*(y&3)+16*(z&3);
            Brick c=bricks[(x>>2)+(X/4)*((y>>2)+(Y/4)*(z>>2))]; if(c==null)continue;
            a[i]=c.seed[k];sky[i]=Byte.toUnsignedInt(c.sky[k]);
            for(int d=0;d<6;d+=2){
                int u=x+(d==0?1:0),v=y+(d==2?1:0),w=z+(d==4?1:0);
                if(u>=X || v>=Y || w>=Z)continue;
                Brick n=bricks[(u>>2)+(X/4)*((v>>2)+(Y/4)*(w>>2))];if(n==null)continue;
                int nk=(u&3)+4*(v&3)+16*(w&3);
                int aperture=Integer.bitCount(0xffff&c.port[k*6+d]&n.port[nk*6+d+1]);
                if(aperture!=0)links[6*i+d]=links[6*(i+STRIDE[d])+d+1]=(byte)(109+5*aperture);
            }
        }
        // A bounded, monotone solve: additional paths never multiply the energy of one lamp.
        for(int step=0;step<8;step++){
            boolean change=false;
            for(int i=0;i<CELLS;i++){
                int old=a[i],r=old>>16,g=(old>>8)&255,bl=old&255;
                for(int d=0;d<6;d++){
                    int t=links[6*i+d]&255;if(t==0)continue;int n=a[i+STRIDE[d]];
                    r=Math.max(r,((n>>16)*t)>>8);g=Math.max(g,(((n>>8)&255)*t)>>8);bl=Math.max(bl,((n&255)*t)>>8);
                }
                b[i]=(r<<16)|(g<<8)|bl;change|=b[i]!=old;
            }
            int[] swap=a;a=b;b=swap;if(!change)break;
        }
        for(int i=0;i<CELLS;i++){int rgb=a[i];a[i]=(sky[i]<<24)|((rgb&255)<<16)|(rgb&0xff00)|(rgb>>16);}
        return a;
    }
    private DiffuseTransport(){}
}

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
        // Sparse per-face transmission, only allocated for bricks with filters.
        int[][] filters;
        void filter(int cell,int x,int y,int z,int transmission){
            if(filters==null)filters=new int[port.length][];
            int i=6*cell;
            if(x==0||x==3)filterBit(i+(x==0?1:0),y+4*z,transmission);
            if(y==0||y==3)filterBit(i+(y==0?3:2),x+4*z,transmission);
            if(z==0||z==3)filterBit(i+(z==0?5:4),x+4*y,transmission);
        }
        private void filterBit(int face,int bit,int transmission){
            if(filters[face]==null){filters[face]=new int[16];Arrays.fill(filters[face],0xffffff);}
            filters[face][bit]=transmission;
        }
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

    // The filtered seed is scattering, not a second clear opening. Average
    // only matching ports; a neighbouring clear hole must remain uncoloured.
    private static int transfer(int[] a,int[] b,int mask,int t){
        int count=Integer.bitCount(mask),r=0,g=0,bl=0;
        while(mask!=0){
            int bit=Integer.numberOfTrailingZeros(mask);mask&=mask-1;
            int x=a==null?0xffffff:a[bit],y=b==null?0xffffff:b[bit];
            r+=(x>>16)*(y>>16);g+=((x>>8)&255)*((y>>8)&255);bl+=(x&255)*(y&255);
        }
        int scale=count*255*255;
        return (r*t/scale<<16)|(g*t/scale<<8)|bl*t/scale;
    }

    static int[] solve(Brick[] bricks){
        int[] a=new int[CELLS], b=new int[CELLS], sky=new int[CELLS];
        byte[] links=new byte[CELLS*6];
        int[] tinted=null;int used=0;
        for(int z=0;z<Z;z++)for(int y=0;y<Y;y++)for(int x=0;x<X;x++){
            int i=x+X*(y+Y*z), k=(x&3)+4*(y&3)+16*(z&3);
            Brick c=bricks[(x>>2)+(X/4)*((y>>2)+(Y/4)*(z>>2))]; if(c==null)continue;
            a[i]=c.seed[k];sky[i]=Byte.toUnsignedInt(c.sky[k]);
            for(int d=0;d<6;d+=2){
                int u=x+(d==0?1:0),v=y+(d==2?1:0),w=z+(d==4?1:0);
                if(u>=X || v>=Y || w>=Z)continue;
                Brick n=bricks[(u>>2)+(X/4)*((v>>2)+(Y/4)*(w>>2))];if(n==null)continue;
                int nk=(u&3)+4*(v&3)+16*(w&3);
                int mask=0xffff&c.port[k*6+d]&n.port[nk*6+d+1];
                if(mask==0)continue;
                int t=109+5*Integer.bitCount(mask),j=i+STRIDE[d];
                int[] left=c.filters==null?null:c.filters[k*6+d],right=n.filters==null?null:n.filters[nk*6+d+1];
                if(left==null&&right==null)links[6*i+d]=links[6*j+d+1]=(byte)t;
                else {
                    if(tinted==null)tinted=new int[96];
                    if(used==tinted.length)tinted=Arrays.copyOf(tinted,used*2);
                    tinted[used++]=i;tinted[used++]=j;tinted[used++]=transfer(left,right,mask,t);
                }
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
            for(int p=0;p<used;p+=3){
                int i=tinted[p],j=tinted[p+1],t=tinted[p+2];
                b[i]=through(b[i],a[j],t);b[j]=through(b[j],a[i],t);
                change|=b[i]!=a[i]||b[j]!=a[j];
            }
            int[] swap=a;a=b;b=swap;if(!change)break;
        }
        for(int i=0;i<CELLS;i++){int rgb=a[i];a[i]=(sky[i]<<24)|((rgb&255)<<16)|(rgb&0xff00)|(rgb>>16);}
        return a;
    }
    private static int through(int dst,int src,int t){
        int r=Math.max(dst>>16,((src>>16)*(t>>16))>>8);
        int g=Math.max((dst>>8)&255,(((src>>8)&255)*((t>>8)&255))>>8);
        int b=Math.max(dst&255,((src&255)*(t&255))>>8);
        return (r<<16)|(g<<8)|b;
    }
    private DiffuseTransport(){}
}

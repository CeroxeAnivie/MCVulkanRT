package top.ceroxe.mcvulkanrt.bridge;

/** Ordered candidates for closed sprite UV bounds; includes both sides of cell edges. */
final class SpriteUvIndex {
    private final int width,height,columns,rows;
    private final int[][] cells;

    SpriteUvIndex(int width,int height,float[] bounds) {
        if(width<=0||height<=0||bounds.length%4!=0) throw new IllegalArgumentException("Invalid atlas bounds");
        this.width=width;this.height=height;columns=(width+15)/16;rows=(height+15)/16;
        cells=new int[Math.multiplyExact(columns,rows)][];
        int[] counts=new int[cells.length];
        for(int p=0;p<bounds.length;p+=4) {
            int x0=x(bounds[p]),y0=y(bounds[p+1]),x1=x(bounds[p+2]),y1=y(bounds[p+3]);
            for(int cy=y0;cy<=y1;cy++) for(int cx=x0;cx<=x1;cx++) counts[cy*columns+cx]++;
        }
        for(int i=0;i<cells.length;i++) cells[i]=new int[counts[i]];
        java.util.Arrays.fill(counts,0);
        // Input order is the old full-scan priority, including overlapping inclusive edges.
        for(int p=0;p<bounds.length;p+=4) {
            int x0=x(bounds[p]),y0=y(bounds[p+1]),x1=x(bounds[p+2]),y1=y(bounds[p+3]);
            for(int cy=y0;cy<=y1;cy++) for(int cx=x0;cx<=x1;cx++) {
                int cell=cy*columns+cx;cells[cell][counts[cell]++]=p/4;
            }
        }
    }

    int[] candidates(float u,float v) { return cells[y(v)*columns+x(u)]; }
    private int x(float u) { return Math.clamp((int)(u*width)/16,0,columns-1); }
    private int y(float v) { return Math.clamp((int)(v*height)/16,0,rows-1); }
}

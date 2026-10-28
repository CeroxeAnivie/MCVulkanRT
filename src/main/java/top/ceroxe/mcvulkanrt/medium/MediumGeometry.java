package top.ceroxe.mcvulkanrt.medium;

import java.util.*;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import top.ceroxe.rt.renderer.api.MeshAsset;

/** A labelled partition of space, not overlapping volume instances or per-ray containment stacks. */
public final class MediumGeometry {
    public record Box(double x0,double y0,double z0,double x1,double y1,double z1,int medium) {
        public Box {
            if(medium<1 || !(x0>=0&&y0>=0&&z0>=0&&x1<=1&&y1<=1&&z1<=1&&x0<x1&&y0<y1&&z0<z1))
                throw new IllegalArgumentException("Invalid medium cell box");
        }
        double low(int axis) {return axis==0?x0:axis==1?y0:z0;}
        double high(int axis) {return axis==0?x1:axis==1?y1:z1;}
        boolean contains(double x,double y,double z) {return x>=x0&&x<x1&&y>=y0&&y<y1&&z>=z0&&z<z1;}
    }
    public record LiquidSurface(int medium,float nw,float ne,float sw,float se) {
        public LiquidSurface {
            if(medium<1||!Float.isFinite(nw)||!Float.isFinite(ne)||!Float.isFinite(sw)||!Float.isFinite(se)
                    ||Math.min(Math.min(nw,ne),Math.min(sw,se))<=0||Math.max(Math.max(nw,ne),Math.max(sw,se))>1)
                throw new IllegalArgumentException("Invalid liquid surface");
        }
        public double height(double x,double z) {
            return x<=z?nw+((double)se-sw)*x+((double)sw-nw)*z:nw+((double)ne-nw)*x+((double)se-ne)*z;
        }
    }
    public record Cell(List<Box> boxes,LiquidSurface liquid) {
        public Cell(List<Box> boxes) {this(boxes,null);}
        public static final Cell AIR=new Cell(List.of());
        public Cell {boxes=List.copyOf(boxes);}
        public int at(double x,double y,double z) {for(var box:boxes) if(box.contains(x,y,z)
                &&(liquid==null||box.medium!=liquid.medium||y<liquid.height(x,z))) return box.medium;return 0;}
    }
    @FunctionalInterface public interface Field {Cell cell(int x,int y,int z);}
    private record Plane(int axis,int sign,double position,int inside,int outside) {}
    private record Rect(double u0,double v0,double u1,double v1) {}
    public record Geometry(float[] positions,float[] labels,int[] indices) {
        public int triangles() {return indices.length/3;}
        public MeshAsset asset(long id,long material) {
            long[] materials=new long[triangles()];Arrays.fill(materials,material);
            return MeshAsset.builder(id,positions,indices,materials).textureCoordinates(labels).build();
        }
    }
    private MediumGeometry() {}
    /** Samples a one-cell halo. Equal-media internal faces disappear; unlike-media faces occur exactly once. */
    public static Geometry build(Field field,int sx,int sy,int sz) {
        var planes=new LinkedHashMap<Plane,ArrayList<Rect>>();
        var complex=new ArrayList<int[]>();
        for(int y=0;y<16;y++) for(int z=0;z<16;z++) for(int x=0;x<16;x++) {
            var cell=field.cell(sx+x,sy+y,sz+z);if(cell.boxes.isEmpty()) continue;
            if(ClippedMediumGeometry.required(field,sx+x,sy+y,sz+z)) {complex.add(new int[]{x,y,z});continue;}
            int[] p={x,y,z};
            for(var box:cell.boxes) for(int axis=0;axis<3;axis++) for(int sign=-1;sign<=1;sign+=2) {
                int u=(axis+1)%3,v=(axis+2)%3;
                double position=p[axis]+(sign<0?box.low(axis):box.high(axis));
                double[] probe={x+.5,y+.5,z+.5};probe[axis]=position+sign*1e-7;
                int[] other={(int)Math.floor(probe[0]),(int)Math.floor(probe[1]),(int)Math.floor(probe[2])};
                var neighbour=field.cell(sx+other[0],sy+other[1],sz+other[2]);
                double u0=p[u]+box.low(u),u1=p[u]+box.high(u),v0=p[v]+box.low(v),v1=p[v]+box.high(v);
                boolean hidden=false;
                for(var adjacent:neighbour.boxes) {
                    double normal=probe[axis]-other[axis];
                    if(normal>=adjacent.low(axis)&&normal<adjacent.high(axis)
                            &&other[u]+adjacent.low(u)<=u0&&other[u]+adjacent.high(u)>=u1
                            &&other[v]+adjacent.low(v)<=v0&&other[v]+adjacent.high(v)>=v1
                            &&(adjacent.medium==box.medium||box.medium>adjacent.medium)) {hidden=true;break;}
                }
                if(hidden) continue;
                var us=new TreeSet<Double>();var vs=new TreeSet<Double>();us.add(u0);us.add(u1);vs.add(v0);vs.add(v1);
                for(var adjacent:neighbour.boxes) {
                    double normal=probe[axis]-other[axis];
                    if(normal<adjacent.low(axis)||normal>=adjacent.high(axis)) continue;
                    for(double edge:new double[]{other[u]+adjacent.low(u),other[u]+adjacent.high(u)}) if(edge>u0&&edge<u1) us.add(edge);
                    for(double edge:new double[]{other[v]+adjacent.low(v),other[v]+adjacent.high(v)}) if(edge>v0&&edge<v1) vs.add(edge);
                }
                var ua=us.toArray(Double[]::new);var va=vs.toArray(Double[]::new);
                for(int a=0;a<ua.length-1;a++) for(int b=0;b<va.length-1;b++) {
                    probe[u]=(ua[a]+ua[a+1])*.5;probe[v]=(va[b]+va[b+1])*.5;
                    int outside=neighbour.at(probe[0]-other[0],probe[1]-other[1],probe[2]-other[2]);
                    if(outside==box.medium || outside!=0&&box.medium>outside) continue;
                    var plane=new Plane(axis,sign,position,box.medium,outside);
                    planes.computeIfAbsent(plane,key->new ArrayList<>()).add(new Rect(ua[a],va[b],ua[a+1],va[b+1]));
                }
            }
        }
        var positions=new FloatArrayList();var labels=new FloatArrayList();var indices=new IntArrayList();
        planes.forEach((plane,rects)->{
            // Merge strips in both directions. No loss of sub-block shape precision.
            for(int pass=0;pass<2;pass++) {
                final boolean vertical=pass==1;
                rects.sort(Comparator.comparingDouble((Rect r)->vertical?r.u0:r.v0).thenComparingDouble(r->vertical?r.u1:r.v1)
                        .thenComparingDouble(r->vertical?r.v0:r.u0));
                for(int i=1;i<rects.size();) {
                    Rect a=rects.get(i-1),b=rects.get(i);
                    boolean merge=vertical?a.u0==b.u0&&a.u1==b.u1&&a.v1==b.v0:a.v0==b.v0&&a.v1==b.v1&&a.u1==b.u0;
                    if(merge) {rects.set(i-1,new Rect(a.u0,a.v0,vertical?a.u1:b.u1,vertical?b.v1:a.v1));rects.remove(i);} else i++;
                }
            }
            for(var rect:rects) {
                int start=positions.size()/3,u=(plane.axis+1)%3,v=(plane.axis+2)%3;
                double[][] corners={{rect.u0,rect.v0},{rect.u1,rect.v0},{rect.u1,rect.v1},{rect.u0,rect.v1}};
                for(var corner:corners) {
                    float[] p=new float[3];p[plane.axis]=(float)plane.position;p[u]=(float)corner[0];p[v]=(float)corner[1];
                    positions.addElements(positions.size(),p);labels.add(plane.inside);labels.add(plane.outside);
                }
                int[] face=plane.sign>0?new int[]{0,1,2,2,3,0}:new int[]{0,2,1,2,0,3};
                for(int index:face) indices.add(start+index);
            }
        });
        for(var cell:complex) ClippedMediumGeometry.append(field,sx,sy,sz,cell[0],cell[1],cell[2],positions,labels,indices);
        return new Geometry(positions.toFloatArray(),labels.toFloatArray(),indices.toIntArray());
    }
}

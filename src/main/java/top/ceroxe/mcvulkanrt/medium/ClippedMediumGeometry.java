package top.ceroxe.mcvulkanrt.medium;

import java.util.*;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;

/** Exact planar clipping for sloping fluid roofs and waterlogged voids; flat interiors keep the greedy path. */
final class ClippedMediumGeometry {
    private static final double EPS=1e-8;
    private record Point(double x,double y,double z) {
        Point plus(Point p) {return new Point(x+p.x,y+p.y,z+p.z);}
        Point minus(Point p) {return new Point(x-p.x,y-p.y,z-p.z);}
        Point times(double t) {return new Point(x*t,y*t,z*t);}
        double dot(Point p) {return x*p.x+y*p.y+z*p.z;}
        Point cross(Point p) {return new Point(y*p.z-z*p.y,z*p.x-x*p.z,x*p.y-y*p.x);}
        Point unit() {return times(1/Math.sqrt(dot(this)));}
    }
    private record Plane(Point n,double d) {
        double value(Point p) {return n.dot(p)-d;}
        Plane opposite() {return new Plane(n.times(-1),-d);}
        Plane translated(Point p) {return new Plane(n,d+n.dot(p));}
    }
    private ClippedMediumGeometry() {}
    static boolean required(MediumGeometry.Field field,int x,int y,int z) {
        if(field.cell(x,y,z).liquid()!=null) return true;
        for(int a=-1;a<=1;a+=2) if(field.cell(x+a,y,z).liquid()!=null||field.cell(x,y+a,z).liquid()!=null||field.cell(x,y,z+a).liquid()!=null) return true;
        return false;
    }
    private static Plane roof(MediumGeometry.LiquidSurface liquid,int half) {
        double dx=half==0?(double)liquid.se()-liquid.sw():(double)liquid.ne()-liquid.nw();
        double dz=half==0?(double)liquid.sw()-liquid.nw():(double)liquid.se()-liquid.ne();
        return new Plane(new Point(-dx,1,-dz),liquid.nw());
    }
    private static List<Plane> boxPlanes(MediumGeometry.Box b) {
        return List.of(new Plane(new Point(-1,0,0),-b.x0()),new Plane(new Point(1,0,0),b.x1()),
                new Plane(new Point(0,-1,0),-b.y0()),new Plane(new Point(0,1,0),b.y1()),
                new Plane(new Point(0,0,-1),-b.z0()),new Plane(new Point(0,0,1),b.z1()));
    }
    private static List<List<Point>> boxFaces(MediumGeometry.Box b) {
        var result=new ArrayList<List<Point>>();double[] lo={b.x0(),b.y0(),b.z0()},hi={b.x1(),b.y1(),b.z1()};
        for(int axis=0;axis<3;axis++) for(int sign=-1;sign<=1;sign+=2) {
            int u=(axis+1)%3,v=(axis+2)%3;var face=new ArrayList<Point>();
            double[][] uv={{lo[u],lo[v]},{hi[u],lo[v]},{hi[u],hi[v]},{lo[u],hi[v]}};
            for(var corner:uv) {double[] p=new double[3];p[axis]=sign<0?lo[axis]:hi[axis];p[u]=corner[0];p[v]=corner[1];face.add(new Point(p[0],p[1],p[2]));}
            if(sign<0) Collections.reverse(face);result.add(face);
        }
        return result;
    }
    private static List<Point> clip(List<Point> polygon,Plane plane,List<Point> cuts) {
        var result=new ArrayList<Point>();if(polygon.isEmpty()) return result;
        Point previous=polygon.getLast();double a=plane.value(previous);
        for(var next:polygon) {
            double b=plane.value(next);
            if((a>EPS&&b< -EPS)||(a< -EPS&&b>EPS)) {
                Point intersection=previous.plus(next.minus(previous).times(a/(a-b)));result.add(intersection);
                if(cuts!=null) cuts.add(intersection);
            }
            if(b<=EPS) {result.add(next);if(cuts!=null&&Math.abs(b)<=EPS) cuts.add(next);}
            previous=next;a=b;
        }
        return result;
    }
    private static Point centre(List<Point> points) {Point result=new Point(0,0,0);for(var point:points) result=result.plus(point);return result.times(1.0/points.size());}
    private static List<List<Point>> clipSolid(List<List<Point>> faces,Plane plane) {
        if(faces.stream().flatMap(Collection::stream).noneMatch(p->plane.value(p)>EPS)) return faces;
        var result=new ArrayList<List<Point>>();var cuts=new ArrayList<Point>();
        for(var face:faces) {var clipped=clip(face,plane,cuts);if(clipped.size()>=3) result.add(clipped);}
        var unique=new ArrayList<Point>();
        for(var p:cuts) if(unique.stream().noneMatch(q->p.minus(q).dot(p.minus(q))<1e-14)) unique.add(p);
        if(unique.size()>=3) {
            Point centre=centre(unique),n=plane.n.unit(),u=(Math.abs(n.y)<.9?new Point(0,1,0):new Point(1,0,0)).cross(n).unit(),v=n.cross(u);
            unique.sort(Comparator.comparingDouble(p->Math.atan2(p.minus(centre).dot(v),p.minus(centre).dot(u))));result.add(unique);
        }
        return result;
    }
    private static int at(MediumGeometry.Field field,int sx,int sy,int sz,Point p) {
        int x=(int)Math.floor(p.x),y=(int)Math.floor(p.y),z=(int)Math.floor(p.z);
        return field.cell(sx+x,sy+y,sz+z).at(p.x-x,p.y-y,p.z-z);
    }
    private static void cutters(Set<Plane> result,MediumGeometry.Cell cell,Point offset) {
        for(var box:cell.boxes()) for(var plane:boxPlanes(box)) result.add(plane.translated(offset));
    }
    private static void roofCutters(Set<Plane> result,MediumGeometry.Cell cell,Point offset,List<Point> face) {
        if(cell.liquid()!=null) {
            double low=Double.POSITIVE_INFINITY,high=Double.NEGATIVE_INFINITY;
            for(var p:face) {double d=(p.x-offset.x)-(p.z-offset.z);low=Math.min(low,d);high=Math.max(high,d);}
            // Each triangular roof exists only on its side of the NW-SE diagonal.
            if(low< EPS) result.add(roof(cell.liquid(),0).translated(offset));
            if(high> -EPS) result.add(roof(cell.liquid(),1).translated(offset));
            if(low< -EPS&&high>EPS) result.add(new Plane(new Point(1,0,-1),0).translated(offset));
        }
    }
    private static boolean onPlane(List<Point> face,int axis,double coordinate) {
        for(var p:face) if(Math.abs((axis==0?p.x:axis==1?p.y:p.z)-coordinate)>EPS) return false;
        return true;
    }
    private static Set<Plane> faceCutters(MediumGeometry.Field field,int sx,int sy,int sz,int x,int y,int z,
            List<Point> face,Set<Plane> own,MediumGeometry.Cell cell,boolean liquid) {
        // A face lies inside its owning unit cell. A different cell can touch its relative
        // interior only when the entire face lies on their common axis-aligned boundary.
        // Diagonal cells touch at most an edge/point and must not extend their roofs through it.
        Set<Plane> result=own;
        if(!liquid&&cell.liquid()!=null) {result=new LinkedHashSet<>(own);roofCutters(result,cell,new Point(x,y,z),face);}
        for(int axis=0;axis<3;axis++) for(int sign=-1;sign<=1;sign+=2) {
            int coordinate=axis==0?x:axis==1?y:z;
            if(!onPlane(face,axis,coordinate+(sign>0?1:0))) continue;
            int nx=x+(axis==0?sign:0),ny=y+(axis==1?sign:0),nz=z+(axis==2?sign:0);
            var neighbour=field.cell(sx+nx,sy+ny,sz+nz);
            if(neighbour.boxes().isEmpty()) return result;
            if(result==own) result=new LinkedHashSet<>(own);
            Point offset=new Point(nx,ny,nz);cutters(result,neighbour,offset);roofCutters(result,neighbour,offset,face);return result;
        }
        return result;
    }
    static void append(MediumGeometry.Field field,int sx,int sy,int sz,int x,int y,int z,
            FloatArrayList positions,FloatArrayList labels,IntArrayList indices) {
        var cell=field.cell(sx+x,sy+y,sz+z);Point offset=new Point(x,y,z);
        var ownCutters=new LinkedHashSet<Plane>();cutters(ownCutters,cell,offset);
        for(var box:cell.boxes()) {
            boolean liquid=cell.liquid()!=null&&box.medium()==cell.liquid().medium();
            for(int half=0;half<(liquid?2:1);half++) {
                var faces=boxFaces(box);
                if(liquid) {
                    faces=clipSolid(faces,new Plane(new Point(half==0?1:-1,0,half==0?-1:1),0));
                    faces=clipSolid(faces,roof(cell.liquid(),half));
                }
                for(var face:faces) {
                    var translated=face.stream().map(p->p.plus(offset)).toList();
                    var pieces=new ArrayList<List<Point>>();pieces.add(translated);
                    for(var cutter:faceCutters(field,sx,sy,sz,x,y,z,translated,ownCutters,cell,liquid)) {
                        ArrayList<List<Point>> split=null;
                        for(int index=0;index<pieces.size();index++) {
                            var piece=pieces.get(index);
                            double min=Double.POSITIVE_INFINITY,max=Double.NEGATIVE_INFINITY;
                            for(var p:piece) {double d=cutter.value(p);min=Math.min(min,d);max=Math.max(max,d);}
                            if(min< -EPS&&max>EPS) {
                                if(split==null) {split=new ArrayList<>(pieces.size()+1);split.addAll(pieces.subList(0,index));}
                                split.add(clip(piece,cutter,null));split.add(clip(piece,cutter.opposite(),null));
                            } else if(split!=null) split.add(piece);
                        }
                        if(split!=null) pieces=split;
                    }
                    for(var piece:pieces) {
                        if(piece.size()<3) continue;
                        Point normal=null;
                        for(int i=1;i+1<piece.size();i++) {
                            Point cross=piece.get(i).minus(piece.getFirst()).cross(piece.get(i+1).minus(piece.getFirst()));
                            if(cross.dot(cross)>1e-16) {normal=cross.unit();break;}
                        }
                        if(normal==null) continue;
                        Point midpoint=centre(piece);
                        int inside=at(field,sx,sy,sz,midpoint.minus(normal.times(2e-6))),outside=at(field,sx,sy,sz,midpoint.plus(normal.times(2e-6)));
                        if(inside!=box.medium()||inside==outside||outside!=0&&inside>outside) continue;
                        int start=positions.size()/3;
                        for(var point:piece) {positions.add((float)point.x);positions.add((float)point.y);positions.add((float)point.z);labels.add(inside);labels.add(outside);}
                        for(int i=1;i+1<piece.size();i++) {
                            Point first=rounded(piece.getFirst()),a=rounded(piece.get(i)),b=rounded(piece.get(i+1));
                            Point area=a.minus(first).cross(b.minus(first));
                            if(area.dot(area)>1e-16) {indices.add(start);indices.add(start+i);indices.add(start+i+1);}
                        }
                    }
                }
            }
        }
    }
    private static Point rounded(Point p) {return new Point((float)p.x,(float)p.y,(float)p.z);}
}

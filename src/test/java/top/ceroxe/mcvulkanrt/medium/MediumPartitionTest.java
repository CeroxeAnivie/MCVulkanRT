package top.ceroxe.mcvulkanrt.medium;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MediumPartitionTest {
    private static MediumGeometry.Cell cube(int id) {return new MediumGeometry.Cell(List.of(new MediumGeometry.Box(0,0,0,1,1,1,id)));}
    @Test void continuousLiquidMergesWithoutInternalFaces() {
        var water=cube(1);
        MediumGeometry.Field field=(x,y,z)->(x==0||x==1)&&y==0&&z==0?water:MediumGeometry.Cell.AIR;
        var geometry=MediumGeometry.build(field,0,0,0);
        assertEquals(12,geometry.triangles(),"Two water cells must become a single rectangular boundary");
        verifyLabels(field,geometry);
    }
    @Test void unlikeMediaHaveOneTwoSidedInterfaceAcrossNegativeSectionBoundary() {
        MediumGeometry.Field field=(x,y,z)->y==0&&z==0&&x>=-1&&x<=0?cube(x==-1?1:2):MediumGeometry.Cell.AIR;
        var left=MediumGeometry.build(field,-16,0,0);var right=MediumGeometry.build(field,0,0,0);
        assertEquals(22,left.triangles()+right.triangles());
        verifyLabels((x,y,z)->field.cell(x-16,y,z),left);verifyLabels(field,right);
        long interfaces=0;
        for(var geometry:List.of(left,right)) for(int i=0;i<geometry.indices().length;i+=3) {
            int vertex=geometry.indices()[i];if(geometry.labels()[vertex*2+1]!=0) interfaces++;
        }
        assertEquals(2,interfaces,"A water/glass interface is emitted once, not as two coincident faces");
    }
    @Test void waterloggedPaneAndNestedGlassKeepTheCorrectExteriorLabels() {
        var cell=new MediumGeometry.Cell(List.of(
                new MediumGeometry.Box(0,0,0,.4375,1,1,1),new MediumGeometry.Box(.5625,0,0,1,1,1,1),
                new MediumGeometry.Box(.4375,0,0,.5625,1,1,2)));
        MediumGeometry.Field field=(x,y,z)->x==0&&y==0&&z==0?cell:MediumGeometry.Cell.AIR;
        verifyLabels(field,MediumGeometry.build(field,0,0,0));
        assertEquals(1,cell.at(.2,.5,.5));assertEquals(2,cell.at(.5,.5,.5));assertEquals(1,cell.at(.8,.5,.5));
    }
    @Test void absorptionAndScatteringAreDistinctForLiquidsSolidsAndAir() {
        var water=MediumProfile.water(0x3f76e4);var glass=MediumProfile.GLASS;
        assertNotEquals(water.ior(),glass.ior());assertTrue(water.red()>water.blue());
        assertTrue(water.scatterGreen()>0);assertEquals(0,glass.scatterGreen());
        assertTrue(MediumProfile.glass(0xff2020,false).green()>MediumProfile.glass(0xff2020,false).red());
        assertThrows(IllegalArgumentException.class,()->new MediumProfile(0,0,0,1,0,0,0,0,0,1,0,0));
    }
    @Test void slopingLiquidMatchesItsTriangularRoofAndClipsWaterloggedSolidVoids() {
        var slope=new MediumGeometry.LiquidSurface(1,.9f,.75f,.6f,.4f);
        var cell=new MediumGeometry.Cell(List.of(new MediumGeometry.Box(0,0,0,.4375,1,1,1),
                new MediumGeometry.Box(.5625,0,0,1,1,1,1),new MediumGeometry.Box(.4375,0,0,.5625,1,1,2)),slope);
        MediumGeometry.Field field=(x,y,z)->x==0&&y==0&&z==0?cell:MediumGeometry.Cell.AIR;
        var geometry=MediumGeometry.build(field,0,0,0);
        assertTrue(geometry.triangles()>12);verifyLabels(field,geometry);
        double area=0;
        for(int t=0;t<geometry.indices().length;t+=3) {
            int a=geometry.indices()[t]*3,b=geometry.indices()[t+1]*3,c=geometry.indices()[t+2]*3;float[] p=geometry.positions();
            double crossY=(p[b+2]-p[a+2])*(p[c]-p[a])-(p[b]-p[a])*(p[c+2]-p[a+2]);
            if(crossY>0&&geometry.labels()[geometry.indices()[t]*2]==1) area+=crossY*.5;
        }
        assertEquals(.875,area,1e-5,"Water roof cannot overlap the solid pane or have holes");
    }
    @Test void adjacentFlowingCellsShareAnExactEdgeWithoutAFalseInternalInterface() {
        var a=new MediumGeometry.Cell(cube(1).boxes(),new MediumGeometry.LiquidSurface(1,.9f,.7f,.8f,.6f));
        var b=new MediumGeometry.Cell(cube(1).boxes(),new MediumGeometry.LiquidSurface(1,.7f,.5f,.6f,.4f));
        MediumGeometry.Field field=(x,y,z)->y==0&&z==0?(x==0?a:x==1?b:MediumGeometry.Cell.AIR):MediumGeometry.Cell.AIR;
        var geometry=MediumGeometry.build(field,0,0,0);verifyLabels(field,geometry);
        for(int t=0;t<geometry.indices().length;t+=3) {
            int i=geometry.indices()[t]*3,j=geometry.indices()[t+1]*3,k=geometry.indices()[t+2]*3;
            assertFalse(geometry.positions()[i]==1&&geometry.positions()[j]==1&&geometry.positions()[k]==1,
                    "Equal liquid on both sides of the shared cell edge must not produce a surface");
        }
    }
    @Test void continuousWavyRoofPreservesVolumeAndCoverageWithoutCutsFromDistantNeighbours() {
        int size=12;
        var grid=new MediumGeometry.Cell[size][size];double expectedVolume=0;
        for(int x=0;x<size;x++) for(int z=0;z<size;z++) {
            var roof=new MediumGeometry.LiquidSurface(1,height(x,z),height(x+1,z),height(x,z+1),height(x+1,z+1));
            grid[x][z]=new MediumGeometry.Cell(cube(1).boxes(),roof);
            expectedVolume+=(2.0*roof.nw()+roof.ne()+roof.sw()+2.0*roof.se())/6;
        }
        MediumGeometry.Field field=(x,y,z)->y==0&&x>=0&&x<size&&z>=0&&z<size?grid[x][z]:MediumGeometry.Cell.AIR;
        long start=System.nanoTime();var geometry=MediumGeometry.build(field,0,0,0);
        double volume=0,roofArea=0;
        for(int t=0;t<geometry.indices().length;t+=3) {
            var p=geometry.positions();int a=geometry.indices()[t]*3,b=geometry.indices()[t+1]*3,c=geometry.indices()[t+2]*3;
            double cx=(double)p[b+1]*p[c+2]-(double)p[b+2]*p[c+1];
            double cy=(double)p[b+2]*p[c]-(double)p[b]*p[c+2];
            double cz=(double)p[b]*p[c+1]-(double)p[b+1]*p[c];
            volume+=(p[a]*cx+p[a+1]*cy+p[a+2]*cz)/6;
            double projected=((double)p[b+2]-p[a+2])*(p[c]-p[a])-((double)p[b]-p[a])*(p[c+2]-p[a+2]);
            if(projected>0) roofArea+=projected*.5;
        }
        System.out.printf(Locale.ROOT,"WAVY_MEDIUM_GEOMETRY: triangles=%d buildMs=%.3f volume=%.8f roofArea=%.8f%n",
                geometry.triangles(),(System.nanoTime()-start)/1e6,volume,roofArea);
        verifyLabels(field,geometry);
        assertEquals(expectedVolume,volume,2e-4,"Closed medium volume must match both triangular roof integrals");
        assertEquals(size*size,roofArea,2e-4,"The roof cannot have cracks or overlapping faces");
        assertTrue(geometry.triangles()<=6*size*size+8*size,"A continuous roof must retain bounded local tessellation");
    }
    @Test void roofsInDiagonalCellsCannotSubdivideTheInteriorOfAnUnrelatedCell() {
        var centre=new MediumGeometry.Cell(cube(1).boxes(),new MediumGeometry.LiquidSurface(1,.9f,.7f,.8f,.5f));
        var diagonal=new MediumGeometry.Cell(cube(2).boxes(),new MediumGeometry.LiquidSurface(2,.2f,.95f,.9f,.3f));
        MediumGeometry.Field alone=(x,y,z)->x==0&&y==0&&z==0?centre:MediumGeometry.Cell.AIR;
        MediumGeometry.Field neighbours=(x,y,z)->x==0&&y==0&&z==0?centre:x==1&&y==0&&z==1?diagonal:MediumGeometry.Cell.AIR;
        var baseline=MediumGeometry.build(alone,0,0,0);var withNeighbour=MediumGeometry.build(neighbours,0,0,0);
        int localTriangles=0;
        for(int t=0;t<withNeighbour.indices().length;t+=3) {
            boolean local=true;
            for(int corner=0;corner<3;corner++) {int p=withNeighbour.indices()[t+corner]*3;
                local&=withNeighbour.positions()[p]<=1&&withNeighbour.positions()[p+2]<=1;}
            if(local) localTriangles++;
        }
        assertEquals(baseline.triangles(),localTriangles,"A cell touching only at an edge cannot subdivide the centre cell's faces");
        verifyLabels(neighbours,withNeighbour);
    }
    private static float height(int x,int z) {return (float)(.6+.12*Math.sin(x*.7)+.12*Math.cos(z*.4));}
    private static int at(MediumGeometry.Field field,double[] point) {
        int x=(int)Math.floor(point[0]),y=(int)Math.floor(point[1]),z=(int)Math.floor(point[2]);
        return field.cell(x,y,z).at(point[0]-x,point[1]-y,point[2]-z);
    }
    private static void verifyLabels(MediumGeometry.Field field,MediumGeometry.Geometry geometry) {
        for(int t=0;t<geometry.indices().length;t+=3) {
            int a=geometry.indices()[t]*3,b=geometry.indices()[t+1]*3,c=geometry.indices()[t+2]*3;float[] p=geometry.positions();
            double[] centre={(p[a]+p[b]+p[c])/3.0,(p[a+1]+p[b+1]+p[c+1])/3.0,(p[a+2]+p[b+2]+p[c+2])/3.0};
            double[] u={p[b]-p[a],p[b+1]-p[a+1],p[b+2]-p[a+2]},v={p[c]-p[a],p[c+1]-p[a+1],p[c+2]-p[a+2]};
            double[] n={u[1]*v[2]-u[2]*v[1],u[2]*v[0]-u[0]*v[2],u[0]*v[1]-u[1]*v[0]};
            double length=Math.sqrt(n[0]*n[0]+n[1]*n[1]+n[2]*n[2]);assertTrue(length>0);
            double[] inside=centre.clone(),outside=centre.clone();for(int axis=0;axis<3;axis++){inside[axis]-=n[axis]/length*1e-5;outside[axis]+=n[axis]/length*1e-5;}
            int vertex=geometry.indices()[t];
            assertEquals((int)geometry.labels()[vertex*2],at(field,inside),"Incident label disagrees with actual occupied space at triangle "+t/3+" centre="+Arrays.toString(centre)+" normal="+Arrays.toString(n));
            assertEquals((int)geometry.labels()[vertex*2+1],at(field,outside),"Transmitted label disagrees with actual occupied space");
        }
    }
}

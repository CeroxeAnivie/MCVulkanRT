package top.ceroxe.mcvulkanrt.lighting;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import top.ceroxe.rt.renderer.api.ResourceData;

/** Exact sub-block positions, RGB and emitter radius; no light-count cutoff or scene transactions. */
public final class DynamicLightBuffer {
    public static final int MAGIC = 0x4d434432, HEADER_WORDS = 16, STRIDE = 8;
    private double[] values = new double[64], previous = new double[0];
    private final float[] moon = new float[4], previousMoon = new float[4];
    private int count, previousCount = -1;
    private double[] sparsePrevious = new double[0];
    private int sparsePreviousCount = -1;
    private BlockLightIndex.SectionRange sparsePreviousRange;
    private java.util.List<top.ceroxe.rt.renderer.api.SparseLightSource> sparseSnapshot = java.util.List.of();
    private BlockLightIndex.SectionRange previousRange;
    private ResourceData data;
    private int rejected;
    private long nextWarning;
    public record Source(Object owner, Object channel) {}
    public top.ceroxe.rt.renderer.api.NativeLightingPlan.Directional moonDirection() {
        return moon[3] <= 0 ? null : new top.ceroxe.rt.renderer.api.NativeLightingPlan.Directional(
                moon[0],moon[1],moon[2],moon[3],.8f,.9f,1);
    }
    /** Publish the admitted MC observations directly, without building the legacy binary hash table. */
    public java.util.List<top.ceroxe.rt.renderer.api.SparseLightSource> sparseSources(BlockLightIndex.SectionRange range) {
        changing.values().removeIf(state -> state.seen!=frame);
        int used=count*STRIDE;
        if(sparsePreviousCount==count && java.util.Objects.equals(sparsePreviousRange,range)
                && Arrays.equals(values,0,used,sparsePrevious,0,used)) return sparseSnapshot;
        var result=new ArrayList<top.ceroxe.rt.renderer.api.SparseLightSource>(count);
        for(int i=0;i<count;i++) {
            int p=i*STRIDE;
            if(range!=null&&!range.contains(new BlockLightIndex.Section(section(values[p]),section(values[p+1]),section(values[p+2])))) continue;
            float radius=(float)values[p+7];
            // Native placed light occupies a unit light cell. Use that same
            // attenuation support while retaining the observed item's small
            // visibility radius for the actual shadow-ray endpoint.
            result.add(new top.ceroxe.rt.renderer.api.SparseLightSource((1L<<62)+i,
                    top.ceroxe.rt.renderer.api.SparseLightSource.Shape.BOX,values[p],values[p+1],values[p+2],
                    .5f,.5f,.5f,0,-1,0,(float)values[p+4],(float)values[p+5],(float)values[p+6],
                    (float)(values[p+3]/15),Math.max(.001f,(float)values[p+3]),1,1,-1,
                    top.ceroxe.rt.renderer.api.SparseLightSource.Composition.VISIBLE_GROUP_CHANNEL_MAX,0,true,
                    top.ceroxe.rt.renderer.api.SparseLightSource.Layer.DYNAMIC,
                    top.ceroxe.rt.renderer.api.SparseLightSource.Attenuation.MANHATTAN_LINEAR)
                    .withVisibility(top.ceroxe.rt.renderer.api.SparseLightSource.Visibility.CENTER_SPHERE_SUPPORT_V1,radius));
        }
        if(sparsePrevious.length<used) sparsePrevious=new double[values.length];
        System.arraycopy(values,0,sparsePrevious,0,used);sparsePreviousCount=count;sparsePreviousRange=range;
        return sparseSnapshot=java.util.List.copyOf(result);
    }
    private final java.util.Map<Object, Changing> changing = new java.util.HashMap<>();
    private long frame;
    private java.util.Map<BlockLightIndex.Section,Integer> linkedRecords=java.util.Map.of();
    private SectionLightLinks cachedLinks;
    private static final class Changing {
        LightTransition.Sample target;
        LightTransition transition;
        long seen;
        Changing(LightTransition.Sample target, long now) {
            this.target=target;
            transition=new LightTransition(new LightTransition.Sample(0,target.red(),target.green(),target.blue()),target,now);
        }
        LightTransition.Sample sample(long now) {
            if(transition==null) return target;
            if(transition.finished(now)) { transition=null; return target; }
            return transition.sample(now);
        }
    }
    public void begin() { count = 0; rejected = 0; frame++; Arrays.fill(moon, 0); }
    public int sourceCount() { return count; }
    public java.util.List<top.ceroxe.rt.renderer.api.SceneLight> sceneLights(BlockLightIndex.SectionRange range) {
        changing.values().removeIf(state -> state.seen != frame);
        var result = new ArrayList<top.ceroxe.rt.renderer.api.SceneLight>();
        for (int i = 0; i < count; i++) {
            int p = i * STRIDE;
            if (range != null && !range.contains(new BlockLightIndex.Section(section(values[p]), section(values[p+1]), section(values[p+2])))) continue;
            result.add(top.ceroxe.rt.renderer.api.SceneLight.point((1L << 62) + i, values[p], values[p+1], values[p+2])
                    .color((float)values[p+4], (float)values[p+5], (float)values[p+6])
                    .intensity((float)(values[p+3] * values[p+3] * .12)).range((float)Math.max(1, values[p+3])).build());
        }
        if (moon[3] > 0) result.add(top.ceroxe.rt.renderer.api.SceneLight.directional((1L << 62) - 1, -moon[0], -moon[1], -moon[2])
                .color(.6f, .7f, 1).intensity(moon[3] * .12f).build());
        return result;
    }
    public int rejectedSources() { return rejected; }
    public void moon(float x, float y, float z, float intensity) {
        moon[0] = x; moon[1] = y; moon[2] = z; moon[3] = intensity;
    }
    public void add(double x, double y, double z, float level, int rgb, float radius) {
        if (!valid(x, y, z, level, radius)) throw new IllegalArgumentException(
                        "Invalid emitter: position=("+x+", "+y+", "+z+"), level="+level+", radius="+radius);
        addRadiance(x,y,z,level,((rgb>>>16)&255)/255f,((rgb>>>8)&255)/255f,(rgb&255)/255f,radius);
    }
    private void addRadiance(double x,double y,double z,float level,float red,float green,float blue,float radius) {
        if (level == 0 || Math.max(red,Math.max(green,blue)) == 0) return;
        int base = count++ * STRIDE;
        if (base + STRIDE > values.length) values = Arrays.copyOf(values, Math.max(base + STRIDE, values.length * 2));
        values[base] = x; values[base + 1] = y; values[base + 2] = z; values[base + 3] = level;
        values[base + 4] = red; values[base + 5] = green;
        values[base + 6] = blue; values[base + 7] = radius;
    }

    /** Native observations are isolated at admission; malformed data cannot stop unrelated RT. */
    public boolean addObserved(Object source, double x, double y, double z, float level, int rgb, float radius) {
        return addObserved(source,x,y,z,level,rgb,radius,1);
    }
    /** Reach and emitted energy are independent; retain sub-byte fades all the way to the GPU. */
    public boolean addObserved(Object source,double x,double y,double z,float level,int rgb,float radius,float power) {
        if (!valid(x, y, z, level, radius) || !Float.isFinite(power) || power<0 || power>1) {
            rejected++;
            long now = System.nanoTime();
            if (now >= nextWarning) {
                nextWarning = now + 5_000_000_000L;
                top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.warn(
                        "Rejected light observation: source={}, position=({}, {}, {}), level={}, radius={}, power={}; other sources remain active",
                        source == null ? "unknown" : source.getClass().getName(), x, y, z, level, radius,power);
            }
            return false;
        }
        int before = count;
        addRadiance(x,y,z,level,((rgb>>>16)&255)/255f*power,((rgb>>>8)&255)/255f*power,(rgb&255)/255f*power,radius);
        return count != before;
    }

    /** Interpolate an observed live owner's emission, never its position or an already removed owner. */
    public boolean addChanging(Object source, double x, double y, double z, float level, int rgb, float radius) {
        return addChanging(source,x,y,z,level,rgb,radius,1,System.nanoTime());
    }
    boolean addChanging(Object source, double x, double y, double z, float level, int rgb, float radius, long now) {
        return addChanging(source,x,y,z,level,rgb,radius,1,now);
    }
    public boolean addChanging(Object source,double x,double y,double z,float level,int rgb,float radius,float power) {
        return addChanging(source,x,y,z,level,rgb,radius,power,System.nanoTime());
    }
    boolean addChanging(Object source,double x,double y,double z,float level,int rgb,float radius,float power,long now) {
        if(!valid(x,y,z,level,radius) || !Float.isFinite(power) || power<0 || power>1) return addObserved(source,x,y,z,level,rgb,radius,power);
        var state=changing.get(source);
        if(state==null && (level==0 || (rgb & 0xffffff)==0 || power==0)) return false;
        var target=new LightTransition.Sample(level,
                ((rgb>>>16)&255)/255f*power,((rgb>>>8)&255)/255f*power,(rgb&255)/255f*power);
        if(state==null) { state=new Changing(target,now); changing.put(source,state); }
        else if(!state.target.equals(target)) {
            state.transition=new LightTransition(state.sample(now),target,now); state.target=target;
        }
        state.seen=frame;
        var sample=state.sample(now);
        int before=count;
        addRadiance(x,y,z,sample.level(),sample.red(),sample.green(),sample.blue(),radius);
        if(state.transition==null && (state.target.level()==0 || Math.max(target.red(),Math.max(target.green(),target.blue()))==0)) changing.remove(source);
        return count!=before;
    }

    private static boolean valid(double x, double y, double z, float level, float radius) {
        return coordinate(x) && coordinate(y) && coordinate(z) && Float.isFinite(level)
                && Float.isFinite(radius) && level >= 0 && level <= 15 && radius >= 0 && radius <= .5f;
    }
    private static boolean coordinate(double value) {
        // The section format uses signed block coordinates; reject before int saturation or float overflow.
        return Double.isFinite(value) && value >= Integer.MIN_VALUE && value < (double)Integer.MAX_VALUE + 1;
    }
    public ResourceData finish(BlockLightIndex.SectionRange range) {
        // Missing/removed owners retire immediately. A deliberate off state is explicitly observed as level zero.
        changing.values().removeIf(state->state.seen!=frame);
        int used = count * STRIDE;
        if (data != null && count == previousCount && java.util.Objects.equals(range, previousRange)
                && Arrays.equals(moon, previousMoon) && Arrays.equals(values, 0, used, previous, 0, used)) return data;
        var sections = new LinkedHashMap<BlockLightIndex.Section, ArrayList<Integer>>();
        int selected = 0;
        for (int i = 0; i < count; i++) {
            int base = i * STRIDE;
            var section = new BlockLightIndex.Section(section(values[base]), section(values[base+1]), section(values[base+2]));
            if (range != null && !range.contains(section)) continue;
            sections.computeIfAbsent(section, key -> new ArrayList<>()).add(base); selected++;
        }
        int buckets = 2;
        while (buckets < sections.size() * 2L) buckets = Math.multiplyExact(buckets, 2);
        int sourceEnd=HEADER_WORDS+buckets*8+selected*STRIDE;
        var records=SectionLightLinks.sourceRecords(sections.keySet(),HEADER_WORDS,buckets);
        if(cachedLinks==null || !records.equals(linkedRecords)) {
            cachedLinks=new SectionLightLinks(records);linkedRecords=records;
        }
        var links=cachedLinks;
        var bytes = ByteBuffer.allocate(Math.multiplyExact(Math.addExact(sourceEnd,links.words()), 4)).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(0, MAGIC).putInt(4, buckets-1).putInt(8, selected).putInt(12, sections.size());
        for (int i = 0; i < 4; i++) bytes.putFloat((4+i)*4, moon[i]);
        bytes.putInt(56,sourceEnd).putInt(60,links.mask());
        int minX=Integer.MAX_VALUE,minY=minX,minZ=minX,maxX=Integer.MIN_VALUE,maxY=maxX,maxZ=maxX;
        for(var section:sections.keySet()) {
            minX=Math.min(minX,section.x()); minY=Math.min(minY,section.y()); minZ=Math.min(minZ,section.z());
            maxX=Math.max(maxX,section.x()); maxY=Math.max(maxY,section.y()); maxZ=Math.max(maxZ,section.z());
        }
        bytes.putInt(32,minX).putInt(36,minY).putInt(40,minZ).putInt(44,maxX).putInt(48,maxY).putInt(52,maxZ);
        int cursor = HEADER_WORDS + buckets * 8;
        for (var entry : sections.entrySet()) {
            var s = entry.getKey();
            int offset = records.get(s)*4;
            bytes.putInt(offset, s.x()).putInt(offset+4, s.y()).putInt(offset+8, s.z());
            bytes.putInt(offset+12, cursor).putInt(offset+16, entry.getValue().size());
            // Max-combined illumination is order independent. Strong sources first make later
            // dominated particle sources cheap without deleting even the faintest source.
            entry.getValue().sort((a,b)->Double.compare(peak(b),peak(a)));
            for(int channel=4;channel<=6;channel++) {
                double upper=0;
                for(int source:entry.getValue()) upper=Math.max(upper,values[source+channel]*values[source+3]/15.0);
                // Conservatively cover both the CPU and shader multiplication/division rounding.
                bytes.putFloat(offset+(channel+1)*4,Math.nextUp(Math.nextUp((float)upper)));
            }
            for (int source : entry.getValue()) {
                bytes.putFloat(cursor++*4, (float)(values[source]-s.x()*16.0));
                bytes.putFloat(cursor++*4, (float)(values[source+1]-s.y()*16.0));
                bytes.putFloat(cursor++*4, (float)(values[source+2]-s.z()*16.0));
                bytes.putFloat(cursor++*4, (float)values[source+3]);
                for (int channel = 4; channel <= 6; channel++) bytes.putFloat(cursor++*4, (float)values[source+channel]);
                bytes.putFloat(cursor++*4, (float)values[source+7]);
            }
        }
        links.write(bytes,sourceEnd);
        data = new ResourceData(bytes);
        if (previous.length < used) previous = new double[values.length];
        System.arraycopy(values, 0, previous, 0, used);
        System.arraycopy(moon, 0, previousMoon, 0, 4);
        previousCount = count; previousRange = range;
        return data;
    }
    private double peak(int source) {
        return values[source+3]*Math.max(values[source+4],Math.max(values[source+5],values[source+6]));
    }
    public static ResourceData empty() { return Empty.DATA; }
    private static final class Empty { static final ResourceData DATA = new DynamicLightBuffer().finish(null); }
    private static int section(double value) { return Math.floorDiv((int)Math.floor(value), 16); }
}

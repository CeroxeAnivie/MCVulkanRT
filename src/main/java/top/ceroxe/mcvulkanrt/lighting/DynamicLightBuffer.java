package top.ceroxe.mcvulkanrt.lighting;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import top.ceroxe.rt.renderer.api.ResourceData;

/** Exact sub-block positions, RGB and emitter radius; no light-count cutoff or scene transactions. */
public final class DynamicLightBuffer {
    public static final int MAGIC = 0x4d434432, HEADER_WORDS = 16, STRIDE = 8;
    private static final long DYNAMIC_SOURCE=1L<<62;
    private static final int ID_OFFSET_WORD=8, AUTO_SLOT=Integer.MIN_VALUE;
    private double[] values = new double[64], previous = new double[0];
    private long[] ids=new long[values.length/STRIDE], previousIds=new long[0];
    private IdentityHashMap<Object,EmitterIdentity> emitters=new IdentityHashMap<>(), lastEmitters=new IdentityHashMap<>();
    private long nextEmitter=1;
    private int anonymousCount;
    private final float[] moon = new float[4], previousMoon = new float[4];
    private int count, previousCount = -1;
    private BlockLightIndex.SectionRange previousRange;
    private ResourceData data;
    private int rejected;
    private long nextWarning;
    public record Source(double x,double y,double z,float level,int rgb) {}
    public void begin() {
        count=anonymousCount=rejected=0;Arrays.fill(moon,0);
        var retired=lastEmitters;lastEmitters=emitters;emitters=retired;emitters.clear();
    }
    public int sourceCount() { return count; }
    public int rejectedSources() { return rejected; }
    /** Snapshot the admitted emitters for the client-side colored receiver path. */
    public java.util.List<Source> snapshot() {
        if(count==0)return java.util.List.of();
        var result=new java.util.ArrayList<Source>(count);
        for(int i=0;i<count;i++){
            int base=i*STRIDE;
            int rgb=(Math.round((float)values[base+4])&255)<<16
                    |(Math.round((float)values[base+5])&255)<<8
                    |(Math.round((float)values[base+6])&255);
            result.add(new Source(values[base],values[base+1],values[base+2],(float)values[base+3],rgb));
        }
        return java.util.List.copyOf(result);
    }
    public void moon(float x, float y, float z, float intensity) {
        moon[0] = x; moon[1] = y; moon[2] = z; moon[3] = intensity;
    }
    public void add(double x, double y, double z, float level, int rgb, float radius) {
        if (!valid(x, y, z, level, radius)) throw new IllegalArgumentException(
                        "Invalid emitter: position=("+x+", "+y+", "+z+"), level="+level+", radius="+radius);
        if (level == 0 || (rgb & 0xffffff) == 0) return;
        append(DYNAMIC_SOURCE|anonymousCount++,x,y,z,level,rgb,radius);
    }
    private void append(long id,double x,double y,double z,float level,int rgb,float radius) {
        int base = count * STRIDE;
        if (base + STRIDE > values.length) {
            values=Arrays.copyOf(values,values.length*2);
            ids=Arrays.copyOf(ids,values.length/STRIDE);
        }
        ids[count++]=id;
        values[base] = x; values[base + 1] = y; values[base + 2] = z; values[base + 3] = level;
        values[base + 4] = (rgb >> 16) & 255; values[base + 5] = (rgb >> 8) & 255;
        values[base + 6] = rgb & 255; values[base + 7] = radius;
    }

    /** Native observations are isolated at admission; malformed data cannot stop unrelated RT. */
    public boolean addObserved(Object source, double x, double y, double z, float level, int rgb, float radius) {
        return addKeyedObservation(source,AUTO_SLOT,x,y,z,level,rgb,radius);
    }
    public boolean addKeyedObservation(Object source,int slot,double x,double y,double z,float level,int rgb,float radius) {
        if (!valid(x, y, z, level, radius)) {
            rejected++;
            long now = System.nanoTime();
            if (now >= nextWarning) {
                nextWarning = now + 5_000_000_000L;
                top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.warn(
                        "Rejected light observation: source={}, position=({}, {}, {}), level={}, radius={}; other sources remain active",
                        source == null ? "unknown" : source.getClass().getName(), x, y, z, level, radius);
            }
            return false;
        }
        if(level==0||(rgb&0xffffff)==0)return false;
        append(sourceId(source,slot),x,y,z,level,rgb,radius);
        return true;
    }

    /** Keep authored reach separate from visual power without changing V4's shader record. */
    public boolean addObserved(Object source, double x, double y, double z, float level, int rgb, float radius, float power) {
        return addKeyedObservation(source,AUTO_SLOT,x,y,z,level,rgb,radius,power);
    }
    public boolean addKeyedObservation(Object source,int slot,double x,double y,double z,float level,int rgb,float radius,float power) {
        if (!Float.isFinite(power) || power < 0 || power > 1) {
            rejected++;
            long now = System.nanoTime();
            if (now >= nextWarning) {
                nextWarning = now + 5_000_000_000L;
                top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.warn("Rejected light observation: source={}, power={}",
                        source == null ? "unknown" : source.getClass().getName(), power);
            }
            return false;
        }
        if (power == 0 && valid(x, y, z, level, radius)) return false;
        if (!addKeyedObservation(source,slot,x,y,z,level,rgb,radius)) return false;
        int base = (count - 1) * STRIDE;
        for (int channel = 4; channel <= 6; channel++) values[base + channel] *= power;
        return true;
    }
    private long sourceId(Object source,int slot) {
        if(source==null)return DYNAMIC_SOURCE|anonymousCount++;
        var identity=emitters.get(source);
        if(identity==null){
            identity=lastEmitters.get(source);
            if(identity==null){
                if(nextEmitter==1L<<30)throw new IllegalStateException("Dynamic light owner identity space exhausted");
                identity=new EmitterIdentity(DYNAMIC_SOURCE|(nextEmitter++<<32));
            }
            identity.autoCount=0;emitters.put(source,identity);
        }
        return identity.prefix|Integer.toUnsignedLong(slot==AUTO_SLOT?AUTO_SLOT|identity.autoCount++:slot);
    }
    private static final class EmitterIdentity {
        final long prefix;
        int autoCount;
        EmitterIdentity(long prefix){this.prefix=prefix;}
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
        int used = count * STRIDE;
        if (data != null && count == previousCount && java.util.Objects.equals(range, previousRange)
                && Arrays.equals(moon, previousMoon) && Arrays.equals(values, 0, used, previous, 0, used)
                && Arrays.equals(ids,0,count,previousIds,0,count)) return data;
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
        int firstSource=HEADER_WORDS+buckets*8;
        int idOffset=Math.multiplyExact(firstSource+selected*STRIDE,4);
        var bytes = ByteBuffer.allocate(Math.addExact(idOffset,Math.multiplyExact(selected,Long.BYTES))).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(0, MAGIC).putInt(4, buckets-1).putInt(8, selected).putInt(12, sections.size());
        for (int i = 0; i < 4; i++) bytes.putFloat((4+i)*4, moon[i]);
        // Preserve the shader's 8-word record. The publisher keys exact sources by
        // a parallel CPU-only ID table instead of the transient section-table order.
        bytes.putInt(ID_OFFSET_WORD*4,idOffset);
        int cursor=firstSource,idCursor=idOffset;
        for (var entry : sections.entrySet()) {
            var s = entry.getKey(); int bucket = BlockLightIndex.hash(s.x(), s.y(), s.z()) & (buckets-1);
            while (bytes.getInt((HEADER_WORDS + bucket*8 + 4)*4) != 0) bucket = (bucket+1)&(buckets-1);
            int offset = (HEADER_WORDS + bucket*8)*4;
            bytes.putInt(offset, s.x()).putInt(offset+4, s.y()).putInt(offset+8, s.z());
            bytes.putInt(offset+12, cursor).putInt(offset+16, entry.getValue().size());
            for (int source : entry.getValue()) {
                bytes.putLong(idCursor,ids[source/STRIDE]);idCursor+=Long.BYTES;
                bytes.putFloat(cursor++*4, (float)(values[source]-s.x()*16.0));
                bytes.putFloat(cursor++*4, (float)(values[source+1]-s.y()*16.0));
                bytes.putFloat(cursor++*4, (float)(values[source+2]-s.z()*16.0));
                bytes.putFloat(cursor++*4, (float)values[source+3]);
                for (int channel = 4; channel <= 6; channel++) bytes.putFloat(cursor++*4, (float)values[source+channel]/255f);
                bytes.putFloat(cursor++*4, (float)values[source+7]);
            }
        }
        data = new ResourceData(bytes);
        if (previous.length < used) {previous=new double[values.length];previousIds=new long[ids.length];}
        System.arraycopy(values, 0, previous, 0, used);
        System.arraycopy(ids,0,previousIds,0,count);
        System.arraycopy(moon, 0, previousMoon, 0, 4);
        previousCount = count; previousRange = range;
        return data;
    }
    public static long sourceId(ByteBuffer data,int sourceByteOffset) {
        int firstSource=(HEADER_WORDS+(data.getInt(4)+1)*8)*4;
        return data.getLong(data.getInt(ID_OFFSET_WORD*4)+(sourceByteOffset-firstSource)/(STRIDE*4)*Long.BYTES);
    }
    public static ResourceData empty() { return Empty.DATA; }
    private static final class Empty { static final ResourceData DATA = new DynamicLightBuffer().finish(null); }
    private static int section(double value) { return Math.floorDiv((int)Math.floor(value), 16); }
}

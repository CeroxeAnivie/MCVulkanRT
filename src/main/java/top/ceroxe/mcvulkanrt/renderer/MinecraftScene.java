package top.ceroxe.mcvulkanrt.renderer;

import java.lang.ref.WeakReference;
import java.util.Map;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import top.ceroxe.mcvulkanrt.RenderPhaseEvent;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;
import top.ceroxe.rt.renderer.api.*;

/** Render-thread incremental translation of MC-owned facts; no renderer or presentation ownership. */
final class MinecraftScene implements AutoCloseable {
    private final AtlasReader atlas = new AtlasReader();
    private final Long2ObjectLinkedOpenHashMap<ResidentMesh> resident = new Long2ObjectLinkedOpenHashMap<>(1024);
    private final Map<MeshLocation, ResidentMesh> locations = new java.util.HashMap<>();
    private final FeatureScene features = new FeatureScene();
    private final TerrainReceiverDomain terrainReceivers = new TerrainReceiverDomain();
    private final java.util.ArrayList<ResidentMesh> newResidents = new java.util.ArrayList<>();
    private final java.util.ArrayList<NativeLightingPublication.Instance> attributes = new java.util.ArrayList<>();
    private final java.util.ArrayList<NativeLightingPublication.MeshBaseline> baselines = new java.util.ArrayList<>();
    private final java.util.ArrayList<LocalBounds> featureLocalBounds = new java.util.ArrayList<>();
    private long attributeGeneration;
    private boolean lookupPending = true;
    private NativeLightingHostResponse previousHostResponse;
    private long selectionEpoch, atlasRevision = -1;
    private BlockLightIndex.SectionRange receiverLightRange;
    private BlockLightIndex.SectionRange terrainLightRange;
    private java.util.List<TerrainFrame.Section> previousSections;
    private java.util.List<TerrainFrame.Section> previousReceivers;
    private int featureParts;
    private TerrainRenderer.FeatureBounds featureBounds = new TerrainRenderer.FeatureBounds(0,0,0,0,0,0,0,0,0);
    int residentCount() { return resident.size(); }
    int featureParts() { return featureParts; }
    int featureShadowParts() { return features.shadowParts(); }
    TerrainRenderer.FeatureBounds bounds() { return featureBounds; }
    BlockLightIndex.SectionRange lightRange() { return receiverLightRange; }
    long attributeGeneration() { return attributeGeneration; }
    /** Detach immutable deltas before owner work overlaps native Minecraft rendering. */
    NativeLightingPublication prepareAttributes() {
        var response=MinecraftLighting.hostResponse();
        boolean responsePending=lookupPending || response!=previousHostResponse;
        if (attributes.isEmpty() && baselines.isEmpty() && !responsePending) return null;
        float[] lookup = null;
        if (lookupPending) {
            lookup = new float[512];
            for (int sky=0;sky<16;sky++) for (int block=0;block<16;block++) {
                int p=(sky*16+block)*2; lookup[p]=block/15f; lookup[p+1]=sky/15f;
            }
        }
        var publication = new NativeLightingPublication(++attributeGeneration,attributes,
                baselines,lookup,null,responsePending?response:null);
        attributes.clear(); baselines.clear(); lookupPending=false;previousHostResponse=response;
        return publication;
    }
    boolean poll(TerrainFrame terrain, FeatureGeometry.Frame features) { return atlas.poll(terrain, features); }
    void accepted() { atlasRevision = atlas.generation(); atlas.accepted(); }
    SceneTransaction synchronize(TerrainFrame terrain, FeatureGeometry.Frame featureFrame, RenderPhaseEvent phase, long revision) {
        attributes.clear();
        baselines.clear();
        newResidents.clear();
        var transaction = SceneTransaction.builder(revision + 1);
        SceneTransaction lastTransaction = null;
        boolean changed = false;
        if (atlasRevision != atlas.generation()) {
            transaction.resetScene();
            resident.clear(); locations.clear(); terrainReceivers.clear();
            previousSections = previousReceivers = null; terrainLightRange = null;
            features.reset();
            lookupPending = true;
            transaction.upsert(MaterialAsset.builder(1).doubleSided(true)
                    .shadingModel(MaterialAsset.ShadingModel.PHYSICALLY_BASED).roughness(.8f).build());
            changed = true;
        }
        try(var diagnosticTerrain=top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.TERRAIN_SYNC)) {
        long selectedEpoch=++selectionEpoch;
        int lightMinX = terrainLightRange == null ? Integer.MAX_VALUE : terrainLightRange.minX();
        int lightMinY = terrainLightRange == null ? Integer.MAX_VALUE : terrainLightRange.minY();
        int lightMinZ = terrainLightRange == null ? Integer.MAX_VALUE : terrainLightRange.minZ();
        int lightMaxX = terrainLightRange == null ? Integer.MIN_VALUE : terrainLightRange.maxX();
        int lightMaxY = terrainLightRange == null ? Integer.MIN_VALUE : terrainLightRange.maxY();
        int lightMaxZ = terrainLightRange == null ? Integer.MIN_VALUE : terrainLightRange.maxZ();
        boolean terrainChanged = previousSections != terrain.sections();
        if (terrainChanged) {
        var delta = terrain.delta();
        boolean incremental = delta != null && delta.base() == previousSections;
        for (var s : incremental ? delta.upserts() : terrain.sections()) {
            ResidentMesh retained = resident.getAndMoveToLast(s.mesh().id);
            if(retained!=null&&retained.selectedEpoch==selectedEpoch) continue;
            if (retained == null) {
                var previous = locations.get(new MeshLocation(s.x(), s.y(), s.z(), s.mesh().layer));
                var update=terrainUpdate(s.mesh(),previous==null?null:previous.source.get(),previous!=null&&previous.baselineOverridden);
                boolean opaque=!update.geometry ? previous.opaque : MeshConverter.opaque(s.mesh(),atlas);
                retained = new ResidentMesh(s, previous, opaque);
                newResidents.add(retained);
                // A native recompile replaces content, not the section's renderer identity.
                // Stable IDs let the API reuse unchanged geometry/BLAS and upload only dirty attributes.
                if(update.geometry) {
                    transaction.upsert(MeshConverter.convert(s.mesh(), atlas, retained.id));
                    if(phase!=null) phase.meshUploads++;changed=true;
                }
                if(update.baseline) {
                    queueBaseline(s.mesh(),retained.id);
                    retained.baselineOverridden=true;
                    if(phase!=null) phase.meshBaselineUpdates++;
                }
                if (previous != null) {
                    resident.remove(previous.sourceId);
                    if(phase!=null) phase.meshReplacements++;
                }
                locations.put(retained.location, retained);
                resident.put(s.mesh().id, retained);
                if(retained.instance==null) {
                    transaction.upsert(retained.instance());if(phase!=null) phase.newInstances++;changed=true;
                }
            }
            retained.selectedEpoch=selectedEpoch;
        }
        if (incremental) {
            for (var removed : delta.removals()) {
                var retained = resident.remove(removed.mesh().id);
                // A replacement already transferred its stable API identity to the new native mesh.
                if (retained == null || retained.selectedEpoch == selectedEpoch) continue;
                transaction.removeInstance(retained.id).removeMesh(retained.id); changed = true;
                terrainReceivers.forget(retained.id);
                if (phase != null) phase.meshRemovals++;
                locations.remove(retained.location, retained);
            }
        } else {
            var expired = resident.long2ObjectEntrySet().fastIterator();
            while (expired.hasNext()) {
                ResidentMesh retained = expired.next().getValue();
                if (retained.selectedEpoch == selectedEpoch) continue;
                transaction.removeInstance(retained.id).removeMesh(retained.id); expired.remove(); changed = true;
                terrainReceivers.forget(retained.id);
                if(phase!=null) phase.meshRemovals++; locations.remove(retained.location, retained);
            }
        }
        previousSections = terrain.sections();
        }
        if (terrainChanged || previousReceivers != terrain.receivers()) {
            terrainReceivers.begin();
            for (var section : terrain.receivers()) {
                // Transparent color remains MC-owned, while its complete geometry stays secondary.
                if (section.mesh().layer.translucent()) continue;
                var retained = resident.get(section.mesh().id);
                if (retained == null || retained.location.x != section.x() || retained.location.y != section.y()
                        || retained.location.z != section.z())
                    throw new IllegalStateException("Native raster receiver has no matching committed terrain mesh");
                terrainReceivers.select(retained.id,retained.lightRange,section.visibility(),attributes);
            }
            for (var retained : newResidents) terrainReceivers.introduce(retained.id,attributes);
            terrainReceivers.finish(attributes);
            terrainLightRange = terrainReceivers.range();
            previousReceivers = terrain.receivers();
        }
        newResidents.clear();
        if (terrainLightRange != null) {
            lightMinX=terrainLightRange.minX(); lightMinY=terrainLightRange.minY(); lightMinZ=terrainLightRange.minZ();
            lightMaxX=terrainLightRange.maxX(); lightMaxY=terrainLightRange.maxY(); lightMaxZ=terrainLightRange.maxZ();
        }
        int featureVertices=0; long featureHash=1;
        double minFeatureX=Double.POSITIVE_INFINITY,minFeatureY=minFeatureX,minFeatureZ=minFeatureX;
        double maxFeatureX=Double.NEGATIVE_INFINITY,maxFeatureY=maxFeatureX,maxFeatureZ=maxFeatureX;
        int featureIndex=0;
        for(var part:featureFrame.parts()) {
            boolean receiver=(FeatureScene.roles(part)&1)!=0;
            float[] points=part.vertices().positions();
            featureVertices+=points.length/3;
            LocalBounds local=featureIndex<featureLocalBounds.size()?featureLocalBounds.get(featureIndex):null;
            if(local==null || !java.util.Arrays.equals(local.positions,points)) local=new LocalBounds(points);
            if(featureIndex<featureLocalBounds.size())featureLocalBounds.set(featureIndex,local);else featureLocalBounds.add(local);
            featureIndex++;featureHash=31*featureHash+local.hash;
            if(points.length==0)continue;
            // Conservative transformed AABB: stable ModelPart geometry costs eight corners, not all vertices.
            for(int corner=0;corner<8;corner++) {
                double vx=(corner&1)==0?local.minX:local.maxX;
                double vy=(corner&2)==0?local.minY:local.maxY;
                double vz=(corner&4)==0?local.minZ:local.maxZ;
                var t=part.transform();
                double px=featureFrame.x()+t.element(0)*vx+t.element(1)*vy+t.element(2)*vz+t.element(3);
                double py=featureFrame.y()+t.element(4)*vx+t.element(5)*vy+t.element(6)*vz+t.element(7);
                double pz=featureFrame.z()+t.element(8)*vx+t.element(9)*vy+t.element(10)*vz+t.element(11);
                minFeatureX=Math.min(minFeatureX,px); maxFeatureX=Math.max(maxFeatureX,px);
                minFeatureY=Math.min(minFeatureY,py); maxFeatureY=Math.max(maxFeatureY,py);
                minFeatureZ=Math.min(minFeatureZ,pz); maxFeatureZ=Math.max(maxFeatureZ,pz);
                int x=(int)Math.floor(px/16);
                int y=(int)Math.floor(py/16);
                int z=(int)Math.floor(pz/16);
                if (receiver) {
                    lightMinX=Math.min(lightMinX,x-1); lightMaxX=Math.max(lightMaxX,x+1);
                    lightMinY=Math.min(lightMinY,y-1); lightMaxY=Math.max(lightMaxY,y+1);
                    lightMinZ=Math.min(lightMinZ,z-1); lightMaxZ=Math.max(lightMaxZ,z+1);
                }
            }
        }
        while(featureLocalBounds.size()>featureIndex)featureLocalBounds.removeLast();
        featureBounds=featureVertices==0 ? new TerrainRenderer.FeatureBounds(0,0,0,0,0,0,0,0,0)
                : new TerrainRenderer.FeatureBounds(featureFrame.parts().size(),featureVertices,minFeatureX,minFeatureY,minFeatureZ,maxFeatureX,maxFeatureY,maxFeatureZ,featureHash);
        // Terrain and feature bounds already include the one-section native-light support.
        // Direct-only lighting needs no additional GI-bounce ring.
        receiverLightRange = new BlockLightIndex.SectionRange(lightMinX,lightMinY,lightMinZ,lightMaxX,lightMaxY,lightMaxZ);
        }
        changed |= features.synchronize(featureFrame, transaction, atlas, attributes);

        featureParts=features.count();
        changed |= atlas.publish(transaction);
        if (changed) {
            if(phase!=null) phase.sceneApplied = true;
            lastTransaction=transaction.build();

        }
        return lastTransaction;
    }

    enum TerrainUpdate {
        UNCHANGED(false,false), BASELINE(false,true), GEOMETRY(true,false), GEOMETRY_AND_BASELINE(true,true);
        final boolean geometry,baseline;
        TerrainUpdate(boolean geometry,boolean baseline){this.geometry=geometry;this.baseline=baseline;}
    }
    static TerrainUpdate terrainUpdate(TerrainMesh mesh,TerrainMesh previous,boolean baselineOverridden) {
        if(mesh.sameContent(previous))return TerrainUpdate.UNCHANGED;
        if(mesh.sameRtxptContent(previous))return TerrainUpdate.BASELINE;
        // Explicit API baselines persist across mesh upserts. Once activated,
        // replace them together with every later geometry/layout publication.
        return baselineOverridden?TerrainUpdate.GEOMETRY_AND_BASELINE:TerrainUpdate.GEOMETRY;
    }
    void queueBaseline(TerrainMesh mesh,long residentId) { baselines.add(MeshConverter.baseline(mesh,residentId)); }

    private static final class LocalBounds {
        final float[] positions;
        double minX=Double.POSITIVE_INFINITY,minY=minX,minZ=minX;
        double maxX=Double.NEGATIVE_INFINITY,maxY=maxX,maxZ=maxX;
        long hash=1;
        LocalBounds(float[] positions) {
            this.positions=positions;
            for(int i=0;i<positions.length;i+=3) {
                minX=Math.min(minX,positions[i]);maxX=Math.max(maxX,positions[i]);
                minY=Math.min(minY,positions[i+1]);maxY=Math.max(maxY,positions[i+1]);
                minZ=Math.min(minZ,positions[i+2]);maxZ=Math.max(maxZ,positions[i+2]);
                for(int axis=0;axis<3;axis++)hash=31*hash+Float.floatToIntBits(positions[i+axis]);
            }
        }
    }

    private static final class ResidentMesh {
        final long id, sourceId;
        final boolean opaque;
        final MeshLocation location;
        final WeakReference<TerrainMesh> source;
        final AffineTransform transform;
        final BlockLightIndex.SectionRange lightRange;
        SceneInstance instance;
        long selectedEpoch;
        boolean baselineOverridden;
        ResidentMesh(TerrainFrame.Section section, ResidentMesh previous, boolean opaque) {
            this.opaque=opaque;
            TerrainMesh mesh = section.mesh();
            sourceId = mesh.id; id = previous == null ? sourceId : previous.id;
            if (previous != null) baselineOverridden=previous.baselineOverridden;
            if (previous != null && previous.opaque==opaque) instance = previous.instance;
            location = new MeshLocation(section.x(), section.y(), section.z(), mesh.layer);
            transform = new AffineTransform(new float[]{1,0,0,location.x,0,1,0,location.y,0,0,1,location.z});
            source = new WeakReference<>(mesh);
            lightRange = new BlockLightIndex.SectionRange(lightSection(location.x,mesh.minX,-1),lightSection(location.y,mesh.minY,-1),
                    lightSection(location.z,mesh.minZ,-1),lightSection(location.x,mesh.maxX,1),lightSection(location.y,mesh.maxY,1),lightSection(location.z,mesh.maxZ,1));
        }
        SceneInstance instance() {
            if (instance == null) instance = SceneInstance.builder(id, id).transform(transform).build();
            return instance;
        }
    }
    private static int lightSection(int origin, float local, int margin) {
        if (!Float.isFinite(local)) return margin < 0 ? Integer.MIN_VALUE : Integer.MAX_VALUE;
        return (int)Math.clamp(Math.floor((origin + (double)local + margin * .01) / 16) + margin, Integer.MIN_VALUE, Integer.MAX_VALUE);
    }
    private record MeshLocation(int x,int y,int z,net.minecraft.client.renderer.chunk.ChunkSectionLayer layer) { }
    @Override public void close() {
        features.reset(); featureLocalBounds.clear(); attributes.clear(); baselines.clear(); attributeGeneration=0; lookupPending=true;
        atlas.close(); resident.clear(); locations.clear(); terrainReceivers.clear();newResidents.clear();
        selectionEpoch = 0; atlasRevision = -1; receiverLightRange = null; featureParts = 0;
        previousSections = previousReceivers = null; terrainLightRange = null;
        featureBounds = new TerrainRenderer.FeatureBounds(0,0,0,0,0,0,0,0,0);
    }
}

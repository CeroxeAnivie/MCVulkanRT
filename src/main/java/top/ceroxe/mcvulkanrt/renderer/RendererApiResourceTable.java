package top.ceroxe.mcvulkanrt.renderer;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.List;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceDescriptor;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.mcvulkanrt.semantic.SemanticFormat;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureAspect;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureDimension;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureViewDimension;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame;
import top.ceroxe.rt.renderer.api.BufferResource;
import top.ceroxe.rt.renderer.api.BufferUsage;
import top.ceroxe.rt.renderer.api.RenderResource;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.ResourceGenerationKey;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.SamplerState;
import top.ceroxe.rt.renderer.api.TextureAspect;
import top.ceroxe.rt.renderer.api.TextureDimension;
import top.ceroxe.rt.renderer.api.TextureFormat;
import top.ceroxe.rt.renderer.api.TextureResource;
import top.ceroxe.rt.renderer.api.TextureSubresourceRange;
import top.ceroxe.rt.renderer.api.TextureUsage;
import top.ceroxe.rt.renderer.api.TextureView;
import top.ceroxe.rt.renderer.api.TextureViewDimension;

/**
 * Stable identity/version projection for the public RendererAPI resource model.
 *
 * <p>The table is deliberately independent of draw calls. A semantic resource receives one API
 * identity and one immutable API storage generation. Content mutations deliberately do not create
     * new {@link ResourceVersion} values; 3.1.4 tracks those through command submission evidence.
 * Views and samplers are reconstructed from descriptors, never from wrapper identity.</p>
 */
public final class RendererApiResourceTable {
    /** Internal marker for a descriptor inferred from an exact package binding envelope. */
    static final long INFERRED_BUFFER_BIT = 1L << 62;
    private final int maximumResources;
    private final Map<SemanticResourceId, Entry> entries = new HashMap<>();
    private final Map<SemanticResourceId, RenderResource> changed = new HashMap<>();
    private final Map<SemanticResourceId, ResourceGenerationKey> changedRetirements = new HashMap<>();
    /** Generations acknowledged by this G3 RendererAPI session, not merely seen by G2. */
    private final Set<ResourceGenerationKey> publishedGenerations = new HashSet<>();

    public RendererApiResourceTable(int maximumResources) {
        if (maximumResources <= 0) throw new IllegalArgumentException("maximumResources must be positive");
        this.maximumResources = maximumResources;
    }

    /**
     * Builds the backend projection from one sealed semantic resource snapshot.  The semantic
     * package owns identity, descriptor, and content-version facts; this method is the only place
     * where a backend is allowed to choose its API representation and it does so in dependency
     * order so a texture view can never be guessed before its parent storage exists.
     */
    public static RendererApiResourceTable fromSemanticSnapshots(
            Map<SemanticResourceId, SemanticWorldFrame.ResourceFact> snapshots, int maximumResources) {
        Objects.requireNonNull(snapshots, "snapshots");
        RendererApiResourceTable result = new RendererApiResourceTable(maximumResources);
        List<SemanticWorldFrame.ResourceFact> values = List.copyOf(snapshots.values());
        for (SemanticWorldFrame.ResourceFact snapshot : values) {
            if (snapshot.descriptor() instanceof SemanticResourceDescriptor.Buffer
                    || snapshot.descriptor() instanceof SemanticResourceDescriptor.Texture) {
                result.register(snapshot.id(), snapshot.descriptor());
            }
        }
        for (SemanticWorldFrame.ResourceFact snapshot : values) {
            if (snapshot.descriptor() instanceof SemanticResourceDescriptor.TextureView) {
                result.register(snapshot.id(), snapshot.descriptor());
            }
        }
        for (SemanticWorldFrame.ResourceFact snapshot : values) {
            if (!(snapshot.descriptor() instanceof SemanticResourceDescriptor.Buffer
                    || snapshot.descriptor() instanceof SemanticResourceDescriptor.Texture
                    || snapshot.descriptor() instanceof SemanticResourceDescriptor.TextureView)) {
                result.register(snapshot.id(), snapshot.descriptor());
            }
        }
        for (SemanticWorldFrame.ResourceFact snapshot : values) {
            if (snapshot.contentVersion() >= 0L && isStorage(snapshot.descriptor())) {
                result.observeContentVersion(snapshot.id(), snapshot.contentVersion());
            }
        }
        return result;
    }

    /**
     * Merges resource facts from a later sealed package into the persistent worker table.
     *
     * <p>G2 packages are bounded submission intervals, so a world package is not required to
     * repeat every resource creation that happened before it.  The backend must retain those
     * already-published API handles while applying only new descriptors and monotonic content
     * revisions from the current package.</p>
     */
    public synchronized void mergeSemanticSnapshots(
            Map<SemanticResourceId, SemanticWorldFrame.ResourceFact> snapshots) {
        Objects.requireNonNull(snapshots, "snapshots");
        // Package maps are immutable but intentionally not ordered. Register storage before
        // views so a legal package cannot fail merely because HashMap iteration returned a view
        // before its parent texture.
        for (SemanticWorldFrame.ResourceFact snapshot : snapshots.values()) {
            if (snapshot != null && (snapshot.descriptor() instanceof SemanticResourceDescriptor.Buffer
                    || snapshot.descriptor() instanceof SemanticResourceDescriptor.Texture)) {
                mergeSemanticSnapshot(snapshot);
            }
        }
        for (SemanticWorldFrame.ResourceFact snapshot : snapshots.values()) {
            if (snapshot != null && snapshot.descriptor() instanceof SemanticResourceDescriptor.TextureView) {
                mergeSemanticSnapshot(snapshot);
            }
        }
        for (SemanticWorldFrame.ResourceFact snapshot : snapshots.values()) {
            if (snapshot != null && !(snapshot.descriptor() instanceof SemanticResourceDescriptor.Buffer
                    || snapshot.descriptor() instanceof SemanticResourceDescriptor.Texture
                    || snapshot.descriptor() instanceof SemanticResourceDescriptor.TextureView)) {
                mergeSemanticSnapshot(snapshot);
            }
        }
        for (SemanticWorldFrame.ResourceFact snapshot : snapshots.values()) {
            Objects.requireNonNull(snapshot, "resource fact");
            if (snapshot.contentVersion() < 0L || !isStorage(snapshot.descriptor())) continue;
            if (snapshot.contentVersion() >= contentVersion(snapshot.id())) {
                observeContentVersion(snapshot.id(), snapshot.contentVersion());
            }
        }
    }

    private static boolean isStorage(SemanticResourceDescriptor descriptor) {
        return descriptor instanceof SemanticResourceDescriptor.Buffer
                || descriptor instanceof SemanticResourceDescriptor.Texture;
    }

    private void mergeSemanticSnapshot(SemanticWorldFrame.ResourceFact snapshot) {
        Objects.requireNonNull(snapshot, "resource fact");
        Entry existing = entries.get(snapshot.id());
        if (existing == null) {
            register(snapshot.id(), snapshot.descriptor());
            return;
        }
        if (existing.descriptor.equals(snapshot.descriptor())) return;
        if (changedRetirements.containsKey(snapshot.id())) {
            // One logical id can carry only one pending retirement envelope. Accepting another
            // replacement here would overwrite the first generation and leak its API storage.
            throw new IllegalStateException("resource generation replacement is awaiting retirement: " + snapshot.id());
        }
        if (existing.descriptor instanceof SemanticResourceDescriptor.Texture
                && existing.dependentViews != 0) {
            throw new IllegalStateException("texture generation cannot change while views are active: " + snapshot.id());
        }
        boolean oldStorage = existing.descriptor instanceof SemanticResourceDescriptor.Buffer
                || existing.descriptor instanceof SemanticResourceDescriptor.Texture;
        boolean newStorage = snapshot.descriptor() instanceof SemanticResourceDescriptor.Buffer
                || snapshot.descriptor() instanceof SemanticResourceDescriptor.Texture;
        if (oldStorage && newStorage && existing.descriptor.getClass() == snapshot.descriptor().getClass()) {
            SemanticResourceDescriptor replacement = snapshot.descriptor();
            if (existing.descriptor instanceof SemanticResourceDescriptor.Buffer oldBuffer
                    && replacement instanceof SemanticResourceDescriptor.Buffer newBuffer) {
                boolean oldInferred = (oldBuffer.usageBits() & INFERRED_BUFFER_BIT) != 0L;
                boolean newInferred = (newBuffer.usageBits() & INFERRED_BUFFER_BIT) != 0L;
                long size = Math.max(oldBuffer.byteSize(), newBuffer.byteSize());
                long usage = oldBuffer.usageBits() | newBuffer.usageBits();
                if (!oldInferred && newInferred) usage &= ~INFERRED_BUFFER_BIT;
                replacement = new SemanticResourceDescriptor.Buffer(usage, size);
            }
            long oldVersion = existing.version;
            existing.version = Math.addExact(oldVersion, 1L);
            existing.descriptor = replacement;
            existing.resource = null;
            existing.textureView = null;
            // Descriptor replacement is a new API generation. The old generation may not have
            // reached the renderer yet, so the public API's idempotent retirement behavior is
            // deliberately used; if it did reach the renderer, this retires it exactly.
            ResourceGenerationKey oldGeneration = new ResourceGenerationKey(
                    new RenderResourceId(snapshot.id().value()), new ResourceVersion(oldVersion));
            if (publishedGenerations.contains(oldGeneration)) {
                changedRetirements.putIfAbsent(snapshot.id(), oldGeneration);
            }
            changed.put(snapshot.id(), resource(snapshot.id(), existing));
            return;
        }
        throw new IllegalStateException("resource descriptor changed for stable id: " + snapshot.id());
    }

    public synchronized void register(SemanticResourceId id, SemanticResourceDescriptor descriptor) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(descriptor, "descriptor");
        if (entries.containsKey(id)) throw new IllegalStateException("Renderer resource already registered: " + id);
        if (entries.size() >= maximumResources) throw new IllegalStateException("Renderer resource capacity exceeded");
        if (descriptor instanceof SemanticResourceDescriptor.TextureView view) {
            Entry texture = entries.get(view.texture());
            if (texture == null || texture.sourceClosed) {
                throw new IllegalStateException("Texture view registered before its texture: " + id);
            }
            if (!view.executable()) {
                throw new IllegalStateException("Texture view registration lacks captured shape, aspect, or range: " + id);
            }
            texture.dependentViews = Math.incrementExact(texture.dependentViews);
        }
        entries.put(id, new Entry(descriptor, ResourceVersion.initial().value()));
        if (descriptor instanceof SemanticResourceDescriptor.Buffer || descriptor instanceof SemanticResourceDescriptor.Texture) {
            changed.put(id, resource(id));
        }
    }

    /** Observes source content without manufacturing a new API storage generation. */
    public synchronized void observeContentVersion(SemanticResourceId id, long version) {
        if (version < 0L) throw new IllegalArgumentException("content version must be non-negative");
        Entry entry = require(id);
        if (entry.descriptor instanceof SemanticResourceDescriptor.TextureView view) {
            observeContentVersion(view.texture(), version);
            return;
        }
        if (!(entry.descriptor instanceof SemanticResourceDescriptor.Buffer
                || entry.descriptor instanceof SemanticResourceDescriptor.Texture)) {
            throw new IllegalArgumentException("Only storage resources have content versions: " + id);
        }
        if (version < entry.contentVersion) throw new IllegalStateException("Content version regressed: " + id);
        entry.contentVersion = version;
    }

    public synchronized RenderResource resource(SemanticResourceId id) {
        Entry entry = require(id);
        if (entry.descriptor instanceof SemanticResourceDescriptor.Buffer
                || entry.descriptor instanceof SemanticResourceDescriptor.Texture) {
            return resource(id, entry);
        }
        throw new IllegalArgumentException("Resource has no direct API resource: " + id);
    }

    public synchronized BufferResource buffer(SemanticResourceId id) {
        RenderResource resource = resource(id);
        if (!(resource instanceof BufferResource buffer)) throw new IllegalArgumentException("Not a buffer: " + id);
        return buffer;
    }

    public synchronized TextureResource texture(SemanticResourceId id) {
        RenderResource resource = resource(id);
        if (!(resource instanceof TextureResource texture)) throw new IllegalArgumentException("Not a texture: " + id);
        return texture;
    }

    public synchronized TextureView textureView(SemanticResourceId id) {
        Entry entry = require(id);
        if (!(entry.descriptor instanceof SemanticResourceDescriptor.TextureView view)) {
            throw new IllegalArgumentException("Not a texture view: " + id);
        }
        TextureView cached = entry.textureView;
        if (cached != null) return cached;
        SemanticResourceDescriptor.Texture texture = textureDescriptor(view.texture());
        TextureResource apiTexture = texture(view.texture());
        if (!view.executable()) {
            throw new IllegalStateException("Texture view is missing captured shape, aspect, or layer range: " + id);
        }
        TextureAspect aspect = viewAspect(view.aspect(), id);
        TextureSubresourceRange range = new TextureSubresourceRange(aspect, view.baseMipLevel(), view.mipLevels(),
                view.baseArrayLayer(), view.arrayLayerCount());
        TextureViewDimension dimension = viewDimension(view.dimension(), id);
        cached = new TextureView(apiTexture, dimension, range);
        entry.textureView = cached;
        return cached;
    }

    public synchronized SamplerState sampler(SemanticResourceId id) {
        Entry entry = require(id);
        if (!(entry.descriptor instanceof SemanticResourceDescriptor.Sampler sampler)) {
            throw new IllegalArgumentException("Not a sampler: " + id);
        }
        SamplerState cached = entry.sampler;
        if (cached != null) return cached;
        SamplerState.Filter min = sampler.minFilter() == SemanticResourceDescriptor.FilterMode.LINEAR
                ? SamplerState.Filter.LINEAR : SamplerState.Filter.NEAREST;
        SamplerState.Filter mag = sampler.magFilter() == SemanticResourceDescriptor.FilterMode.LINEAR
                ? SamplerState.Filter.LINEAR : SamplerState.Filter.NEAREST;
        SamplerState.AddressMode u = sampler.addressU() == SemanticResourceDescriptor.AddressMode.REPEAT
                ? SamplerState.AddressMode.REPEAT : SamplerState.AddressMode.CLAMP_TO_EDGE;
        SamplerState.AddressMode v = sampler.addressV() == SemanticResourceDescriptor.AddressMode.REPEAT
                ? SamplerState.AddressMode.REPEAT : SamplerState.AddressMode.CLAMP_TO_EDGE;
        SamplerState.Builder builder = SamplerState.builder().addressModes(u, v, SamplerState.AddressMode.CLAMP_TO_EDGE)
                .minFilter(min).magFilter(mag).maximumAnisotropy(sampler.maxAnisotropy());
        sampler.maxLod().ifPresent(value -> builder.lodClamp(0.0f, (float)value));
        cached = builder.build();
        entry.sampler = cached;
        return cached;
    }

    public synchronized Map<SemanticResourceId, RenderResource> drainChangedResources() {
        Map<SemanticResourceId, RenderResource> result = Map.copyOf(changed);
        changed.clear();
        return result;
    }

    public synchronized Map<SemanticResourceId, RenderResource> changedResources() {
        return Map.copyOf(changed);
    }

    public synchronized Map<SemanticResourceId, ResourceGenerationKey> changedRetirements() {
        return Map.copyOf(changedRetirements);
    }

    public synchronized void acknowledgeChangedResources() {
        changed.clear();
    }

    /**
     * Acknowledges exactly the storage handles included in one submitted batch. A later frame may
     * already have published a different batch; identity-based removal prevents that newer batch
     * from being cleared when an older worker result arrives.
     */
    public synchronized void acknowledgeChangedResources(Map<SemanticResourceId, RenderResource> batch) {
        Objects.requireNonNull(batch, "batch");
        for (Map.Entry<SemanticResourceId, RenderResource> entry : batch.entrySet()) {
            if (changed.remove(entry.getKey(), entry.getValue())) {
                publishedGenerations.add(ResourceGenerationKey.of(entry.getValue()));
            }
        }
    }

    public synchronized void acknowledgeChangedRetirements(
            Map<SemanticResourceId, ResourceGenerationKey> batch) {
        Objects.requireNonNull(batch, "batch");
        for (Map.Entry<SemanticResourceId, ResourceGenerationKey> entry : batch.entrySet()) {
            if (changedRetirements.remove(entry.getKey(), entry.getValue())) {
                publishedGenerations.remove(entry.getValue());
            }
        }
    }

    public synchronized long version(SemanticResourceId id) {
        return require(id).version;
    }

    /**
     * Returns the last captured content version without manufacturing a storage generation.
     * A negative value means that no byte version has been observed yet; RT geometry admission
     * must reject that state instead of building an AS from an unknown buffer.
     */
    public synchronized long contentVersion(SemanticResourceId id) {
        Entry entry = require(id);
        if (entry.descriptor instanceof SemanticResourceDescriptor.TextureView view) {
            return contentVersion(view.texture());
        }
        return entry.contentVersion;
    }

    /** Returns the exact storage generation used by a command. */
    public synchronized ResourceGenerationKey generation(SemanticResourceId id) {
        return ResourceGenerationKey.of(resource(id));
    }

    public synchronized SemanticResourceDescriptor descriptor(SemanticResourceId id) {
        return require(id).descriptor;
    }

    /** Returns an immutable semantic view of resources already published to this runtime. */
    synchronized Map<SemanticResourceId, SemanticWorldFrame.ResourceFact> semanticSnapshots() {
        Map<SemanticResourceId, SemanticWorldFrame.ResourceFact> result = new HashMap<>();
        for (Map.Entry<SemanticResourceId, Entry> entry : entries.entrySet()) {
            result.put(entry.getKey(), new SemanticWorldFrame.ResourceFact(entry.getKey(), entry.getValue().descriptor,
                    entry.getValue().contentVersion));
        }
        return Map.copyOf(result);
    }

    /**
     * Closes one logical resource after its GPU use is known to be idle. The returned generation
     * is present only when a storage resource became physically removable; views never own an API
     * generation and can therefore return the parent generation when they release its last hold.
     */
    public synchronized Optional<ResourceGenerationKey> close(SemanticResourceId id) {
        Objects.requireNonNull(id, "id");
        Entry entry = entries.get(id);
        if (entry == null) {
            throw new IllegalStateException("Renderer resource is not registered: " + id);
        }
        if (entry.descriptor instanceof SemanticResourceDescriptor.TextureView view) {
            entries.remove(id);
            changed.remove(id);
            Entry parent = entries.get(view.texture());
            if (parent == null || parent.dependentViews <= 0) {
                throw new IllegalStateException("Texture-view dependency accounting underflow: " + id);
            }
            --parent.dependentViews;
            if (parent.sourceClosed && parent.dependentViews == 0) {
                ResourceGenerationKey generation = ResourceGenerationKey.of(resource(view.texture(), parent));
                entries.remove(view.texture());
                changed.remove(view.texture());
                scheduleRetirement(view.texture(), generation);
                return Optional.of(generation);
            }
            return Optional.empty();
        }
        // Synchronization/query/sampler descriptors are captured for semantic completeness but
        // have no RendererAPI storage generation. Remove their bounded identity without trying
        // to manufacture a buffer or texture retirement.
        if (!(entry.descriptor instanceof SemanticResourceDescriptor.Buffer
                || entry.descriptor instanceof SemanticResourceDescriptor.Texture)) {
            entries.remove(id);
            changed.remove(id);
            return Optional.empty();
        }
        entry.sourceClosed = true;
        changed.remove(id);
        if (entry.dependentViews != 0) return Optional.empty();
        ResourceGenerationKey generation = ResourceGenerationKey.of(resource(id, entry));
        entries.remove(id);
        scheduleRetirement(id, generation);
        return Optional.of(generation);
    }

    /** Closes a resource if it is still resident; package retirement is idempotent for dropped work. */
    public synchronized Optional<ResourceGenerationKey> closeIfPresent(SemanticResourceId id) {
        Objects.requireNonNull(id, "id");
        return entries.containsKey(id) ? close(id) : Optional.empty();
    }

    private void scheduleRetirement(SemanticResourceId id, ResourceGenerationKey generation) {
        if (publishedGenerations.contains(generation)) {
            changedRetirements.putIfAbsent(id, generation);
        }
    }

    public synchronized int size() {
        return entries.size();
    }

    /** Maximum logical resources accepted by this table. */
    public int maximumResources() {
        return maximumResources;
    }

    /**
     * Creates an isolated worker table for one captured frame. API resource objects are immutable
     * handles and are shared; descriptor/version metadata is copied, so the Render thread can
     * continue mutating its live table without changing the frame being assembled by the worker.
     */
    public synchronized RendererApiResourceTable snapshotFor(Set<SemanticResourceId> requested) {
        Objects.requireNonNull(requested, "requested");
        HashSet<SemanticResourceId> selected = new HashSet<>();
        for (SemanticResourceId id : requested) {
            if (id == null) throw new NullPointerException("requested resource");
            selected.add(id);
            Entry entry = entries.get(id);
            if (entry != null && entry.descriptor instanceof SemanticResourceDescriptor.TextureView view) {
                selected.add(view.texture());
            }
        }
        RendererApiResourceTable result = new RendererApiResourceTable(maximumResources);
        for (SemanticResourceId id : selected) {
            Entry entry = entries.get(id);
            if (entry == null) throw new IllegalStateException("Renderer resource is not registered: " + id);
            result.entries.put(id, entry.copy());
        }
        return result;
    }

    /** Copies all current resource metadata for providers with persistent non-Minecraft bindings. */
    public synchronized RendererApiResourceTable snapshotAll() {
        RendererApiResourceTable result = new RendererApiResourceTable(maximumResources);
        for (Map.Entry<SemanticResourceId, Entry> entry : entries.entrySet()) {
            result.entries.put(entry.getKey(), entry.getValue().copy());
        }
        result.changed.putAll(changed);
        result.changedRetirements.putAll(changedRetirements);
        result.publishedGenerations.addAll(publishedGenerations);
        return result;
    }

    /** Replaces a worker table with one isolated frame snapshot without changing its identity. */
    synchronized void replaceWith(RendererApiResourceTable snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        if (snapshot.maximumResources != maximumResources) {
            throw new IllegalArgumentException("resource table capacity changed across renderer frames");
        }
        synchronized (snapshot) {
            entries.clear();
            changed.clear();
            changedRetirements.clear();
            publishedGenerations.clear();
            for (Map.Entry<SemanticResourceId, Entry> entry : snapshot.entries.entrySet()) {
                entries.put(entry.getKey(), entry.getValue().copy());
            }
            changed.putAll(snapshot.changed);
            changedRetirements.putAll(snapshot.changedRetirements);
            publishedGenerations.addAll(snapshot.publishedGenerations);
        }
    }

    private RenderResource resource(SemanticResourceId id, Entry entry) {
        RenderResource cached = entry.resource;
        if (cached != null) return cached;
        SemanticResourceDescriptor descriptor = entry.descriptor;
        ResourceVersion version = new ResourceVersion(entry.version);
        RenderResource result;
        if (descriptor instanceof SemanticResourceDescriptor.Buffer buffer) {
            result = new BufferResource(new RenderResourceId(id.value()), version, buffer.byteSize(),
                    bufferUsage(buffer.usageBits()));
        } else if (descriptor instanceof SemanticResourceDescriptor.Texture texture) {
            TextureFormat format = requireApiTextureFormat(texture.format());
            TextureDimension dimension = switch (texture.dimension()) {
                case TEXTURE_1D -> TextureDimension.TEXTURE_1D;
                case TEXTURE_2D -> TextureDimension.TEXTURE_2D;
                case TEXTURE_3D -> TextureDimension.TEXTURE_3D;
            };
            Set<TextureUsage> usage = textureUsage(texture.usageBits(), texture.format().aspect());
            result = new TextureResource(new RenderResourceId(id.value()), version, dimension, texture.width(),
                    texture.height(), texture.depth(), texture.mipLevels(), texture.layers(), texture.sampleCount(),
                    format, usage);
        } else {
            throw new IllegalArgumentException("Resource has no direct API resource: " + id);
        }
        entry.resource = result;
        return result;
    }

    /** Stage-2 package projection accepts only formats represented by RTAPI 3.1.14. */
    private static TextureFormat requireApiTextureFormat(SemanticFormat format) {
        Objects.requireNonNull(format, "format");
        try {
            return TextureFormat.valueOf(format.name());
        } catch (IllegalArgumentException unsupported) {
            throw new IllegalArgumentException("RTAPI 3.1.14 has no exact texture format for " + format,
                    unsupported);
        }
    }

    private SemanticResourceDescriptor.Texture textureDescriptor(SemanticResourceId id) {
        Entry entry = require(id);
        if (!(entry.descriptor instanceof SemanticResourceDescriptor.Texture texture)) {
            throw new IllegalArgumentException("Texture view references a non-texture: " + id);
        }
        return texture;
    }

    private Entry require(SemanticResourceId id) {
        Entry entry = entries.get(Objects.requireNonNull(id, "id"));
        if (entry == null) throw new IllegalStateException("Renderer resource is not registered: " + id);
        return entry;
    }

    private static Set<BufferUsage> bufferUsage(long bits) {
        EnumSet<BufferUsage> usage = EnumSet.noneOf(BufferUsage.class);
        // OpenGL permits storage updates and copies independently of the usage hint supplied at
        // object creation.  The captured stream therefore cannot treat the hint as an exhaustive
        // capability declaration: a later glBufferSubData/glCopyBufferSubData callback is still
        // authoritative.  Advertise both transfer directions on every captured buffer so the
        // generic command validator can represent the observed terminal transaction without
        // inventing a second resource or dropping the write.
        usage.add(BufferUsage.COPY_DESTINATION);
        usage.add(BufferUsage.COPY_SOURCE);
        if ((bits & 8L) != 0L) usage.add(BufferUsage.COPY_DESTINATION);
        if ((bits & 16L) != 0L) usage.add(BufferUsage.COPY_SOURCE);
        boolean vertex = (bits & 32L) != 0L;
        boolean index = (bits & 64L) != 0L;
        if (vertex) {
            usage.add(BufferUsage.VERTEX);
            // The closest-hit ABI reads the exact captured position slice through a storage
            // descriptor. This is an additional access role on the same backing allocation; it
            // does not create a second buffer or copy any captured bytes.
            usage.add(BufferUsage.STORAGE_READ);
        }
        if (index) {
            usage.add(BufferUsage.INDEX);
            usage.add(BufferUsage.STORAGE_READ);
        }
        // The captured object was already created for vertex/index consumption.  Publishing
        // the additional generic AS-input role once at descriptor creation costs no per-frame
        // work and is required before a later BLAS build may legally reference the same bytes.
        if (vertex || index) usage.add(BufferUsage.ACCELERATION_STRUCTURE_BUILD_INPUT);
        if ((bits & 128L) != 0L || (bits & 256L) != 0L) {
            usage.add(BufferUsage.UNIFORM);
            // The explicit RT ABI reads captured UBO and texel-buffer bytes
            // through read-only storage descriptors. This is another legal
            // access role for the same immutable API allocation, not a copy or
            // a reinterpretation of its contents.
            usage.add(BufferUsage.STORAGE_READ);
        }
        if ((bits & 512L) != 0L) usage.add(BufferUsage.INDIRECT);
        return Set.copyOf(usage);
    }

    private static Set<TextureUsage> textureUsage(long bits, SemanticFormat.Aspect aspect) {
        EnumSet<TextureUsage> usage = EnumSet.noneOf(TextureUsage.class);
        // As with buffers, OpenGL texture storage can be uploaded or copied after creation even
        // when the original usage hint omitted a transfer bit.  Keeping both transfer roles in
        // the platform-neutral resource projection is the only lossless representation of that
        // command stream; it changes no texel, sampler, attachment, or shader state.
        usage.add(TextureUsage.COPY_DESTINATION);
        usage.add(TextureUsage.COPY_SOURCE);
        if ((bits & 1L) != 0L) usage.add(TextureUsage.COPY_DESTINATION);
        if ((bits & 2L) != 0L) usage.add(TextureUsage.COPY_SOURCE);
        if ((bits & 4L) != 0L) usage.add(TextureUsage.SAMPLED);
        if ((bits & 8L) != 0L) usage.add(aspect == SemanticFormat.Aspect.COLOR
                ? TextureUsage.COLOR_ATTACHMENT : TextureUsage.DEPTH_STENCIL_ATTACHMENT);
        if ((bits & 16L) != 0L) usage.add(TextureUsage.STORAGE_READ_WRITE);
        if ((bits & 32L) != 0L) usage.add(TextureUsage.STORAGE_READ);
        return Set.copyOf(usage);
    }

    private static TextureAspect viewAspect(SemanticTextureAspect aspect, SemanticResourceId id) {
        return switch (aspect) {
            case COLOR -> TextureAspect.COLOR;
            case DEPTH -> TextureAspect.DEPTH;
            case STENCIL -> TextureAspect.STENCIL;
            case DEPTH_STENCIL, UNSPECIFIED -> throw new IllegalStateException(
                    "RendererAPI requires one explicit texture-view aspect: " + id);
        };
    }

    private static TextureViewDimension viewDimension(SemanticTextureViewDimension dimension, SemanticResourceId id) {
        return switch (dimension) {
            case TEXTURE_1D -> TextureViewDimension.TEXTURE_1D;
            case TEXTURE_1D_ARRAY -> TextureViewDimension.TEXTURE_1D_ARRAY;
            case TEXTURE_2D -> TextureViewDimension.TEXTURE_2D;
            case TEXTURE_2D_ARRAY -> TextureViewDimension.TEXTURE_2D_ARRAY;
            case TEXTURE_2D_MULTISAMPLED -> TextureViewDimension.TEXTURE_2D_MULTISAMPLED;
            case TEXTURE_2D_MULTISAMPLED_ARRAY -> TextureViewDimension.TEXTURE_2D_MULTISAMPLED_ARRAY;
            case TEXTURE_3D -> TextureViewDimension.TEXTURE_3D;
            case CUBE -> TextureViewDimension.CUBE;
            case CUBE_ARRAY -> TextureViewDimension.CUBE_ARRAY;
            case UNSPECIFIED -> throw new IllegalStateException(
                    "Texture view dimension was not captured: " + id);
        };
    }

    private static final class Entry {
        private SemanticResourceDescriptor descriptor;
        private long version;
        private RenderResource resource;
        private TextureView textureView;
        private SamplerState sampler;
        private int dependentViews;
        private boolean sourceClosed;
        private long contentVersion = -1L;

        private Entry(SemanticResourceDescriptor descriptor, long version) {
            this.descriptor = descriptor;
            this.version = version;
        }

        private Entry copy() {
            Entry copy = new Entry(descriptor, version);
            copy.resource = resource;
            copy.textureView = textureView;
            copy.sampler = sampler;
            copy.dependentViews = dependentViews;
            copy.sourceClosed = sourceClosed;
            copy.contentVersion = contentVersion;
            return copy;
        }
    }
}

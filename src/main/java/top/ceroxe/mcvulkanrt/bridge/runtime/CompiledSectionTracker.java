package top.ceroxe.mcvulkanrt.bridge.runtime;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.ArrayList;
import java.util.List;

/**
 * Owns stable section asset identities and rejects late asynchronous compiler generations.
 *
 * <p>The caller obtains a generation before scheduling Minecraft compilation and must attach it
 * to the immutable result. Completion order is irrelevant: only the latest requested generation
 * may mutate the scene. World reset clears coordinate ownership and advances an epoch so an old
 * worker cannot become current merely because the same section coordinates are loaded again.</p>
 */
public final class CompiledSectionTracker {
    private final SceneAssetIdAllocator ids;
    private final Map<SectionCoordinate, Entry> entries = new HashMap<>();
    private long epoch = 1L;

    public CompiledSectionTracker(SceneAssetIdAllocator ids) {
        this.ids = Objects.requireNonNull(ids, "ids");
    }

    public synchronized Ticket request(int sectionX, int sectionY, int sectionZ) {
        SectionCoordinate coordinate = new SectionCoordinate(sectionX, sectionY, sectionZ);
        Entry current = entries.get(coordinate);
        long generation = current == null ? 1L : next(current.requestedGeneration, "section generation");
        Entry next = current == null
                ? new Entry(
                        ids.next(SceneAssetIdAllocator.Domain.SECTION_MESH),
                        ids.next(SceneAssetIdAllocator.Domain.SECTION_INSTANCE),
                        generation,
                        0L,
                        false,
                        Float.floatToIntBits(1.0F)
                )
                : current.withRequestedGeneration(generation);
        entries.put(coordinate, next);
        return new Ticket(coordinate, epoch, generation);
    }

    public synchronized Admission complete(Ticket ticket, CompiledSectionFacts facts) {
        Ticket checkedTicket = Objects.requireNonNull(ticket, "ticket");
        CompiledSectionFacts checkedFacts = Objects.requireNonNull(facts, "facts");
        if (!checkedTicket.coordinate.matches(checkedFacts)) {
            throw new IllegalArgumentException("compiled facts do not match their section ticket");
        }
        Entry current = entries.get(checkedTicket.coordinate);
        if (checkedTicket.epoch != epoch || current == null
                || checkedTicket.generation != current.requestedGeneration
                || checkedFacts.sourceGeneration() != checkedTicket.generation) {
            return Admission.stale(checkedTicket.coordinate);
        }
        Entry accepted = current.withAcceptedGeneration(
                checkedTicket.generation,
                checkedFacts.hasGeometry()
        );
        entries.put(checkedTicket.coordinate, accepted);
        return new Admission(
                checkedFacts.hasGeometry() ? Outcome.UPSERT : Outcome.REMOVE,
                checkedTicket.coordinate,
                current.meshId,
                current.instanceId,
                checkedFacts,
                Float.intBitsToFloat(accepted.surfaceVisibilityBits)
        );
    }

    /** Cheap pre-decode rejection for cancelled, superseded, or previous-world compiler work. */
    public synchronized boolean isCurrent(Ticket ticket) {
        Ticket checked = Objects.requireNonNull(ticket, "ticket");
        Entry current = entries.get(checked.coordinate);
        return checked.epoch == epoch
                && current != null
                && checked.generation == current.requestedGeneration;
    }

    public synchronized void resetWorld() {
        entries.clear();
        epoch = next(epoch, "world epoch");
    }

    /**
     * Produces a sparse appearance update only for an accepted resident section whose exact
     * scalar changed. Compiler generations remain the sole owners of mesh and instance identity;
     * a visibility observation can never resurrect an empty, retired, or stale section.
     */
    public synchronized VisibilityUpdate observeVisibility(
            int sectionX,
            int sectionY,
            int sectionZ,
            float surfaceVisibility
    ) {
        if (!Float.isFinite(surfaceVisibility)
                || surfaceVisibility < 0.0F || surfaceVisibility > 1.0F) {
            throw new IllegalArgumentException("surfaceVisibility must be finite and within [0, 1]");
        }
        SectionCoordinate coordinate = new SectionCoordinate(sectionX, sectionY, sectionZ);
        Entry current = entries.get(coordinate);
        if (current == null || !current.hasGeometry) {
            return null;
        }
        float canonicalVisibility = surfaceVisibility == 0.0F ? 0.0F : surfaceVisibility;
        int bits = Float.floatToIntBits(canonicalVisibility);
        if (bits == current.surfaceVisibilityBits) {
            return null;
        }
        entries.put(coordinate, current.withSurfaceVisibilityBits(bits));
        return new VisibilityUpdate(
                coordinate,
                current.meshId,
                current.instanceId,
                canonicalVisibility
        );
    }

    /** Retires every generation owned by one authoritatively unloaded Minecraft chunk column. */
    public synchronized List<Retirement> retireChunk(int chunkX, int chunkZ) {
        ArrayList<Retirement> retired = new ArrayList<>();
        var iterator = entries.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            SectionCoordinate coordinate = entry.getKey();
            if (coordinate.x != chunkX || coordinate.z != chunkZ) {
                continue;
            }
            Entry value = entry.getValue();
            iterator.remove();
            if (value.acceptedGeneration > 0L) {
                retired.add(new Retirement(coordinate, value.meshId, value.instanceId));
            }
        }
        return List.copyOf(retired);
    }

    public synchronized int trackedSections() {
        return entries.size();
    }

    private static long next(long value, String name) {
        if (value == Long.MAX_VALUE) {
            throw new IllegalStateException(name + " exhausted");
        }
        return value + 1L;
    }

    public enum Outcome { UPSERT, REMOVE, STALE }

    public record SectionCoordinate(int x, int y, int z) {
        boolean matches(CompiledSectionFacts facts) {
            return x == facts.sectionX() && y == facts.sectionY() && z == facts.sectionZ();
        }
    }

    public record Ticket(SectionCoordinate coordinate, long epoch, long generation) {
        public Ticket {
            coordinate = Objects.requireNonNull(coordinate, "coordinate");
            if (epoch <= 0L || generation <= 0L) {
                throw new IllegalArgumentException("ticket clocks must be positive");
            }
        }
    }

    public record Admission(
            Outcome outcome,
            SectionCoordinate coordinate,
            long meshId,
            long instanceId,
            CompiledSectionFacts facts,
            float surfaceVisibility
    ) {
        public Admission {
            outcome = Objects.requireNonNull(outcome, "outcome");
            coordinate = Objects.requireNonNull(coordinate, "coordinate");
            if (outcome != Outcome.STALE && (meshId < 0L || instanceId < 0L || facts == null)) {
                throw new IllegalArgumentException("accepted admission requires identities and facts");
            }
            if (!Float.isFinite(surfaceVisibility)
                    || surfaceVisibility < 0.0F || surfaceVisibility > 1.0F) {
                throw new IllegalArgumentException("admission surface visibility is invalid");
            }
        }

        static Admission stale(SectionCoordinate coordinate) {
            return new Admission(Outcome.STALE, coordinate, -1L, -1L, null, 1.0F);
        }
    }

    public record VisibilityUpdate(
            SectionCoordinate coordinate,
            long meshId,
            long instanceId,
            float surfaceVisibility
    ) {
        public VisibilityUpdate {
            coordinate = Objects.requireNonNull(coordinate, "coordinate");
            if (meshId < 0L || instanceId < 0L
                    || !Float.isFinite(surfaceVisibility)
                    || surfaceVisibility < 0.0F || surfaceVisibility > 1.0F) {
                throw new IllegalArgumentException("section visibility update is invalid");
            }
        }
    }

    public record Retirement(SectionCoordinate coordinate, long meshId, long instanceId) {
        public Retirement {
            coordinate = Objects.requireNonNull(coordinate, "coordinate");
            if (meshId < 0L || instanceId < 0L) {
                throw new IllegalArgumentException("retired asset ids must not be negative");
            }
        }
    }

    private record Entry(
            long meshId,
            long instanceId,
            long requestedGeneration,
            long acceptedGeneration,
            boolean hasGeometry,
            int surfaceVisibilityBits
    ) {
        Entry withRequestedGeneration(long generation) {
            return new Entry(
                    meshId, instanceId, generation, acceptedGeneration,
                    hasGeometry, surfaceVisibilityBits
            );
        }

        Entry withAcceptedGeneration(long generation, boolean hasGeometry) {
            int nextVisibility = hasGeometry && this.hasGeometry
                    ? surfaceVisibilityBits
                    : Float.floatToIntBits(1.0F);
            return new Entry(
                    meshId, instanceId, requestedGeneration, generation,
                    hasGeometry, nextVisibility
            );
        }

        Entry withSurfaceVisibilityBits(int bits) {
            return new Entry(
                    meshId, instanceId, requestedGeneration, acceptedGeneration,
                    hasGeometry, bits
            );
        }
    }
}

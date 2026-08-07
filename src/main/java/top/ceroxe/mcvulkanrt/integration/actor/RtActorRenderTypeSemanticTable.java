package top.ceroxe.mcvulkanrt.integration.actor;

import java.util.Arrays;
import java.util.Objects;

/**
 * Allocation-free canonical identity for the immutable part of a vanilla render type.
 *
 * <p>Some vanilla factories create a fresh {@code RenderType} every frame solely because their
 * texture matrix changes. Retaining those objects by identity leaks host objects and turns one
 * scrolling material into unbounded material identities. This table deliberately excludes the
 * texture matrix while preserving every material fact currently admitted by the actor compiler.
 * Pipeline identity is valid inside one resource generation; generation changes clear the table.
 * </p>
 */
final class RtActorRenderTypeSemanticTable {
    private static final int TABLE_CAPACITY = 1 << 17;
    private static final int TABLE_MASK = TABLE_CAPACITY - 1;

    private final Entry[] entries = new Entry[TABLE_CAPACITY];
    private int size;

    int find(
            String name,
            Object pipelineIdentity,
            Object primaryTextureIdentity,
            boolean samplerOverride,
            int addressUOrdinal,
            int addressVOrdinal,
            int minFilterOrdinal,
            int magFilterOrdinal,
            int maximumAnisotropy,
            boolean useLightmap,
            boolean useOverlay,
            int textureBindingCount
    ) {
        requireFacts(name, pipelineIdentity, textureBindingCount);
        int slot = slot(
                name, pipelineIdentity, primaryTextureIdentity,
                samplerOverride, addressUOrdinal, addressVOrdinal,
                minFilterOrdinal, magFilterOrdinal, maximumAnisotropy,
                useLightmap, useOverlay, textureBindingCount
        );
        while (true) {
            Entry entry = entries[slot];
            if (entry == null) return -1;
            if (entry.matches(
                    name, pipelineIdentity, primaryTextureIdentity,
                    samplerOverride, addressUOrdinal, addressVOrdinal,
                    minFilterOrdinal, magFilterOrdinal, maximumAnisotropy,
                    useLightmap, useOverlay, textureBindingCount
            )) return entry.renderTypeId;
            slot = slot + 1 & TABLE_MASK;
        }
    }

    void insert(
            String name,
            Object pipelineIdentity,
            Object primaryTextureIdentity,
            boolean samplerOverride,
            int addressUOrdinal,
            int addressVOrdinal,
            int minFilterOrdinal,
            int magFilterOrdinal,
            int maximumAnisotropy,
            boolean useLightmap,
            boolean useOverlay,
            int textureBindingCount,
            int renderTypeId
    ) {
        requireFacts(name, pipelineIdentity, textureBindingCount);
        if (renderTypeId < 0) throw new IllegalArgumentException("renderTypeId must be non-negative");
        int slot = slot(
                name, pipelineIdentity, primaryTextureIdentity,
                samplerOverride, addressUOrdinal, addressVOrdinal,
                minFilterOrdinal, magFilterOrdinal, maximumAnisotropy,
                useLightmap, useOverlay, textureBindingCount
        );
        while (true) {
            Entry entry = entries[slot];
            if (entry == null) {
                if (size == TABLE_CAPACITY / 2) {
                    throw new IllegalStateException("actor render-type semantic capacity exhausted");
                }
                entries[slot] = new Entry(
                        name, pipelineIdentity, primaryTextureIdentity,
                        samplerOverride, addressUOrdinal, addressVOrdinal,
                        minFilterOrdinal, magFilterOrdinal, maximumAnisotropy,
                        useLightmap, useOverlay, textureBindingCount, renderTypeId
                );
                size++;
                return;
            }
            if (entry.matches(
                    name, pipelineIdentity, primaryTextureIdentity,
                    samplerOverride, addressUOrdinal, addressVOrdinal,
                    minFilterOrdinal, magFilterOrdinal, maximumAnisotropy,
                    useLightmap, useOverlay, textureBindingCount
            )) {
                if (entry.renderTypeId != renderTypeId) {
                    throw new IllegalStateException("actor render-type semantic identity diverged");
                }
                return;
            }
            slot = slot + 1 & TABLE_MASK;
        }
    }

    int size() {
        return size;
    }

    void clear() {
        Arrays.fill(entries, null);
        size = 0;
    }

    private static void requireFacts(
            String name,
            Object pipelineIdentity,
            int textureBindingCount
    ) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(pipelineIdentity, "pipelineIdentity");
        if (textureBindingCount < 0) {
            throw new IllegalArgumentException("textureBindingCount must be non-negative");
        }
    }

    private static int slot(
            String name,
            Object pipelineIdentity,
            Object primaryTextureIdentity,
            boolean samplerOverride,
            int addressUOrdinal,
            int addressVOrdinal,
            int minFilterOrdinal,
            int magFilterOrdinal,
            int maximumAnisotropy,
            boolean useLightmap,
            boolean useOverlay,
            int textureBindingCount
    ) {
        int hash = 31 * name.hashCode() + System.identityHashCode(pipelineIdentity);
        hash = 31 * hash + Objects.hashCode(primaryTextureIdentity);
        hash = 31 * hash + (samplerOverride ? 1 : 0);
        hash = 31 * hash + addressUOrdinal;
        hash = 31 * hash + addressVOrdinal;
        hash = 31 * hash + minFilterOrdinal;
        hash = 31 * hash + magFilterOrdinal;
        hash = 31 * hash + maximumAnisotropy;
        hash = 31 * hash + textureBindingCount;
        hash = 31 * hash + (useLightmap ? 1 : 0);
        hash = 31 * hash + (useOverlay ? 1 : 0);
        hash ^= hash >>> 16;
        hash *= 0x7feb352d;
        hash ^= hash >>> 15;
        return hash & TABLE_MASK;
    }

    private static final class Entry {
        final String name;
        final Object pipelineIdentity;
        final Object primaryTextureIdentity;
        final boolean samplerOverride;
        final int addressUOrdinal;
        final int addressVOrdinal;
        final int minFilterOrdinal;
        final int magFilterOrdinal;
        final int maximumAnisotropy;
        final boolean useLightmap;
        final boolean useOverlay;
        final int textureBindingCount;
        final int renderTypeId;

        Entry(
                String name,
                Object pipelineIdentity,
                Object primaryTextureIdentity,
                boolean samplerOverride,
                int addressUOrdinal,
                int addressVOrdinal,
                int minFilterOrdinal,
                int magFilterOrdinal,
                int maximumAnisotropy,
                boolean useLightmap,
                boolean useOverlay,
                int textureBindingCount,
                int renderTypeId
        ) {
            this.name = name;
            this.pipelineIdentity = pipelineIdentity;
            this.primaryTextureIdentity = primaryTextureIdentity;
            this.samplerOverride = samplerOverride;
            this.addressUOrdinal = addressUOrdinal;
            this.addressVOrdinal = addressVOrdinal;
            this.minFilterOrdinal = minFilterOrdinal;
            this.magFilterOrdinal = magFilterOrdinal;
            this.maximumAnisotropy = maximumAnisotropy;
            this.useLightmap = useLightmap;
            this.useOverlay = useOverlay;
            this.textureBindingCount = textureBindingCount;
            this.renderTypeId = renderTypeId;
        }

        boolean matches(
                String candidateName,
                Object candidatePipelineIdentity,
                Object candidatePrimaryTextureIdentity,
                boolean candidateSamplerOverride,
                int candidateAddressUOrdinal,
                int candidateAddressVOrdinal,
                int candidateMinFilterOrdinal,
                int candidateMagFilterOrdinal,
                int candidateMaximumAnisotropy,
                boolean candidateUseLightmap,
                boolean candidateUseOverlay,
                int candidateTextureBindingCount
        ) {
            return pipelineIdentity == candidatePipelineIdentity
                    && useLightmap == candidateUseLightmap
                    && useOverlay == candidateUseOverlay
                    && samplerOverride == candidateSamplerOverride
                    && addressUOrdinal == candidateAddressUOrdinal
                    && addressVOrdinal == candidateAddressVOrdinal
                    && minFilterOrdinal == candidateMinFilterOrdinal
                    && magFilterOrdinal == candidateMagFilterOrdinal
                    && maximumAnisotropy == candidateMaximumAnisotropy
                    && textureBindingCount == candidateTextureBindingCount
                    && name.equals(candidateName)
                    && Objects.equals(primaryTextureIdentity, candidatePrimaryTextureIdentity);
        }
    }
}

package top.ceroxe.mcvulkanrt.bridge;

import java.util.Objects;

/** Pure ordering state for Minecraft client, world, and resource lifetimes. */
final class MinecraftLifecycleEpochs {
    private long clientEpoch = 1L;
    private long worldEpoch = 1L;
    private long resourceEpoch = 1L;
    private Object activeWorld;
    private boolean shutdown;

    synchronized boolean installWorld(Object worldIdentity) {
        Object checkedWorld = Objects.requireNonNull(worldIdentity, "worldIdentity");
        requireRunning();
        if (activeWorld == checkedWorld) {
            return false;
        }
        activeWorld = checkedWorld;
        worldEpoch = Math.addExact(worldEpoch, 1L);
        return true;
    }

    synchronized boolean clearWorld() {
        if (activeWorld == null) {
            return false;
        }
        activeWorld = null;
        worldEpoch = Math.addExact(worldEpoch, 1L);
        return true;
    }

    synchronized boolean completeResourceReload(long completedGenerations) {
        if (completedGenerations < 0L) {
            throw new IllegalArgumentException("completed resource generations must not be negative");
        }
        requireRunning();
        if (completedGenerations == 0L) {
            return false;
        }
        resourceEpoch = Math.addExact(resourceEpoch, completedGenerations);
        return true;
    }

    synchronized boolean shutdown() {
        if (shutdown) {
            return false;
        }
        if (activeWorld != null) {
            activeWorld = null;
            worldEpoch = Math.addExact(worldEpoch, 1L);
        }
        clientEpoch = Math.addExact(clientEpoch, 1L);
        resourceEpoch = Math.addExact(resourceEpoch, 1L);
        shutdown = true;
        return true;
    }

    synchronized Snapshot snapshot() {
        return new Snapshot(clientEpoch, worldEpoch, resourceEpoch, activeWorld, shutdown);
    }

    private void requireRunning() {
        if (shutdown) {
            throw new IllegalStateException("Minecraft client lifecycle is already shut down");
        }
    }

    record Snapshot(
            long clientEpoch,
            long worldEpoch,
            long resourceEpoch,
            Object activeWorld,
            boolean shutdown
    ) {
        Snapshot {
            if (clientEpoch <= 0L || worldEpoch <= 0L || resourceEpoch <= 0L) {
                throw new IllegalArgumentException("lifecycle epochs must be positive");
            }
            if (shutdown && activeWorld != null) {
                throw new IllegalArgumentException("a shut-down client cannot retain an active world");
            }
        }
    }
}

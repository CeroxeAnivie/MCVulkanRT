package top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluid;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/** Canonical, cached identity for still/flowing states that Vanilla considers the same fluid. */
final class McFluidFamilyIds {
    private final ConcurrentHashMap<Fluid, Integer> ids = new ConcurrentHashMap<>();

    int idOf(Fluid fluid) {
        return ids.computeIfAbsent(Objects.requireNonNull(fluid, "fluid"), this::resolve);
    }

    private int resolve(Fluid fluid) {
        if (fluid instanceof FlowingFluid flowing) {
            return requireRegistered(flowing.getSource());
        }

        int canonical = requireRegistered(fluid);
        // Non-FlowingFluid implementations may still define a family through isSame.
        // This registry scan happens once per Fluid identity, never once per voxel.
        for (Fluid candidate : BuiltInRegistries.FLUID) {
            if (candidate != null && (fluid.isSame(candidate) || candidate.isSame(fluid))) {
                int candidateId = BuiltInRegistries.FLUID.getId(candidate);
                if (candidateId > 0) {
                    canonical = Math.min(canonical, candidateId);
                }
            }
        }
        return canonical;
    }

    private static int requireRegistered(Fluid fluid) {
        int id = BuiltInRegistries.FLUID.getId(fluid);
        if (id <= 0) {
            throw new IllegalStateException("non-empty fluid has no positive built-in registry id: " + fluid);
        }
        return id;
    }
}

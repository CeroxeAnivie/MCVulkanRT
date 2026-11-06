layout(set = 0, binding = MCVULKANRT_APP_DATA_BINDING+1, std430) readonly buffer TerrainSurfaces { uint words[]; } terrainSurfaces;

float terrainVisibility(uint instance) {
    // objectMask is a public application-owned identity; no dependency on private GPU slot IDs.
    uint key = gsInstanceObjectMask(instance);
    if (key == 0u) return gsInstanceSurfaceVisibility(instance);
    return key < uint(terrainSurfaces.words.length()) ? uintBitsToFloat(terrainSurfaces.words[key]) : -1.0;
}

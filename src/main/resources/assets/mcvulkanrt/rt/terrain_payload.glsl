// Private to the four matching application stages. The public scene buffers remain unchanged.
struct TerrainPayload {
    uint instance;
    // Primary rays: state=primitive; footprintX=(barycentric.xy,distance).
    // Shadow rays: state packs the hit count and flags. The primary result is
    // consumed before shadow traversal, so both paths can share these words.
    uint state;
    vec3 footprintX;
    vec3 footprintY;
    float lightDistance;
    float coverage;
};
const uint TERRAIN_PARTIAL_MASK=3u;
const uint TERRAIN_FILTERING_BIT=4u;
const uint TERRAIN_COMPLEX_BIT=8u;

const uint TERRAIN_MOVING_BIT=16u;

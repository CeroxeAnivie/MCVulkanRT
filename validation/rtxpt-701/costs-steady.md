# RTXPT render cost measurements: costs-steady.md

CPU wall time includes GPU waits. Inclusive rows overlap; self rows remove measured children. RTXPT_SUBMIT self includes uninstrumented native scene loading/settings; RTXPT_NATIVE_FRAME includes native rendering and its synchronization. GPU spans overlap across queues and must not be added to CPU time. RTXPT GPU averages are weighted by completed samples; they include startup/reload work and are not steady-state shader times. Phase reports partition CPU samples only. scene-exports.csv records actual exports; rtxpt-lighting.csv records 7.0.1 native light commits, uploads, history invalidations and scene loads. Upload recording is CPU command-recording time, not GPU execution.

Sampled frames: 354; dropped diagnostic rows: 0; invalid scope samples: 0; sample stride: 16.

|CPU scope (sorted by self)|Mean self ms/frame|Mean inclusive ms/frame|Max inclusive ms|Calls|Self share|
|---|---:|---:|---:|---:|---:|
|FRAME|1.826784|5.140797|80.825700|354|35.452%|
|RTXPT_NATIVE_FRAME|1.309613|1.309613|2.896800|354|25.415%|
|LEVEL_RENDER|0.911163|2.516627|8.271000|354|17.683%|
|GAME_RENDER|0.797386|3.314013|9.749000|354|15.475%|
|EXTERNAL_COPY|0.091346|0.091346|0.683300|354|1.773%|
|RTXPT_SUBMIT|0.067575|1.377188|2.987400|354|1.311%|
|DYNAMIC_LIGHTS|0.028677|0.028677|0.176800|354|0.557%|
|WORLD_RT|0.026087|1.593364|3.353600|354|0.506%|
|BLOCK_LIGHTS|0.021590|0.021590|0.122900|354|0.419%|
|TERRAIN_SYNC|0.014651|0.014651|0.131300|354|0.284%|
|FEATURE_CAPTURE|0.010018|0.010018|0.143100|708|0.194%|
|SCENE_SYNC|0.009939|0.081844|0.496200|354|0.193%|
|REQUEST_BUILD|0.009821|0.009821|0.204600|354|0.191%|
|ATLAS|0.006729|0.006729|0.653200|354|0.131%|
|FEATURE_SYNC|0.005081|0.005081|0.031300|354|0.099%|
|ATLAS_PUBLISH|0.001905|0.001905|0.134800|354|0.037%|
|BRIDGE|0.001520|1.594884|3.355300|354|0.029%|
|HAND_RENDER|0.000562|0.000562|0.004100|354|0.011%|
|DIAGNOSTIC_STATE|0.000349|0.000349|0.069800|2|0.007%|

|GPU timestamp span (GL / RTXPT)|Weighted mean ms|Completed samples|
|---|---:|---:|

FRAME_LIMITER measures Minecraft's explicit frame cap wait. Steady CPU samples require a fresh native render and no scene export; waiting samples are separate. No absolute-FPS claim is valid without an initial GPU-load baseline at or below 10%.

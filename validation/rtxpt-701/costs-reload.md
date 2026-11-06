# RTXPT render cost measurements: costs-reload.md

CPU wall time includes GPU waits. Inclusive rows overlap; self rows remove measured children. RTXPT_SUBMIT self includes uninstrumented native scene loading/settings; RTXPT_NATIVE_FRAME includes native rendering and its synchronization. GPU spans overlap across queues and must not be added to CPU time. RTXPT GPU averages are weighted by completed samples; they include startup/reload work and are not steady-state shader times. Phase reports partition CPU samples only. scene-exports.csv records actual exports; rtxpt-lighting.csv records 7.0.1 native light commits, uploads, history invalidations and scene loads. Upload recording is CPU command-recording time, not GPU execution.

Sampled frames: 2; dropped diagnostic rows: 0; invalid scope samples: 0; sample stride: 16.

|CPU scope (sorted by self)|Mean self ms/frame|Mean inclusive ms/frame|Max inclusive ms|Calls|Self share|
|---|---:|---:|---:|---:|---:|
|RTXPT_NATIVE_FRAME|449.233050|449.233050|536.130300|2|72.251%|
|RTXPT_SUBMIT|113.418100|602.472150|728.156400|2|18.241%|
|RTXPT_SCENE_EXPORT|39.821000|39.821000|51.284000|2|6.404%|
|FRAME|5.131400|621.759500|755.248100|2|0.825%|
|GAME_RENDER|4.897250|616.628100|747.623400|2|0.788%|
|LEVEL_RENDER|3.850150|611.730850|741.506500|2|0.619%|
|RETIRE|2.448450|2.448450|4.896900|1|0.394%|
|ATLAS|0.663500|0.663500|0.702000|2|0.107%|
|EXTERNAL_COPY|0.613500|0.613500|0.715900|2|0.099%|
|TERRAIN_SYNC|0.483400|0.483400|0.701000|2|0.078%|
|SCENE_APPLY|0.349100|0.349100|0.463800|2|0.056%|
|IMAGE_IMPORT|0.242450|0.242450|0.484900|1|0.039%|
|DYNAMIC_LIGHTS|0.150350|0.150350|0.158500|2|0.024%|
|FEATURE_CAPTURE|0.119050|0.119050|0.205700|4|0.019%|
|WORLD_RT|0.106750|607.756400|735.710900|2|0.017%|
|BLOCK_LIGHTS|0.078650|0.078650|0.083000|2|0.013%|
|SCENE_SYNC|0.061750|1.169050|1.492400|2|0.010%|
|FEATURE_SYNC|0.044300|0.044300|0.048000|2|0.007%|
|REQUEST_BUILD|0.040550|0.040550|0.048700|2|0.007%|
|BRIDGE|0.002850|607.759250|735.713900|2|0.000%|
|HAND_RENDER|0.002400|0.002400|0.002800|2|0.000%|
|ATLAS_PUBLISH|0.001500|0.001500|0.001600|2|0.000%|

|GPU timestamp span (GL / RTXPT)|Weighted mean ms|Completed samples|
|---|---:|---:|

FRAME_LIMITER measures Minecraft's explicit frame cap wait. Steady CPU samples require a fresh native render and no scene export; waiting samples are separate. No absolute-FPS claim is valid without an initial GPU-load baseline at or below 10%.

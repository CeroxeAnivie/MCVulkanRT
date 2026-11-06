# RTXPT render cost measurements: costs.md

CPU wall time includes GPU waits. Inclusive rows overlap; self rows remove measured children. RTXPT_SUBMIT self includes uninstrumented native scene loading/settings; RTXPT_NATIVE_FRAME includes native rendering and its synchronization. GPU spans overlap across queues and must not be added to CPU time. RTXPT GPU averages are weighted by completed samples; they include startup/reload work and are not steady-state shader times. Phase reports partition CPU samples only. scene-exports.csv records actual exports; rtxpt-lighting.csv records 7.0.1 native light commits, uploads, history invalidations and scene loads. Upload recording is CPU command-recording time, not GPU execution.

Sampled frames: 357; dropped diagnostic rows: 0; invalid scope samples: 0; sample stride: 16.

|CPU scope (sorted by self)|Mean self ms/frame|Mean inclusive ms/frame|Max inclusive ms|Calls|Self share|
|---|---:|---:|---:|---:|---:|
|RTXPT_NATIVE_FRAME|3.815319|3.815319|536.130300|356|44.136%|
|FRAME|1.849387|8.632245|755.248100|357|21.394%|
|LEVEL_RENDER|0.927370|5.927075|741.506500|357|10.728%|
|GAME_RENDER|0.855782|6.782857|747.623400|357|9.900%|
|RTXPT_SUBMIT|0.702403|4.740809|728.156400|356|8.125%|
|RTXPT_SCENE_EXPORT|0.223087|0.223087|51.284000|2|2.581%|
|EXTERNAL_COPY|0.094015|0.094015|0.715900|356|1.088%|
|DYNAMIC_LIGHTS|0.029278|0.029278|0.176800|356|0.339%|
|WORLD_RT|0.026482|4.984788|735.710900|357|0.306%|
|BLOCK_LIGHTS|0.021850|0.021850|0.122900|356|0.253%|
|TERRAIN_SYNC|0.017236|0.017236|0.701000|356|0.199%|
|RETIRE|0.013717|0.013717|4.896900|1|0.159%|
|FEATURE_CAPTURE|0.010602|0.010602|0.205700|713|0.123%|
|ATLAS|0.010389|0.010389|0.702000|356|0.120%|
|SCENE_SYNC|0.010201|0.087705|1.492400|356|0.118%|
|REQUEST_BUILD|0.009966|0.009966|0.204600|356|0.115%|
|FEATURE_SYNC|0.005287|0.005287|0.048000|356|0.061%|
|HAND_RENDER|0.002786|0.002787|0.791100|357|0.032%|
|SCENE_APPLY|0.001956|0.001956|0.463800|2|0.023%|
|ATLAS_PUBLISH|0.001898|0.001898|0.134800|356|0.022%|
|BRIDGE|0.001530|4.986318|735.713900|357|0.018%|
|IMAGE_IMPORT|0.001358|0.001358|0.484900|1|0.016%|
|DIAGNOSTIC_STATE|0.000346|0.000346|0.069800|2|0.004%|

|GPU timestamp span (GL / RTXPT)|Weighted mean ms|Completed samples|
|---|---:|---:|
|RTXPT-render|11.911119|3979|
|frame-command-stream|3.546107|356|
|native-world-and-rt|3.388634|356|
|D3D12-to-GL-wait-and-blit|0.012326|355|

Native lighting execution (all polled intervals, independent of CPU frame sampling):

|Scene exports|Native scene loads|Lighting batches|Recorded uploads|History invalidations|
|---:|---:|---:|---:|---:|
|23|23|1022|1022|1022|

Upload command recording: total 4.411200 ms; mean 0.004316 ms/upload. These intervals overlap native frame work and cannot be added to the per-frame CPU ranking.

FRAME_LIMITER measures Minecraft's explicit frame cap wait. Steady CPU samples require a fresh native render and no scene export; waiting samples are separate. No absolute-FPS claim is valid without an initial GPU-load baseline at or below 10%.

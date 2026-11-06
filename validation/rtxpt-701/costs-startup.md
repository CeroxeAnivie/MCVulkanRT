# RTXPT render cost measurements: costs-startup.md

CPU wall time includes GPU waits. Inclusive rows overlap; self rows remove measured children. RTXPT_SUBMIT self includes uninstrumented native scene loading/settings; RTXPT_NATIVE_FRAME includes native rendering and its synchronization. GPU spans overlap across queues and must not be added to CPU time. RTXPT GPU averages are weighted by completed samples; they include startup/reload work and are not steady-state shader times. Phase reports partition CPU samples only. scene-exports.csv records actual exports; rtxpt-lighting.csv records 7.0.1 native light commits, uploads, history invalidations and scene loads. Upload recording is CPU command-recording time, not GPU execution.

Sampled frames: 0; dropped diagnostic rows: 0; invalid scope samples: 0; sample stride: 16.

|CPU scope (sorted by self)|Mean self ms/frame|Mean inclusive ms/frame|Max inclusive ms|Calls|Self share|
|---|---:|---:|---:|---:|---:|

|GPU timestamp span (GL / RTXPT)|Weighted mean ms|Completed samples|
|---|---:|---:|

FRAME_LIMITER measures Minecraft's explicit frame cap wait. Steady CPU samples require a fresh native render and no scene export; waiting samples are separate. No absolute-FPS claim is valid without an initial GPU-load baseline at or below 10%.

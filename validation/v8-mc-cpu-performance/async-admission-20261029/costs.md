# Render cost measurements

CPU wall time includes GPU waits. Inclusive rows overlap; only self rows are additive. GPU command-stream spans may contain GPU idle/CPU submission gaps. Vulkan per-dispatch GPU times and provider CPU stages are in render-cost.jfr; analyze with tools/RenderCostReport.java. Shader-internal ray/scattering costs are not individually measured by command-level timestamps; never invent their shares.

Sampled frames: 1168; dropped diagnostic rows: 0; invalid scope samples: 0; sample stride: 16.

|CPU scope (sorted by self)|Mean self ms/frame|Mean inclusive ms/frame|Max inclusive ms|Calls|Self share|
|---|---:|---:|---:|---:|---:|
|GPU_WAIT|1.127827|1.192719|18.218800|489|33.444%|
|FRAME|0.914565|3.367907|339.345600|1168|27.120%|
|LEVEL_RENDER|0.712473|2.335621|32.597000|1168|21.127%|
|SELECTION|0.148072|0.348304|13.579600|1168|4.391%|
|GAME_RENDER|0.117720|2.453341|32.738900|1168|3.491%|
|TERRAIN_SYNC|0.060218|0.060218|1.656600|1844|1.786%|
|SCENE_APPLY|0.043397|0.043397|2.669600|116|1.287%|
|ATLAS|0.042769|0.042769|8.732700|1844|1.268%|
|DYNAMIC_LIGHTS|0.040739|0.040739|0.550400|1844|1.208%|
|COMPOSITE_DRAW|0.037231|0.037231|0.173200|1166|1.104%|
|EXTERNAL_COPY|0.035250|0.035250|0.531700|489|1.045%|
|NATIVE_COPY|0.027693|0.027693|0.499400|1166|0.821%|
|LIGHT_PACK|0.020556|0.020556|0.957300|72|0.610%|
|WORLD_RT|0.015004|1.467034|31.414900|2332|0.445%|
|RETIRE|0.005238|0.005238|0.369600|4093|0.155%|
|ADMISSION|0.004090|0.004116|3.251800|3|0.121%|
|REUSE_CHECK|0.003677|0.040254|0.526700|1844|0.109%|
|REQUEST_BUILD|0.002341|0.002341|0.085400|489|0.069%|
|SCENE_SYNC|0.001907|0.107058|4.334000|1844|0.057%|
|BLOCK_LIGHTS|0.001276|0.021832|0.957900|1844|0.038%|
|ATLAS_PUBLISH|0.000943|0.000943|0.087000|1844|0.028%|
|COPY_COMPOSITE|0.000929|0.064791|1.029400|489|0.028%|
|SURFACE_DATA|0.000833|0.000833|0.050800|1844|0.025%|
|BRIDGE|0.000750|1.274011|18.229300|1170|0.022%|
|HAND_RENDER|0.000604|0.007106|5.552900|1168|0.018%|
|FEATURE_SYNC|0.000593|0.000593|0.093100|1846|0.018%|
|DIAGNOSTIC_STATE|0.000422|0.000422|0.179100|3|0.013%|
|MASK_PREPARE|0.000265|0.000265|0.006700|1844|0.008%|
|FEATURE_CAPTURE|0.000229|0.000229|0.124500|14|0.007%|
|PRESENT_PREPARE|0.000191|0.000191|0.016400|1844|0.006%|
|RENDERER_READY|0.000052|0.000052|0.000400|2330|0.002%|
|HAND_RT|0.000051|0.006458|5.193600|2|0.002%|
|HAND_SYNC|0.000000|0.000049|0.037000|2|0.000%|

|GL GPU timestamp span|Mean ms|Samples|
|---|---:|---:|
|frame-command-stream|0.603378|1167|
|native-world-and-rt|0.546317|1167|
|external-image-copy|0.024264|488|
|native-color-copy|0.022625|1165|
|composite-draw|0.080063|1165|

Reuse invalidation bits: 1 forced fresh; 2 transitioning light; 4 camera; 8 scene revision; 16 environment; 32 fog; 64 lightmap identity; 128 shader-data identity; 256 cached presentation unavailable. Multiple causes may coexist.

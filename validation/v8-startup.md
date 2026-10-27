# V8 startup checkpoint

This checkpoint uses the locally staged RTRendererAPI 6.0.4 modules. V7 remains
`b0c9634e57779bb590f6ccd89c147133e02c045d` on the original GitHub branch.
The V8 frame-time target (RT <= 2x disabled) is not achieved by this checkpoint.

## Change

Compile the four MC-owned GLSL stages during the Gradle build, package their SPIR-V
and source/binary SHA-256 manifest, and register binary-only `SceneShaderProgram`
stages. Includes come from the exact resolved renderer-core artifact; a changed
API JAR or shader source invalidates the generated resources. No GLSL compilation
is performed by the production client. Missing binaries fail explicitly.

Begin asynchronous initialization after the native window/GL context exists.
Preserve the prepared renderer on the first null-to-world transition; disconnect
and replacement of an existing world still retire their resources.

The four GLSL stages and transport algorithm remain the accepted V7 source.
Experimental path arrays and function-control transformations were discarded:
they reduced intermediate binary size but did not reduce native driver compilation.

## Measurements on 2026-10-27

RTX 5080 Laptop GPU, NVIDIA 616.92, Java 25, same local machine. Measurements use
process-local settings; no machine proxy/JVM workaround is committed.

| Measurement | Renderer open |
| --- | ---: |
| Original V7 + original local API 6.0.0, runtime GLSL | 51,664.129 ms |
| V8 packaged V7 shader program, separate startup probe | 835.839 ms |
| V8 with new, empty API pipeline/shader cache directories | 1,059.494 ms |
| V8 in real Minecraft with GPU external-image delivery | 554.878 ms |

The original delayed run was allowed to finish. Its initialization was sampled
inside shaderc. Empty API caches do not clear NVIDIA's system shader cache; these
results do not establish first-ever startup after a driver install/cache reset.
New shader algorithms can still cause native compilation, independently of GLSL.

The real V8 client starts initialization at 19:46:08, before the benchmark world
finishes loading. It delivers RT at 1920x1080 (960x540 lighting samples), reports
READY, and exits normally. The repeated disabled baseline was skipped.

`build verifyRendererRuntime nativeSmoke` passed. All 13 native GPU tests passed.
The added V7-source comparison checks all four lighting output panels byte for
byte across air, an offscreen water boundary, water/glass nesting, camera interior,
rain scattering, and boundary retirement. Existing GI, dynamic RGB, alpha
transmission, geometry/lighting retirement, and medium analytic tests also passed.

## Remaining frame-time problem

The same complex terrain workload is still slow: original V7 measured 2.09 FPS,
the unmodified algorithm on API 6.0.4 measured 2.04 FPS, and the startup checkpoint
measured 2.26 FPS. These short runs have different host load/section compilation
timing; do not claim the small difference as an algorithmic gain. The checkpoint
fixes startup and leaves the frame-time problem open.

Local raw logs: `C:/Temp/mc-v7-original-performance-longwait.log`,
`C:/Temp/mc-v8-accepted-graph-startup.log`, `C:/Temp/mc-v8-empty-cache-startup.log`,
`C:/Temp/mc-v8-startup-regression.log`, and `C:/Temp/mc-v8-startup-final-client.log`.
Startup can be measured without world generation with `rendererStartupProbe`;
its optional argument selects an isolated API cache directory. Tests can reuse
the disabled baseline with `-PrtOnly`.

# MC Prefetch DEEP D1

## Scope

This run measures the MC scheduling change that submits the current RTXPT lighting frame after `prepareChunkRenders` and before Minecraft's opaque terrain/features draw. The matching lease wait and composite remain after opaque features. Renderer artifacts were `7.2.0-rc.3`; the MC source change was compiled and tested locally but is not a published candidate.

The first launch was correctly blocked at an initial GPU peak of 21%. The accepted retry began at 3%, so absolute FPS is eligible under the local sampling rule. The complete hidden DEEP run exited successfully with valley, 236-block motion, and ridge RT measurements; the process-tree peak was 8.679 GB under the 10 GB Windows Job limit. Resolution was 2560x1600 native plus 1280x800 RTXPT, RR enabled, VSync off, and no frame reuse.

## Motion Result

| Measurement | 7.2.0-rc.3 matched DEEP C1 | Prefetch D1 | Change |
|---|---:|---:|---:|
| FPS | 98.05 | 100.04 | +2.03% |
| P95 frame time | 23.193 ms | 22.645 ms | -2.36% |
| P99 frame time | 36.881 ms | 39.149 ms | +6.15% |
| Frames above 33.333 ms | 22 | 30 | +8 |
| Frames above 50 ms | 1 | 5 | +4 |
| Maximum frame time | not retained in the matched C1 summary | 68.929 ms | not comparable |

This shows a small FPS gain, but the long-tail hitch count and P99 worsened. The scheduling change is not a hitch fix and is not accepted as the final solution. These are sequential runs, not ABBA; treat the FPS delta as a promising signal, not a final causal estimate.

The other D1 fixed-view RT results were valley 118.17 FPS (P95 13.371 ms) and ridge 131.64 FPS (P95 12.155 ms). They are secondary observations, not same-session controls.

## Code Path

Minecraft `LevelRenderer.render` prepares the current `FeatureRenderDispatcher.PreparedFrame`, then calls `prepareChunkRenders`, and only later executes the frame graph. The `prepareChunkRenders` return hook already snapshots terrain and camera and invokes `TerrainBridge.prepareFrame`. Before this change that hook did no work; submission began in `WorldSolidMixin` after `PreparedFrame.executeSolid`, after opaque terrain and feature rendering. `TerrainRenderer` now submits in `prepareFrame` and acquires/validates/presents the matching packet from `render` after opaque draws.

This opens an overlap window for RT GPU work. The measured change supports a small throughput benefit but leaves the motion hitch root cause unresolved. API resource-update tail work remains the main separate target.

## Evidence

- Run log: `build/renderer-audit/7.2.0-rc.3/mc-prefetch-deep-d1-busy/run.log`
- Deep diagnostics: `build/renderer-audit/7.2.0-rc.3/mc-prefetch-deep-d1-busy/diagnostics/`
- Parsed diagnostics: `validation/rtxpt-720-evidence/rc3-mc-prefetch-deep-d1-busy-analysis.json`
- Compile/test checks: `compileJava`, `compileGametestJava`, `test`, and `verifyRendererRuntime` all passed before the client run.

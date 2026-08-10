# MCVulkanRT

The active implementation route is capture-first. Read
[`docs/CAPTURE_FIRST_DEVELOPMENT_GUIDE.md`](docs/CAPTURE_FIRST_DEVELOPMENT_GUIDE.md) before
changing renderer code.

## Architecture

```text
Minecraft resolved CPU geometry
  -> capture-first
  -> bounded immutable Render IR
  -> OpenGL replay oracle
  -> public RTRendererAPI
  -> hardware RT / Vulkan
  -> vanilla mainRenderTarget world layer
  -> vanilla HUD, menus, chat, hand, and screen effects
```

The active route has seven cumulative gates: G0 capture boundary, G1 stationary opaque/cutout
capture and image oracle, G2 backend-neutral persistent scene compilation, G3 dynamic/material/
texture ownership, G4 public API translation, G5 hardware RT/Vulkan, and G6 world-layer composition
with vanilla overlays. Every later gate reruns its complete prefix.

## Current Status

- G0 capture-first terrain capture is smoke-verified on the deployed candidate.
- G1 IR ownership, byte-order preservation, exact terrain layout admission, host OpenGL replay,
  and versioned encoded handoff pass host verification.
- G1's opaque/cutout image prerequisite now passes on a stationary Minecraft capture and two
  deterministic OpenGL replays using a fixed bounded covered-pixel color rule. Small
  screenshot/raster sampling noise is allowed; major color/geometry errors are still rejected.
  Replay alpha is the explicit terrain coverage mask, so sky, water, GUI, hand, and effects are
  outside G1 and are not silently counted as terrain success.
- G2 host compiler and failure-injection checks pass; the real Minecraft G2 smoke is still pending.
- RTRendererAPI, hardware RT, Vulkan dispatch, and presentation remain outside the current G0-G1
  prefix; G2 must first add and smoke-test the persistent scene compiler while rerunning G0-G1.

Current G1 evidence is tracked in
[`docs/G1_CAPTURE_REPLAY_PROGRESS.md`](docs/G1_CAPTURE_REPLAY_PROGRESS.md).
Current G2 evidence is tracked in
[`docs/G2_PERSISTENT_SCENE_COMPILER_PROGRESS.md`](docs/G2_PERSISTENT_SCENE_COMPILER_PROGRESS.md).

## Verification

Use the Gradle wrapper with UTF-8 PowerShell:

```powershell
$OutputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
[Console]::InputEncoding = [System.Text.UTF8Encoding]::new($false)
.\gradlew.bat captureFirstCheck test remapJar --no-daemon
```

`run-mc-smoke.ps1` is a launcher and evidence collector. Do not change it to make an exit code
look healthy. Judge a smoke run from the Minecraft log, capture counters, JFR, NMT, heap/working
set, and failure evidence. All smoke runs use a maximum Java heap of 5 GiB and enter the managed
world automatically.

## Reference Inputs

- Minecraft CFR: `<local-root>\scratch\mcvulkanrt-mc-26.2-RT-TEST-cfr`
- Render authority guide: `<local-root>\scratch\mcvulkanrt-mc-26.2-RT-TEST-cfr\doc\MCVulkanRT_MC_26_2_RENDER_AUTHORITY.md`
- Published RTRendererAPI source: `<local-root>\code\APIs\RTRendererAPI`
- Runtime version JAR: `D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\26.2-RT-TEST.jar`

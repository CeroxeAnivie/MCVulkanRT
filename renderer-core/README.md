# renderer-core

`renderer-core` is the standalone Java Vulkan ray tracing renderer extracted from the Fabric host.
It owns its Vulkan instance/device/queues/VMA allocator, persistent GPU scene, material upload
discipline, BLAS/TLAS lifecycle, SBT, bounded frame-slot ring, diagnostic readback, and exported
GPU output images.

It has no compile-time dependency on Minecraft, Mojang classes, Fabric, mixins, host bridges, or a
host render target. Hosts compile against the separate `renderer-api` module and submit
`SceneTransaction` plus `RenderFrameRequest` through `RayTracingRenderer`. The backend consumes
those facts and returns `GpuFrameLease` through an explicit external-memory and synchronization
contract.

## Public Contract

```java
try (RayTracingRenderer renderer = RendererBootstrap.open()) {
    renderer.apply(sceneTransaction);
    renderer.submit(frameRequest);
    GpuFrameLease frame = renderer.acquireLatestFrame();
    if (frame != null) {
        try (frame) {
            // Import exported handles and wait for the renderer's acquire signal.
            frame.memoryHandle().markImported();
            present(frame.descriptor());
            // Release only after consumer GPU work has completed.
            frame.release(new GpuFrameLease.CpuCompleted());
        }
    }
}
```

`RendererBootstrap.open()` selects an installed compatible backend and never silently falls
back to a host renderer. Provider registration occurs only after the Vulkan provider implements the
complete scene, frame, lease, diagnostics, and shutdown contract; no partial provider is published.
`close()` stops new work immediately and releases native resources in reverse ownership order after
all acquired GPU frame leases have supplied consumer completion and closed.

## Gates

```powershell
$OutputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
[Console]::InputEncoding = [System.Text.UTF8Encoding]::new($false)
$env:JAVA_TOOL_OPTIONS = '-Dmcvulkanrt.renderer.logLevel=WARNING'
.\gradlew.bat :renderer-core:check :renderer-core:rendererCoreContractGate --no-daemon --console=plain
.\gradlew.bat :renderer-core:rendererCoreNativeGate --no-daemon --console=plain
```

The native gate requires a Windows Vulkan RT device. It verifies real independent Vulkan dispatch,
dynamic BLAS/TLAS and material updates, cutout/fluid/sky workloads, GPU-shared output, and the
1920x1080 completed-frame throughput floor. CPU frame readback remains diagnostic-only.

## Boundary Rules

- Core scene data is renderer-owned and immutable at handoff boundaries.
- GPU resources use stable slots and bounded frame resources; updates use dirty ranges or
  scatter-style incremental uploads rather than whole-world rewrites.
- Host presentation is an outer compatibility concern. `renderer-core` exports GPU ownership facts;
  it does not accept a host `RenderTarget`, command encoder, swapchain, or game object.
- JFR/causality and resource ownership data remain in core so performance and lifetime evidence do
  not depend on host logs.

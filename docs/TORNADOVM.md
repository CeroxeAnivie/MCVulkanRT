# TornadoVM 评估

## 结论

TornadoVM 对这个项目有参考价值，但不适合作为硬件 RT 后端核心。

## 原因

TornadoVM 适合把部分 Java compute kernel 编译到不同执行设备上运行，但本项目需要的是完整 graphics / ray tracing control：

- Vulkan instance / device / swapchain 所有权。
- Ray tracing acceleration structure。
- Shader binding table。
- Ray generation / miss / closest-hit / any-hit shader stage。
- 和 Minecraft render loop、window surface、framebuffer 的同步。
- Temporal accumulation、denoising、final present。

这些是 Vulkan RT 或 DXR 的职责，不是 TornadoVM 的职责。

## 可接受用途

TornadoVM 后续可以作为独立实验工具：

- CPU-side mesh preprocessing benchmark。
- Light probe preprocessing 实验。
- 离线 scene conversion prototype。

但在 profile 证明之前，不允许进入 frame-critical renderer path。

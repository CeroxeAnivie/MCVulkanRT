# 本轮性能验收（2026-10-29）

本轮功能自动验证通过，300 FPS 性能目标未通过。最终移动场景为 177.46 FPS，与接手前最佳 177.61 FPS 基本持平，不能认定有性能收益。按用户要求，验收并列出剩余热点后停止，不再修改实现或重跑基准。

## API 还是 MC 侧的问题

当前有证据支持的主要问题是 MC 接入层与 API 的同帧同步交付链路，不能归为单方问题，也没有足够证据判定 API 内部算法有性能缺陷。

- MC 接入层提前提交 RT，但最终合成仍必须取得当前帧结果。本轮把提交等待与完成轮询移至后台，没有消除合成点的依赖，所以主线程忙等热点消失后，整体 FPS 仍基本不变。
- 实际加载的是固定的 RTRendererAPI 6.0.4。其 `VulkanFrameInterop.pollLatestFrame()` 交付 CPU 已观察到 producer fence 完成的图像，外部图像所有权交接后，MC 的 OpenGL 消费端才能继续排 copy/composite。现有专家接口没有直接覆盖提前排入 OpenGL GPU 等待的完整交付路径。
- API 内置 Vulkan presenter 的 timeline 快路径用于其 Vulkan swapchain，不能直接等同于 MC 的 OpenGL 外部图像消费路径。进一步减少这段 CPU 同步往返，需要 API 互操作接口与 MC 消费端协同调整；现有数据不能保证调整后的收益。
- MC 原生 OpenGL 绘制、区块数据准备、图集映射及呈现也占用时间。GPU trace 平均 2.5829 ms，整帧平均 5.635 ms；两者之差不能全部归给 API，也不能全部归给 MC。

未获得 API 内部逐 dispatch 的完整 CPU 事件，因此无法给出两侧的精确耗时占比。这里的归因适用于此次使用的 6.0.4，不用于评价 API 仓库尚在开发的 7.0 实现；本轮没有修改 API 源码。

## 最终有效结果

场景：1920×1080 原生输出、960×540 RT、Amplified 种子 20261025、视距 12、模拟距离 5、相同 236 格移动路线、无限 FPS、VSync 关闭、介质暂关。

| 指标 | 结果 |
| --- | ---: |
| 连续移动 FPS | 177.46 |
| 平均帧时间 | 5.635 ms |
| P50 / P95 / P99 | 4.712 / 10.903 / 23.377 ms |
| 最大帧时间 | 45.742 ms |
| RT 管线墙钟延迟，含等待 | 4.215 ms |
| 移动窗口 GPU trace 均值 | 2.5829 ms，2688 个 GPU 样本 |
| 移动回退 / 等待状态 / 异常状态帧 | 0 / 0 / 0 |
| 移动 traces / exact reuses | 2658 / 0 |
| 全运行提前提交 / 呈现 / 丢弃 | 7716 / 7716 / 0 |

移动窗口记录 2657 个显示帧，trace 数多 1 来自采样边界。等待状态帧为 0 仅表示没有进入基准定义的等待回退状态，不表示没有同步等待。

静态结果 491.10 FPS 包含大量 exact reuse（760 traces、3186 reuses），不作为移动 RT 性能。最早旧 JAR 的 128.88 FPS 是历史累计对照，不能将累计改善归于本轮。中间不同运行的波动值也不作为本轮收益。

## 验证结论

- 普通单元测试 52 个，0 failure/error/skipped；`test build verifyRendererRuntime` 通过。
- 投影深度原生测试覆盖普通、jitter、oblique fallback、广角近远平面，共 4440 个命中像素；lighting 逐字节相同，depth 容差 2e-6。
- Traversal equivalence 覆盖介质开关、阴影 RGB、GI、密集粒子、负区块与资源移除对照，通过。
- GPU completion 原生测试覆盖 16 个准确序号帧、lease 清空及 abandoned handoff 排空，通过。
- 真实客户端自动检查输出 `MC_CPU_ATLAS_EQUIVALENCE_OK: checks=31975`；full/reference/direct/indirect 对照新增裁白像素为 0。该有限自动检查不等同完整人眼画面验收。
- 本轮客户端正常保存并退出，日志包含 `Stopping!` 与 `BUILD SUCCESSFUL`，退出停顿在本次运行未复现。
- 构建与单元测试临时使用 `-XX:TieredStopAtLevel=1` 绕过编译器崩溃；性能 GameTest 未使用该参数。配置仅在本机环境中，不写入项目。

## 剩余热点

1. **同帧交付依赖仍存在。** 后台 admission、CPU 观察 GPU 完成、Vulkan/OpenGL 所有权交接与最终合成仍有串行部分。`gpu-wait-interop` 的 2600 个超过 1 ms 事件平均 3.095 ms；`frame-admission` 的 372 个超过 1 ms 事件平均 3.364 ms。两类时间存在重叠，不能相加，亦不能视为纯 GPU 耗时或全帧平均。
2. **RT 执行本身。** 移动 GPU trace 平均 2.5829 ms；300 FPS 的整帧预算为 3.333 ms。即使按完全串行预算粗看，其余工作也仅剩约 0.75 ms；这不是对可实现 FPS 的严格上限预测。
3. **MC 原生 GL 绘制与区块准备。** 渲染线程活动栈样本中，单 draw / multi draw 分别约 13.1% / 4.5%，区块 slice 的 HashMap 查询约 4.1%，`prepareChunkRenders` 约 3.2%。
4. **图集映射与场景更新长尾。** `AtlasReader.Atlas.find` 活动栈样本约 9.5%；`scene-sync` 的 125 个超过 1 ms 事件平均 2.359 ms。动态光束采集活动栈样本约 3.6%。
5. **呈现与外部同步。** `SwapBuffers` 活动栈样本约 5.4%，外部 semaphore signal / wait 约 3.6% / 1.8%，另有 fence 与 lease 回收成本。

活动栈采样比例不是精确墙钟耗时占比；阻塞等待不会按相同方式被抽样。现有事件尚不足以把以上各项拆成可直接相加的整帧预算。

## 为什么本轮优化没有收益

移走忙等改变了 CPU 在哪里等待，没有解除最终合成对当前 RT 帧的依赖。投影矩阵局部计算优化虽通过正确性对照，也没有证明显著实景 FPS 收益。这说明局部成本下降没有转化为关键路径缩短，不能据此断定问题无解。

硬件调度、缓存、世界流式更新与系统负载使实测存在波动，因此性能实验需要验证明确假设，并报告测量范围和不确定性。此前把单轮波动说成收益的证据不足；本轮按“未证明收益”验收。

此前低 GPU 利用率截图恰逢限帧选项错误：500 被校验回退为 120，已改回 MC 的无限帧命名常量 260。该截图不能用于解释最终无限帧结果，当前也没有最终基准同步采集的 GPU 利用率遥测。

## 证据与产物

- 最终移动数据：`dynamic-motion-rt.txt`、`dynamic-motion-rt.csv`。
- 动态窗口热点：`motion-hotspots.txt`、`McMotionHotspots.java`。
- 运行与测试日志：`mc-async-admission-performance.log`、`mc-async-admission-gate.log`、`mc-depth-optimization-gate.log`、`mc-final-acceptance-build.log`。
- API 版本与产物哈希：`local-renderer-resolution.json`、`artifact-sha256.json`。
- `costs.md` 含全运行及静态阶段抽样，不能将其全运行均值代替移动阶段数据。
- 原始 JFR：`<local-root>/code/MCVulkanRT/run-client/clientGameTest/diagnostics/render-cost/20261029-115156/render-cost.jfr`，SHA256 `b0bb4e89ad9b7ee78c9568e50d9cd34065d53e4d1e0e17cfe5f0fa7653382b1c`。
- 最终 JAR：`<local-root>/code/MCVulkanRT/build/libs/mcvulkanrt-0.8.0.jar`，SHA256 `3f36407400849ae00b1b310ba8cdfaa5cecc3b8fb6a7291acb01fab00cad1c3b`。

代码与本报告留在工作树，未提交、未推送。收尾仅整理现有证据，没有继续运行性能实验。

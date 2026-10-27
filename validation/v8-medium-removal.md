# V8：旧介质删除检查点

日期：2026-10-27。状态：完成本次删除及验证，新介质实现尚未开始，**不是 V8 完整功能或性能验收**。

## 后续硬约束

用户已允许并执行过一次旧介质实现整体删除，随后明确要求：“你删除过一次了，下次禁止删除。”
这次删除到此收口，后续不得再次整体删除、删掉重来；新介质能力只能增量构建、修复和验证。
继续单线程推进，不开子代理，不使用 computer use。

## 保存的完整历史

- 完整 V7：`b0c9634e57779bb590f6ccd89c147133e02c045d`，已推送 GitHub。
- 删除前 V8 诊断检查点：`3d852069`，已推送同一分支。
- 本次继续使用当前分支 `codex/v3-native-play-performance`，没有创建新分支。

## 本次删除范围

共删除 15 个旧介质专用源码、测试及参考资源文件：`MediumScene`、`terrain_transport.glsl`、
`MediumLightingChecks`、`MediumGeometryTest`、`MediumLightingTest`、`TerrainShaderCostProbe`、
`V7ShaderEquivalenceTest` 及 8 份旧 shader-reference-v7 资源。

同时移除 CPU 体积生成与变更跟踪、路径介质状态、折射/体积散射调用、天气介质参数、
专用质量参数、禁用介质的临时诊断开关，以及旧光学输出与合成。
CPU 输出尺寸、RT 各阶段和原版合成共同改为三面板：直接光增益、线性间接光、receiver 深度。

保留普通材质 roughness/metallic/transmission/IOR 描述、透明表面阴影透光、GI、普通阴影、
太阳/月亮/天气亮度、原版距离雾、玩家与实体照明、第一人称手部链路和动态质量选项。
`LightVolumes` 是动态光源分布，发光流体查询服务于岩浆等光源；这些不是旧介质输运代码。
原版水/玻璃绘制及现有人工场景数据继续保留，场景数据仅作为以后覆盖清单。
当前不具备额外 RT 介质折射或体积散射，不能宣称它们已恢复。

## API 与构建验证

API 源码和本地依赖未修改，仍从本地 staging 仓库解析 6.0.4。构建核验值：

| 模块 | SHA256 |
| --- | --- |
| renderer-api | `364c30857fa85277798ef5553abeb173950d75a980d01b088f681e0829f63ef3` |
| renderer-core | `a05ec5fba75a4b87165269e03f60f017fb5806fc1463948d3fd804e9eff30d26` |
| renderer-nvidia | `acf504d2f102c1141d50836b33a86f736a801aae78fcb11611da5aec400281b9` |

执行离线、单 worker 构建：`build verifyRendererRuntime nativeSmoke`，42 秒成功。
41 项单元测试及 9 项原生 GPU 测试通过，失败/错误均为 0。
覆盖普通 RT、漫反射间接光、透明材质透光/不透明遮挡、动态彩色光源移动退场、遍历等价等。
四个新 SPIR-V 阶段通过 `spirv-val --target-env vulkan1.2`。
当前 0.8.0 主 JAR 和源码 JAR 均没有旧 transport、no-media 变体或旧介质类/参考资源残留。
历史版本构建产物未清理。

产物：`build/libs/mcvulkanrt-0.8.0.jar`。
SHA256：`3a653ca46fe5f44b3e9dfe806d3fc2eb96418334ec5865c94b7bef4b94430fb5`。

## 删除后的真实复杂地形验证

执行 `runClientGameTest -PperformanceProbe -PrtOnly -PbenchmarkWidth=1920 -PbenchmarkHeight=1080`，
使用同一份本地 API 6.0.4，无临时禁用介质开关；没有重跑原版基线。
放大地形种子 20261025，valley 相机 `(0.5, 101, 112.5)`，yaw 135、pitch 45，
视距 12，637 区块，1920×1080 原生输出，960×540 RT 采样，GI 2 样本/6 格/0.35。
本轮 1,023 meshes、732,236 triangles。该复杂场景整体样本与前轮有小幅几何数量差异。

| 指标 | 结果 |
| --- | ---: |
| 采样窗口 | 8.039 秒 / 2,658 帧 |
| 游戏 FPS | 330.62 |
| 平均帧耗时 | 3.025 ms |
| p95 / p99 | 9.800 / 12.043 ms |
| 最大帧耗时 | 61.719 ms |
| >16.7 / >25 / >33 / >50 ms | 9 / 5 / 3 / 1 帧 |
| RT active / waiting / fallback | 2658 / 0 / 0 |
| unexpectedFrames | 0 |
| freshly traced / exact-input reused | 446 / 2213 |

traced/reused 是区间边界累计快照，其和可能比采样帧数多一。
330.62 FPS 包含输入完全相同情况下的结果复用，不等于每一帧重新追踪的 GPU 吞吐量。
日志中的 RTms=1.282 是摊销接入/交付耗时；JFR 中 446 次 GPU 等待均值为 5.753 ms，
也不能把等待时长当成 GPU timestamp。区间内 6 次 GC pause，最大 10.112 ms；
单次 GPU 等待最高 40.123 ms，长帧问题仍需后续处理。

客户端测试以 `MCVULKANRT_PERFORMANCE_PROBE_OK` 结束，构建 1 分 40 秒成功。
自动生成的截图已检查，没有观察到三面板拼接或合成错位；这不替代后续完整人工验收。
本轮 API 初始化 1,303.122 ms，未控制驱动缓存状态，不作为首次冷启动指标。

原始帧汇总和逐帧时间保存在 [v8-medium-removal](v8-medium-removal/) 目录。
完整本机日志：`C:/Temp/mc-v8-medium-removal-build.log`、`C:/Temp/mc-v8-medium-removal-client.log`。
JFR：`build/v8-medium-removal-client.jfr`。
截图：`run-client/clientGameTest/screenshots/0000_complex-valley-1920x1080-rt.png`。

此前仅禁用旧介质的诊断为 297.01 FPS；完整旧介质为约 2 FPS。
不同轮外部 GPU 负载未固定，不能用这些数字计算精确优化倍数。
本次明确移除了介质功能，因此也不能将它认定为保持完整功能后已经达到 V8 的两倍帧耗时目标。

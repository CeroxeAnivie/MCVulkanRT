# RTXPT 7.0.1：Minecraft 接入验收

2026-11-02。Maven Local 7.0.1 已接入，普通单测、真实 MC smoke、原生共享帧验证和最终构建均通过。正常昼夜不再触发几何导出或 native scene reload。复杂动态场景的性能和移动画质仍未完成验收。

## API 定位与本次变化

RTRendererAPI 是宿主无关的通用 Java 渲染合同。应用提交资产、实例、灯光、相机与环境；Vulkan 提供通用图形／计算／RT，RTXPT 接管完整 3D 路径追踪。公共模型不包含 Minecraft 区块、方块或粒子字段。

本次读取了 API README、`docs/quality/rtxpt-incremental-lighting-701.md`，并核对 Maven Local sources.jar 和实际运行 JAR。7.0.1 保留原有 `EnvironmentState` / `SceneLight` / `SceneTransaction` 提交方式，将环境和完整灯光状态从结构重建中拆出。原生层合并、上传灯光并失效有关历史，处理 buffer 扩缩容及跨队列退休；不是只给 Java 增加一个空接口。结构、材质、纹理、网格等变化仍走完整导出路径。

官方文档覆盖两条 lighting input 及 POINT / SPOT / DIRECTIONAL 的完整字段；本项目这轮只验收实际使用的 `SCENE_ANALYTIC` 路线。MC 没有逐字段重跑 API 自身的完整支持矩阵。

`renderer-api` 的 7.0.0 和 7.0.1 二进制 SHA-256 相同。新增 `RtxptAccess.lightingTimings()` 位于可选 RTXPT 模块，其记录是实际 native 执行证据，上传记录时间是 CPU 时间。

未修改 API 源码、DLL 或 Maven 发布物。项目内的版本绑定桥继续借用 RTXPT 的 D3D12 共享纹理／fence，把颜色交给 MC OpenGL 窗口，没有启动 Vulkan 合成器。后续若要修改 API，仍须按通用合同问题另行提出理由和方案。

## MC 接入与诊断

- 编译、运行及嵌套依赖统一为 7.0.1；最终 JAR 的 Fabric 清单仅嵌套 api / rtxpt 两个模块。
- 介质保持禁用，诊断 HUD 默认开启。配置为 1 SPP、RR Quality、SCENE_ANALYTIC、无 SHaRC / ReSTIR，FG 和低延迟关闭。
- 每 250 ms 读取 native lighting telemetry。首次及退出前最后一个不足 250 ms 的区间也记录，关闭／换世界清零该 session 的差分基准。
- 多帧累计上传时间不放入某一帧的 CPU 子阶段；在总报告中单列实际上传总时间和每次均值，避免重复减去父阶段时间导致排名失真。
- CSV 使用有界 ring 和后台写入；smoke 跨过新的 telemetry 快照后才开始昼夜窗口。成功标记在全部行为断言之后输出。

## 实际检查

所有重任务顺序运行，使用 Windows Job 限制进程树，Gradle 使用 `--no-daemon --offline`。代理只存在于运行进程环境中。

| 检查 | 结果 | 进程树峰值 commit（GB） |
| --- | --- | ---: |
| 首轮普通单测 | 56 项，失败／错误／跳过均为 0 | 1.904 |
| 首轮真实 MC smoke | 新帧、相机、resize、灯光、昼夜、生命周期通过 | 5.326 |
| nativeSmoke + build + verifyRendererRuntime | 共享像素／resize／重开及依赖核对通过 | 2.884 |
| 最终 test + runClientGameTest -PrtxptSmoke + build + verifyRendererRuntime | 56 单测及修改后的完整 MC smoke 通过 | 5.360 |

最终进程树日志为 `build/rtxpt-701-final-acceptance.log`，native 日志为 `build/rtxpt-701-native-build.log`。runner 为宿主预留 0.5 GB，子进程树 commit 上限为 9.5 GB；本轮始终低于用户给定的 10 GiB 总上限。

MC 使用 260（无上限）、VSync 关闭、仅最小化节流；实际日志为 `setting=260, effective=260, throttle=NONE, vsync=false`。固定时间的 15 秒稳态有新帧，场景导出为 0。

最终正常昼夜窗口记录如下。这些是执行计数，不是帧率成绩：

| 新渲染帧 | 场景导出 | native scene load | 灯光批次 | 实际上传 | 历史失效 | CPU 上传命令记录 |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 984 | 0 | 0 | 969 | 969 | 969 | 3,691,700 ns |

窗口硬断言要求导出和加载均为 0，批次、上传、历史失效均增加，并且仍有新帧。夜间火把与荧石开关分别使 176,318 / 176,477 个 ROI 像素明显变亮，同时保留超过 23,000 个近似不变像素；截图可见照明和遮挡阴影。这是场景相关的视觉检查，不是物理光度或完整光学验收。

原生互操作测试运行两个 session，每个依次经过 320×180 → 480×270 → 320×180。六次共享颜色与 native capture 比较的最大通道误差均为 0。GPU 同步后才做测试用回读；正常出帧路径不回读 CPU 图像。MC 停止时 `trackedSections=0`，CompiledTerrainStream 不再跟踪地形区块。

最终 [灯光 CSV](rtxpt-701/rtxpt-lighting.csv) 共 47 行：23 次实际导出／加载，1,022 次批次／上传／历史失效，上传命令记录总计 4,411,200 ns。逐行差分求和与末行 native 累计计数一致；23 条导出元数据也一致。总报告中没有丢弃诊断行或无效 scope。

## 耗时排名与性能口径

最终启动前 5 次 GPU 采样的峰值为 **75%**；首轮为 24%，更早的预检查为 32%。均超过 10%，因此不使用绝对 FPS、提升倍数或两轮计时差异证明性能。

[全链路排名](rtxpt-701/costs.md) 保留全部 CPU 阶段、GPU 跨度与实际灯光计数；[无导出帧排名](rtxpt-701/costs-steady.md) 有 354 个采样帧，步长为 16。后者包含固定时间和昼夜变化的无导出帧，不等于一段固定光照 benchmark。

| CPU 阶段，按 self 排序 | 平均 self ms / 采样帧 | 平均 inclusive ms / 采样帧 |
| --- | ---: | ---: |
| FRAME（未细分的 MC 帧工作等） | 1.826784 | 5.140797 |
| RTXPT_NATIVE_FRAME（含原生同步） | 1.309613 | 1.309613 |
| LEVEL_RENDER | 0.911163 | 2.516627 |
| GAME_RENDER | 0.797386 | 3.314013 |
| EXTERNAL_COPY | 0.091346 | 0.091346 |
| RTXPT_SUBMIT | 0.067575 | 1.377188 |
| DYNAMIC_LIGHTS | 0.028677 | 0.028677 |
| WORLD_RT | 0.026087 | 1.593364 |
| BLOCK_LIGHTS | 0.021590 | 0.021590 |
| TERRAIN_SYNC | 0.014651 | 0.014651 |

这张表只用于本次运行内定位成本。CPU wall 包含等待，inclusive 相互包含；FRAME self 不是采集器开销。GPU 时间单列，跨队列跨度不能相加，也不能与 CPU 相加。RTXPT GPU 平均值包含启动和重载，不作为稳态 shader 开销。

原始 [CPU](rtxpt-701/cpu-stages.csv)、[GPU](rtxpt-701/gpu-stages.csv)、[帧记录](rtxpt-701/frames.csv)、[导出原因](rtxpt-701/scene-exports.csv) 和 [启动前 GPU 采样](rtxpt-701/gpu-baseline.csv) 一并保存。

## 仍需验证的画质与动态成本

昼夜下 984 帧对应 969 次历史失效，需要继续检查它对时间重建稳定性的影响。已核对 MC `SkyRenderer.extractRenderState`：SUN_ANGLE、MOON_ANGLE、SKY_COLOR 都使用 `partialTicks`，接入侧直接提交这些逐帧状态。这是持续变化的输入，不是帧率被 120 锁死。当前证据不能证明频繁历史失效就是模糊的唯一原因，尚未做等条件的时间累积画质 A/B。

实际 RR 渲染分辨率是 720×405，输出为 960×540；本次保持原配置，未将这一轮称作原生分辨率清晰度验收。[昼夜截图](rtxpt-701/evolving-daylight.png)、[火把关闭](rtxpt-701/night-torch-off.png)／[开启](rtxpt-701/night-torch-on.png)、[荧石关闭](rtxpt-701/night-glowstone-off.png)／[开启](rtxpt-701/night-glowstone-on.png) 和 [resize](rtxpt-701/resize.png) 可直接检查。

真实世界大量几何／材质／纹理变化仍可能触发完整导出。离屏实体遮挡、复杂发光形状、大量光源、特殊投影、长距离移动及画质稳定性没有被这轮小型平坦世界 smoke 覆盖。透明地形、粒子、手部、UI 仍走 MC 后续通道，不能当作 RTXPT 透明介质验收。

## 制品

`build/libs/mcvulkanrt-1.0.0.jar`：

```text
e4f9f58c01b7665bb3d4a397813f2febe697efb75ab7d05ede0b3254591f8372
```

Maven Local 解析结果：

```text
renderer-api:7.0.1   d229d42e511411296c082a2c63fd10b7945326dc6da9d7adedbbd5154ae63d68
renderer-rtxpt:7.0.1 a7f0c7735abadfc60072761c4ddf3befc568edbfaf1648c5265a6444c7776ca7
```

Fabric Loom 会给嵌套 JAR 增加加载元数据，其整包 hash 不应直接与 Maven 原包混比。版本和计数摘要见 [acceptance.json](rtxpt-701/acceptance.json)。本次没有覆盖现有 HMCL 客户端、启动器配置或存档。

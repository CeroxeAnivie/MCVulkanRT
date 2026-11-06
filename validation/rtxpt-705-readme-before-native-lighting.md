# MCVulkanRT 1.0.0 · RTXPT 7.0.5 集成验收

Minecraft 26.2 Fabric 客户端渲染接入。当前从 Maven Local 使用 `renderer-api` / `renderer-rtxpt` **7.0.5**，由 RTXPT 生成完整世界颜色与 coverage，再通过 D3D12 共享纹理与 fence 交给原生 OpenGL 窗口，与 MC 已绘制的天空进行线性预乘合成。介质禁用，诊断 HUD 默认开启；没有启动 Vulkan 合成器。

**7.0.5 完整验收尚未通过。** 普通世界约 15.9 万个灯光采样点时，18 个灯的结构增量触发整组拆卸，native lighting 约 17.85 秒；原生栈已锁定 `SceneGraph::UnregisterLeaf` 的逐灯查找／vector 移除。单点灯自动分支还缺预编译 shader。旧 7.0.5 交接文档已按用户要求删除。v2／v3 保留为用户认可的画质和流畅性双重历史基准。

旧 7.0.6 需求文档已按用户要求删除。当时目标是复用旧架构的高效分工，让 RTXPT 消费宿主主表面并计算必要光照，同时修复全部已知 7.0.5 问题；包含输入输出、RR、稀疏源、双向 GPU 互操作、诊断和完整验收。此历史记录中的运行依赖为 7.0.5，不表示当前接入状态。

7.0.0 的昼夜变化全量重载问题由官方通用 7.0.1 后端功能承接：环境和完整灯光批次可独立提交，沿用 `EnvironmentState` / `SceneLight` / `SceneTransaction` 公共语义，关联缓存历史失效。正常昼夜 smoke 已通过：984 个新帧，0 次场景导出、0 次 native scene reload，969 次实际灯光更新。此项目未修改 API 源码、DLL 或 Maven 发布物；复杂动态场景和时间累积画质仍需继续验收。完整证据见：

- [MC 接入审查与验收](validation/rtxpt-700-mc-audit.md)
- [7.0.1 接入验收](validation/rtxpt-701-mc-acceptance.md)
- [迁移前 6.0.4 README 原文](validation/6.0.4-readme-before-rtxpt.md)，保留原有修改和历史说明，不能当作 7.0.0 的当前实现。

## 当前接入

推崇合适的歪门邪道，前提是正确性、可检查的代码和完整生命周期：

- 在 MC 接受编译网格的生命周期采集地形，不每帧重建 raster 视锥资产集；ViewArea 退休后拒绝迟到提交。
- 借用 MC 的 ModelPart 局部网格和现成姿态。实际写入顶点数量一致才替换重复解码；不支持的变换／consumer 保留原生最终顶点路径。
- 借用原生图集和动画时钟，只复制使用中的 sprite。RTXPT 网格去重忽略其不使用的 vanilla lightmap，仍保留真实颜色、UV、姿态和几何变化。
- 从 MC 方块动画调用链标记装饰粒子的真实来源，避免火把本体与火焰粒子重复造世界点灯；独立动态光源继续采集。
- 发光方块使用 MC 原生 shape 的六个面外采样点，避免中心灯被自身遮挡。这是有阴影的离散近似，不是连续面光源或物理功率标定。
- 每帧生成新的 RTXPT 帧，GPU wait/blit/signal 交接，无常规帧 `glFinish`、CPU 图像回读或缓存旧帧。resize/close 先释放消费侧，再退休生产侧。

默认配置为 **1 SPP、RR Quality**、`SCENE_ANALYTIC`、无 SHaRC / ReSTIR、FG 与低延迟关闭。RR 保持默认开启。`-PrtxptReconstruction=sr|sr-nrd|native` 仅供显式诊断对照，纯 SR 不包含独立降噪。7.0.5 的几何／纹理／材质局部更新走 retained 资源批次，环境和灯光增量更新不要求全量导出。使用 MC 的原生照明事实，独立保留可见天空和太阳。RT 成功呈现后跳过重复的原版透明地形及圆形贴地影；手部和 UI 继续由 MC 绘制。相机特殊投影、复杂动态场景及透明 feature 的完整语义仍须单独验收。

7.0.5 已按请求返回 2560×1600，旧 `RtxptHostWindowMixin` 已移除。自动验收使用隐藏 GameTest 窗口的虚拟 framebuffer 验证 2560×1600 输出，不显示、置前、抢焦点或切用户前台全屏；它不等同于真实全屏切换验收。已完成的真实全屏记录中，Win32 GLFW 可有屏幕外额外一行，MC／RT 可见输出仍为 2560×1600。普通客户端跟随实际 MC 渲染目标。

## 帧率与计时

MC 26.2 用 **260 表示无上限**，仅有效值小于 260 时调用限帧器。旧 RTXPT 验收代码曾设为 120，已修正为 260、VSync 关闭、仅最小化时节流；普通客户端遵循玩家设置。默认 AFK 策略还会在一分钟无输入后降到 30、十分钟后降到 10。

HUD 显示 MC FPS、RTXPT 接入耗时、累计 GPU 时间、有效帧率上限、VSync、节流原因和耗时排名。CPU 含同步等待，不能当成纯 GPU shader 时间；包含耗时不能直接相加。

启动前使用 `tools/Measure-GpuBaseline.ps1` 记录 GPU 负载。**初始负载超过 10% 或未记录基线，只分析阶段相对耗时占比和热点排名，不用绝对 FPS 或帧率倍数判定性能。** 历史 7.0.1 的[全链路排名](validation/rtxpt-701/costs.md)和[无导出帧排名](validation/rtxpt-701/costs-steady.md)不代表 7.0.5 的性能。

诊断写入运行目录下的 `diagnostics/render-cost/<时间>/`：

- `costs.md`：全程 CPU self / inclusive 排名与 GPU 累计跨度；
- `costs-startup.md` / `costs-reload.md` / `costs-steady.md` / `costs-waiting.md`：分阶段 CPU 排名；
- `scene-updates.csv`：场景事务的资产变化数量和 revision；
- `rtxpt-lighting.csv`：实际场景加载、灯光批次、上传命令记录时间和历史失效的增量及累计计数；
- `rtxpt-retained.csv`、`rtxpt-submits.csv`：资源复用、实际更新阶段和历史动作；
- `cpu-stages.csv`、`gpu-stages.csv`、`frames.csv`：原始采样；
- `gpu-baseline.json` / `.csv`：通过环境变量 `MCVULKANRT_GPU_BASELINE` 指定的启动前采样副本。

`costs.md` 按 CPU self 时间排序列出完整采样链路，并独立列出 GPU 时间戳阶段；HUD 默认显示最耗时的前三个 CPU 阶段。灯光上传命令记录单列总时间和每次上传均值：它跨多个帧采集，是 API 测得的 CPU 时间，不参与逐帧子阶段排名，也不是 GPU 执行时间。`FRAME_LIMITER` 单独记录 MC 限帧器等待。诊断使用有界 ring 与后台写入，渲染线程不写 CSV。

F8 控制诊断总开关，F9 切换摘要／深度。CSV 默认每段 8 MiB、保留 4 段，可用 `mcvulkanrt.costCsvMiB` 和 `mcvulkanrt.costCsvSegments` 调整。深度 JFR 以 64 MiB／10 分钟滚动，`mcvulkanrt.NativeSubmit` 关联提交序列、相机、尺寸、线程 CPU 时间和原生采样。诊断开关会重建一次 provider session，以真正停止固定于创建时的 GPU 查询。

原生热点采样工具为 `tools/Invoke-RtxptCpuProfile.ps1`，须通过有界 runner 启动；先自检同用户原生栈解析，再以 `-Mode Showcase -SymbolsDirectory <匹配PDB目录>` 运行 RR 验收。采样器随客户端继承同一个 Job 上限，按输出尺寸分段；名字解析和文件写入在恢复目标线程后执行。`tools/Analyze-RtxptCpuProfile.py <输出前缀>` 生成相对栈占用排名，报告采样暂停开销，不能把采样占比当作精确的单次等待时长。常规客户端不启动此采样器。

## 构建与验证

Java 25、Fabric Loader 0.20.1、Fabric API 0.161.0+26.2。`renderer_version=7.0.5` 同时控制编译、运行和嵌套依赖，仅嵌套 api / rtxpt 两个模块；LWJGL、JOML、fastutil 复用 MC 版本。第三方许可见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

所有构建、客户端和辅助进程合计限制在 10 GiB 内，使用 `tools/Invoke-BoundedBuild.ps1` 的 Windows Job；Gradle 必须 `--no-daemon`，不并行启动第二个重任务。代理只设置在运行进程中，不写入项目。

通过有界 runner 执行的主要 Gradle 任务：

```text
test
runClientGameTest -PrtxptSmoke
nativeSmoke
build verifyRendererRuntime
```

`rtxptSmoke` 覆盖真实 MC 新帧、相机、刚性顶点核对、独立／重复粒子灯、960×540 ↔ 640×360、夜间火把／荧石开关、7.0.1 正常昼夜增量灯光的硬断言和停止释放。它要求环境变化期间无几何导出、无 native scene reload，并确认实际灯光 batch、buffer upload 和历史失效计数增加。`nativeSmoke` 核对共享帧与原生 capture 的像素，以及多轮 resize / session 生命周期。

历史 7.0.1 的测试结果记录在 [7.0.1 接入验收](validation/rtxpt-701-mc-acceptance.md)。7.0.5 小场景固定任务等待已消失，输出尺寸、native smoke、MC smoke 重试及关闭诊断启动已通过；普通世界被灯光结构更新卡顿阻断，RGB／侧灯流程被预编译缺项阻断，均未完整通过。使用 `tools/Invoke-RtxptValidation.ps1` 执行构建、严格预编译和后台客户端回归；客户端模式额外核对本轮最终成功标记，Gradle 退出 0 本身不代表验收通过。新增 `rtxpt-native-cpu.csv`、`rtxpt-native-gpu.csv` 和 `rtxpt-native-status.csv` 保留 API 分段证据，GL 等待入队、完成信号和 flush 单独计时。

当前制品为 `build/libs/mcvulkanrt-1.0.0.jar`，未擅自覆盖现有启动器配置和存档。

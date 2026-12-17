# 逐项关闭效果进行调试

MCVulkanRT 默认启用光照、介质和几何功能。日常调整和同场景对照可用[游戏内命令](render-settings.md)。下面的 JVM 参数用于从启动阶段复现问题。游戏内保存过的同名设置优先，排查时可用 `reset` 清除对应覆盖值。

## 通过启动参数关闭

在启动器的 Minecraft JVM 参数中加入对应的 `-D` 参数。值设为 `true` 时关闭该功能；不传参数时保留默认行为。

| JVM 参数 | 关闭的功能 |
| --- | --- |
| `-Dmcvulkanrt.disableCinematicAtmosphere=true` | 云层与光感，包括依赖该效果的雨面和矿脉微光 |
| `-Dmcvulkanrt.disableDirectionalSpecular=true` | 方向高光信号 |
| `-Dmcvulkanrt.disableSunPenumbra=true` | 太阳阴影半影信号 |
| `-Dmcvulkanrt.disableOpticalDiffuse=true` | 透光介质对接收表面的焦散光照 |
| `-Dmcvulkanrt.disableDielectricRadiance=true` | 玻璃、冰等介质的辐射信号 |
| `-Dmcvulkanrt.disableDielectricRefinement=true` | 介质命中细化 |
| `-Dmcvulkanrt.disableLiquidMedia=true` | 液体介质计算 |
| `-Dmcvulkanrt.disableLiquidSurface=true` | 液体表面几何与介质合成 |
| `-Dmcvulkanrt.disableLiquidBatching=true` | 液体边界批处理优化 |
| `-Dmcvulkanrt.disableShadowMotion=true` | 阴影运动信号 |
| `-Dmcvulkanrt.disableShadowReconstruction=true` | 阴影重建 |
| `-Dmcvulkanrt.dynamicLightsDisabled=true` | 实体、手持物品和粒子动态光源 |
| `-Dmcvulkanrt.localLightsDisabled=true` | 全部局部光源，包括区块光源和动态光源 |
| `-Dmcvulkanrt.featureGeometryDisabled=true` | 实体及模型部件的 RT 阴影几何 |
| `-Dmcvulkanrt.disableEarlyRtSubmit=true` | 渲染准备阶段的提前提交 |
| `-Dmcvulkanrt.disableStagedBufferReuse=true` | 已完成 GPU fence 的暂存顶点缓冲复用 |
| `-Dmcvulkanrt.hideHud=true` | 启动时隐藏状态 HUD；之后仍可按 H 切换 |

定位介质渲染问题时，可在同一场景用 `/mcvulkanrt dielectricRadiance off` 对照。每次只改一项，便于确定是哪一层影响结果。

Gradle 的 `runClient` 和 `runClientGameTest` 接收同名项目属性。例如 `.\gradlew.bat runClient -PdisableDielectricRadiance` 会关闭介质辐射，`-PdisableDielectricRadiance=false` 则保留该效果。玩家包默认请求 2× 帧生成，可用 `-Dmcvulkanrt.frameGeneration=false` 关闭。Gradle 开发客户端默认只呈现基础帧，传 `-PframeGeneration=true` 才请求帧生成。要替换本地交付桥或运行库，可分别用 `-Dmcvulkanrt.frameDeliveryProbe=<DLL>` 和 `-Dmcvulkanrt.frameGenerationSdk=<目录>` 指定，改完重启客户端。

`-Dmcvulkanrt.disabled=true` 会关闭整条模组 RT 路径，适合确认问题是否来自模组整体；它不等同于关闭某一种效果。

水体对照使用 `-Dmcvulkanrt.vanillaWater=true` 恢复原版水面。Gradle 启动可用 `-PvanillaWater`，准备 WaterSweep 时可用 `-VanillaWater`。

需要分别检查液面合成和 RT 介质信号时，使用 `disableLiquidSurface` 和 `disableDielectricRadiance`。

用 `-Dmcvulkanrt.scheduledLighting=false` 可以关闭 RTXPT 结果的调度交接，比较直接交接路径。调度交接默认开启，首帧完成后，OpenGL 和帧生成路径都可以提前接收本帧光照，两者都在呈现前确认原生提交成功。Gradle 启动可传 `-PscheduledLighting=false`。客户端固定使用顶点光照响应。

## 调整采样和等待

阴影采样默认缩放到窗口宽高的三分之一。用 `-Dmcvulkanrt.shadowScale=<1-5>` 调整倍率，默认值为 `3`；倍率越小，采样网格越大。提交给原生渲染器的帧超时默认是 `2000` 毫秒，可用 `-Dmcvulkanrt.timeoutMs=<毫秒>` 调整，范围为 `50` 到 `30000`。Minecraft 渲染线程的单次等待不超过 `2000` 毫秒，即使帧超时设得更大。Gradle 启动可分别传 `-PshadowScale=<1-5>` 和 `-PtimeoutMs=<毫秒>`。

## 日志和阶段计时

模组日志使用 `MCVulkanRT` logger。控制台/文件目标、编码、输出格式和日志级别由 Minecraft 启动器使用的日志配置管理；模组不另设一套日志输出目标。

默认不采集组件阶段计时。启动时加 `-Dmcvulkanrt.componentTiming=true` 后，采样窗口结束时会将摘要写到 DEBUG 日志。再加 `-Dmcvulkanrt.componentTimingFile=<CSV绝对路径>` 可追加 UTF-8 CSV 文件，列包含窗口、帧数、阶段、线程、纳秒、调用数、工作量、总毫秒和每帧毫秒。

直射光遮挡复用的对照实验可在候选端加 `-Dmcvulkanrt.sparseDirectVisibility=true`。它允许渲染器短期复用静态全不透明表面的太阳、月亮和天空遮挡结果。局部光照、介质追踪和不符合条件的表面仍逐帧计算。GPU 分段日志中的 `SparseDirectHistoryCold` 和 `SparseDirectHistoryReadable` 可确认候选路径实际生效。

逐帧记录需同时启用 `-Dmcvulkanrt.componentTiming=true`、`-Dmcvulkanrt.frameTrace=true`，并设置 `-Dmcvulkanrt.frameTraceFile=<CSV绝对路径>`。程序在计时窗口结束时追加帧间隔、相机角度和各阶段计数。没有指定文件路径时不会创建计时或 trace 文件。

排查液体吸收误改干区颜色时，从干燥场景启动并加 `-Dmcvulkanrt.checkLiquidDryIdentity=true`。液体合成会检查一次，`LIQUID_DRY_IDENTITY` 记录无液体可处理或同帧像素比对的结果。同帧比对需要 OpenGL，会同步读回画面。

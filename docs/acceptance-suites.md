# V4 人工与隐藏窗口验收（API 8.0.0）

先用 tools/Prepare-AcceptanceSuite.ps1 准备，构建退出后再用 tools/Start-AcceptanceSuite.ps1 启动。每轮使用新输出目录保存日志和验收证据，不覆盖历史证据。隐藏客户端使用本轮输出目录下的 `game`，不会读写 HMCL 的设置和存档。只有可见套件从用户级环境变量 `MCVULKANRT_ACCEPTANCE_DIRECTORY` 读取并校验 HMCL 26.2-RT-TEST 实例。默认总内存预算为 10 GB，其中进程树提交量上限为 9.5 GB，另预留 0.5 GB 给启动脚本。

- HiddenCombinedStress：隐藏窗口混合压测。默认在种子 20261025、视距 12、模拟 5、RT 除数 3 下持续飞行 600 tick，每 tick 水平前进 6 格。相机独立快速转动，路线用已加载区块的高度提前避障。报告累计位移、净位移、穿越区块和实际速度。`-LegacyCombinedStress` 可复测旧路线。
- WindowedCombinedStress：同一混合路线在前台运行，用于 FG 开关对照。启动时传 `-ShowWindow`，保持前台直到采样结束。此套件和 WindowedManual 的启动描述默认写入 `-Dmcvulkanrt.frameGeneration=true`。关 FG 的对照组在准备阶段加 `-DisableFrameGeneration`，启动描述会写入 `false`。隐藏套件默认写入 `false`。
- HiddenFastFlight：隐藏窗口；NORMAL 种子 20261025，原生创造飞行，视距 12、模拟 5、时间 9000、晴天冻结。默认 2560×1600，1.0.1 起 RT 除数 3，可用 `-ShadowScale 2` 显式复测历史精度。
- HiddenRainShadows：在隐藏窗口生成雨天、晴天和夜间截图。需要单看反射信号时，准备阶段加 `-DebugSpecularPlane`。
- WindowedManual：人工验收用，默认 1600×900。采样后停止自动移动并交还键鼠。H 显隐 HUD。创建本轮 `inspection-finished` 文件可结束验收。
- LightingCorrectness：隐藏窗口光照检查。
- VanillaWaterSmoke：隐藏窗口验证原版水面和近处烟雾的遮挡关系，分别覆盖普通和改进透明度两种设置。
- WaterSweep：复制指定的 1122 存档后隐藏运行，原存档不参与游戏启动。`-WaterSweepRoute` 可选 `ocean`、`ocean-up`、`ocean-floor`、`ocean-top`（真实海景），或 `pool-top`、`pool-top-open`、`pool-flow`、`pool-up`、`pool-up-night`、`pool-floor`、`pool-reload`、`pool-waterlogged`、`pool-side`（在副本内创建固定标记池；`pool-top-open` 在池顶标记板中心开天窗，用于区分遮光与有天光的池底照明；`pool-flow` 打开池壁让水流出，再冻结流体形状做重复采样；`pool-reload` 将相机传送离开以卸载池区块，再返回重载后采样；`pool-waterlogged` 在池内加入水浸木台阶，并沿 Z 轴穿过 z=240 的 section 边界采样；`pool-side` 从池内水平看向池外标记，并横穿水体所在的 section 边界，逐帧验证射线没有被内部封口挡住）。

可见套件使用游戏实例下的 `mcvulkanrt/frame-generation/FrameDeliveryProbe.dll` 和 `mcvulkanrt/frame-generation/streamline/`。也可以用 `-FrameDeliveryProbe` 和 `-FrameGenerationSdk` 分别覆盖。已有脚本的 `-EnableFrameGeneration` 仍有效。Gradle 直接准备可见验收时使用 `-PvisibleAcceptance`，`-PframeGeneration=false` 可关闭。

`pool-side` 采样完成后，用 RTXPT 信号纹素中心和同帧相机矩阵核对首命中是否落在池外水界面。该验证将光子距离与 Minecraft 碰撞射线到实体方块面的距离分开：

```powershell
python tools/Verify-WaterSidePhoton.py `
  --log build/acceptance/<本轮目录>/client.log `
  --camera build/acceptance/<本轮目录>/benchmark/pool-side-960x720-camera.csv
```

完整的 `pool-side` 路线应输出 `WATER_SIDE_PHOTON_PASS frames=88`。

流动水的自由表面可能是斜面，不能拿流体方块的体素边界代替真实首界面。需要检查逐光子命中时，给启动描述追加 `-Dmcvulkanrt.waterBoundaryDumpDir=<目录>` 和 `-Dmcvulkanrt.waterBoundaryDumpSections=<section列表>`。section 列表使用世界坐标并以分号分隔，例如 `-640/64/240;-624/64/240`，只导出指定 section，避免写出视距内所有水网格。将导出的 OBJ 传给：

```powershell
python tools/Verify-WaterPhotonMesh.py `
  --log build/acceptance/<本轮目录>/client.log `
  --camera build/acceptance/<本轮目录>/benchmark/pool-flow-960x720-camera.csv `
  --route pool-flow `
  --mesh <目录>/water_-640_64_240.obj
```

该检查也可用于 `pool-top` 和 `pool-waterlogged`。运行前设置 `RTR_DIELECTRIC_PROBE_MOTION` 启用逐帧光子读回，并对与射线相交的每个导出 section 重复传入 `--mesh`。验证器按同帧相机和信号纹素中心计算 OBJ 的最近物理边界交点；跨 section 的配对封口相互抵消，单边界面才计入首命中。

### 水体重做阶段 0–1 里程碑

从 `c47e00f6` 的原版水基线起步。关闭实验水时沿用原版水；本阶段只验收水体边界和遮挡，不把路径命中当作光学画质通过，也不启用波浪或焦散。

- 同一 `1.0.3` 候选的九条隐藏路线均捕获 88 帧。静水顶面、流动水和水浸台阶的每帧首界面均与导出的水网格一致，最大偏差分别为 0.00000685、0.00000255、0.00003140 格。池侧开口及区块卸载重载路线每帧均命中真实池侧界面。
- `pool-top` 的 88 条池底碰撞射线都命中黄色接收面。`pool-side`、`pool-up`、`pool-top` 和 `pool-top-open` 的连续帧检测未报异常跳变。Fancy 和 Fabulous 的近处烟雾分别通过 5001 和 2487 个前景像素的遮挡检查。
- `WaterMediumGeometryTest` 7/7 通过。候选 JAR SHA-256：`215DE0D1A08E2D0009AC9DAA7AE13B7C483889542462A37DEAF0D0AF6FA2B268`。

准备参数：-Suite、-OutputDirectory、-Width、-Height、-RenderDistance、-ShadowScale、-JvmHost、-GradleExecutable、-InitScript。原生启动器可从 RTR_JVM_HOST 或本机安装目录发现；描述文件校验其 SHA256。它仅负责启动 JVM，渲染依赖严格校验为 API/rtxpt 8.0.0。

当前路线固定全高 1/3：只缩小光照增益网格，不按距离降低采样密度；GPU 使用 RTXPT native-lighting，并通过 D3D12 共享资源和 fence 交给 GL。自适应预算、接收面队列、同帧重建和原生深度交接已从生产源码及测试入口移除。保留全部非介质视觉修复、资源快照复用和生命周期校验。

地形 RT 场景按已加载区块层的生命周期常驻，使用稳定网格和实例身份。相机转动不会撤销仍驻留的地形；区块替换、卸载和淡入可见性通过带版本的变化列表发布。消费者漏掉一轮发布时改用完整快照恢复，避免丢更新。全方向阴影几何仍受区块实际驻留范围限制，不把相机不可见直接当成无需投影阴影。

内部计时通过 mcvulkanrt.componentTiming=true 开启，mcvulkanrt.componentTimingFile 保存 CPU 阶段耗时与工作量。API 8 的生产链记录 native 任务、场景及光源更新、共享导入、GL 等待和完成信号入队；以本轮实际输出字段为准。历史 API 5 的 gpu.fixed.entryDependency / gpu.fixed.shade 属于已有基线，不把它们当成 API 8 已测出的 GPU 数据。GPU 执行时间不能与 CPU 包含等待的阶段直接相加。

启动：tools/Start-AcceptanceSuite.ps1 -Descriptor <本轮 launch.json>。人工验收额外传 -ShowWindow -TimeoutSeconds 0。准备命令不会打开游戏。

异常退出时先看本轮 `process-result.json`：有十六进制退出码、超时标记、实际提交上限和峰值；`JobMemoryLimitNotification` 表示启动器收到 Windows 的内存上限通知。没收到不代表一定没有触及上限，可结合 `memory.csv` 和 `client.log` 排查。旧的隐藏套件描述文件如果指向 HMCL，需重新准备。

代理等本机设置由调用进程提供，不写入仓库。

人眼验收和 FG 前台对照使用可见窗口。其余快飞、摇头、光照正确性和鼠标坐标回归在隐藏窗口运行。

启动器在开跑前保存三次 GPU 占用采样至 `gpu-before.csv` 和 `reference-policy.json`。任一次占用大于10%，或无法读取占用，则本轮标为 `internal-work-only`，继续追踪内部工作量与正确性，延迟和 FPS 绝对值不作性能参考。三次均不超过10%才具备性能参考资格；这不保证其他负载完全一致。不能用测试过程中的高 GPU 占用代替开跑前采样。

运行期间由独立 `nvidia-smi` 进程每秒写一条 `gpu-during.csv`：时间、GPU/显存占用、核心/显存频率、功耗、温度、显存用量、频率限制位、功耗上限/硬件过热/电源制动/软件过热状态。不进入游戏逐帧回调，启动器退出时关闭采样进程。没有 NVIDIA 工具或采样失败时仍继续游戏，错误保存在 `gpu-sampler-errors.txt`。占用率只表示驱动采样窗口内的活动，不能单独证明 RT 单元、显存带宽或整个 GPU 均已满载。

人工窗口接管后，`ManualWindowFocusMixin` 恢复 Fabric GameTest 取消的原生逻辑尺寸、帧缓冲尺寸和位置回调。鼠标继续使用原版 `MouseHandler` 的 GUI 坐标换算，不能按本机 DPI 硬编码倍率。这个补丁仅属于 gametest，不进入生产模组。

鼠标隐藏回归使用 `mcvulkanrt.manualGeometryCheck=true` 与 `mcvulkanrt.geometryOutput=<绝对路径>`：6 种尺寸（含 2560×1490）×3 种 GUI 缩放×9 个点。它先检查 GLFW 与 MC 尺寸，再通过实际注册的回调注入测试点，验证原版鼠标处理器的悬停和按钮命中；隐藏测试仅模拟焦点，不操作系统鼠标。该测试覆盖窗口变大、缩小和恢复尺寸；不把它称为可见窗口的最大化或跨显示器 DPI 人眼验收。

## API 8 隐藏 GPU 回归

### 水体连续帧

用 `-Suite WaterSweep -WaterSweepRoute ocean -WaterSweepSave <已关闭的1122存档目录> -Width 960 -Height 720` 准备，再用生成的 `launch.json` 启动。每条路线写入 88 帧：静止 12 帧、横移 64 帧、静止 12 帧，跨一个区块边界。RGBA8 行顺序从画面底部开始；同名前缀的 `-camera.csv` 记录逐帧相机矩阵和姿态。测试验证采样和接管状态；采到完整帧不等于画质通过。读回只在验收中运行，不作性能数据。

1.0.3 正常启动和 `WaterSweep` 默认启用效果水。加 `-VanillaWater` 可用同一份 JAR 跑原版水对照。验收会检查客户端实际使用的水模式，以及 RT 场景中发布的水体网格。加 `-WaterSweepTiming` 可关闭垂直同步、取消帧率限制并跳过像素读回，输出 87 个相邻世界帧的时间间隔。加 `-WaterSweepSkipOpticalDiffuse` 可关闭折射光照沉积，保留水体几何和相机折射。

### 彩色玻璃移动回归

从仓库根目录执行以下命令，验证在火把前横移时的彩色玻璃。

```powershell
$run = "build/acceptance/dielectric-motion-$(Get-Date -Format yyyyMMdd-HHmmss)"
tools/Prepare-AcceptanceSuite.ps1 -Suite LightingCorrectness -DielectricProbeScene dyed -Width 960 -Height 720 -RenderDistance 5 -OutputDirectory $run
$env:RTR_DIELECTRIC_PROBE_MOTION = '8.5,-57.5,8,1,64'
tools/Start-AcceptanceSuite.ps1 -Descriptor "$run/launch.json"
Remove-Item Env:RTR_DIELECTRIC_PROBE_MOTION
```

探针参数依次为世界坐标 `x,y,z`、原生起始帧号和原生捕获帧数（1–64）。测试跟踪同一世界点的覆盖和最终颜色。用 `client.log` 中两侧的 `sequence` 串起原生路径、共享纹理读入、合成和最终画面。`stage=no-signal` 表示该帧缺少介质信号。调试读回会改变帧时间。

在诊断启动参数里加 `-Dmcvulkanrt.dielectricStageOutput=<输出目录>` 会保存指定姿态的分层画面和原始介质信号。用 `-Dmcvulkanrt.dielectricStagePhase=sweep-7` 可在断言失败前捕获突变姿态，省略则捕获 `sweep-14`。`dielectric-coarse-signal.f32` 前三个小端整数为宽、高、通道数，后续四通道是线性 RGB 和带符号的首界面距离，第一行在画面顶端。

测试检查 RT 接管后的连续帧。生产日志的 `RT_WORLD_FRAME_UNLIT` 和 `RT_WORLD_FRAME_RESUMED` 分别记录缺帧和恢复。`opaqueReached=false` 表示当帧没有进入 RT 的不透明地形合成入口。

### 共享导入与光照功能

先运行 `tools/Prepare-NativeTests.ps1`，构建结束后再运行 `tools/Start-AcceptanceSuite.ps1 -Descriptor <本轮 launch.json>`。准备阶段只导出描述文件，运行阶段由 `rtrenderer_jvm_host.exe` 启动 JUnit，不能用普通 Gradle Test worker 初始化 RTXPT。所有窗口隐藏，构建与 GPU 串行，沿用上面的内存预算和 GPU 采样。

可用 `-TestClasses top.ceroxe.mcvulkanrt.renderer.NativeSmokeTest` 先跑共享导入冒烟；多个类用逗号分隔。不指定时执行全部 native 标签测试。摘要和 XML 在本轮 `reports`，无测试、跳过、失败、异常均返回失败状态。

通用视觉回归继续覆盖纹理动画、顶点 alpha、资源重载首帧、叶片覆盖及多层相关性、动态彩光、月光、原生响应和法线、帧图元及退场、GL 重建与运动。测试通过生产 `LightingFrameCopy` 导入真实共享纹理后读回；CPU 读回只属于验收。

API 8 的正式路径由 RTRendererAPI 的 NativeLighting 驱动；旧 Vulkan 私有 ABI、API 5 shader 实现和 TLAS mixin hook 归档已删除。当前保留的 `reference/shadow-r4` 与 `reference/shadow-height` 只作为活动合成回归测试的对照输入，不参与运行时渲染。

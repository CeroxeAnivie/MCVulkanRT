# GPU 验收与性能采样

用验收套件在 Windows 上检查 RT 接管、画面或帧时间。先按 [README](../README.md) 配好 Java 和 Gradle 依赖，并安装带 `D3D12/D3D12Core.dll` 的 RTRendererAPI 原生 JVM 启动器。可用 `-JvmHost` 或环境变量 `RTR_JVM_HOST` 指定启动器。

## 启动隐藏验收

从仓库根目录用 PowerShell 7 准备并运行一轮光照检查。

```powershell
$run = "build/acceptance/lighting-$(Get-Date -Format yyyyMMdd-HHmmss-fff)"
.\tools\Prepare-AcceptanceSuite.ps1 -Suite LightingCorrectness -OutputDirectory $run
.\tools\Start-AcceptanceSuite.ps1 -Descriptor "$run/launch.json"
```

准备阶段生成 `launch.json` 后退出。启动阶段使用本轮目录下的 `game`，并将客户端日志和进程结果写入 `client.log`、`process-result.json`。客户端进程树默认不限提交量。需要 10 GB 总预算时，在启动命令上加 `-MemoryLimitGB 10`，其中 0.5 GB 留给启动脚本。每轮使用新目录。保持实验输出在 Git 忽略的 `build/` 或仓库外。

## 选择套件

- HiddenCombinedStress：隐藏窗口混合压测。默认在种子 20261025、视距 12、模拟 5、RT 除数 3 下持续飞行 600 tick，每 tick 水平前进 6 格。相机独立快速转动，路线用已加载区块的高度提前避障。报告累计位移、净位移、穿越区块和实际速度。`-LegacyCombinedStress` 可复测旧路线。
- WindowedCombinedStress：同一混合路线在前台运行并验收帧生成。保持前台直到采样结束。
- HiddenFastFlight：隐藏窗口；NORMAL 种子 20261025，原生创造飞行，视距 12、模拟 5、时间 9000、晴天冻结。默认 2560×1600，RT 除数默认为 3；可传 `-ShadowScale` 调整采样倍率。
- HiddenRainShadows：在隐藏窗口生成雨天、晴天和夜间截图。需要单看反射信号时，准备阶段加 `-DebugSpecularPlane`。
- WindowedManual：人工验收用，默认 1600×900。采样后停止自动移动并交还键鼠。H 显隐 HUD。创建本轮 `inspection-finished` 文件可结束验收。
- LightingCorrectness：在隐藏窗口逐个检查静态光源是否重复增亮，以及手持和掉落物能否正常照亮地面。通过时日志输出 `LIGHT_BRIGHTNESS_ACCEPTANCE_OK`。
- ChunkBuild：在隐藏窗口检查 RT 开关前后的区块网格更新。玩家离开后确认旧灯已移除，在服务端改一块金块；返回时客户端必须看到金块、跨界火把光恢复到 13，且相邻两区块全部 512 列的天光源高度与原版相同。通过时日志输出 `CHUNK_BUILD_SMOKE_PASS` 和 `LOCAL_CHUNK_ROUND_TRIP_PASS`。
- LampFaces：从 `MCVULKANRT_ACCEPTANCE_DIRECTORY/saves/1122` 复制独立存档，默认以 1280×960 隐藏运行。在 F3 机位 `-1042.915 -1.8 164.346 33.3 53.5` 检查海晶灯和南瓜灯顶面，再从下方检查底面。每个机位拍 6 帧静止和 8 帧横移，并拍摄关闭局部光源和 RT 等对照图。需要 Python、NumPy 和 Pillow；通过时输出 `LAMP_FACES_PASS`，照片在本轮 `game/screenshots/`，逐面数值在 `lamp-face-metrics.json`。
- OpticalCaustics、LocalCaustics：隐藏窗口介质焦散检查，分别覆盖透光介质和局部光源。
- VanillaWaterSmoke：隐藏窗口验证原版水面和近处烟雾的遮挡关系，分别覆盖普通和改进透明度两种设置。
- WaterSweep：复制指定的 1122 存档后隐藏运行，原存档不参与游戏启动。`-WaterSweepRoute` 可选 `ocean`、`ocean-up`、`ocean-floor`、`ocean-top`（真实海景），或 `pool-top`、`pool-top-open`、`pool-flow`、`pool-up`、`pool-up-night`、`pool-floor`、`pool-reload`、`pool-waterlogged`、`pool-side`（在副本内创建固定标记池；`pool-top-open` 在池顶标记板中心开天窗，用于区分遮光与有天光的池底照明；`pool-flow` 打开池壁让水流出，再冻结流体形状做重复采样；`pool-reload` 将相机传送离开以卸载池区块，再返回重载后采样；`pool-waterlogged` 在池内加入水浸木台阶，并沿 Z 轴穿过 z=240 的 section 边界采样；`pool-side` 从池内水平看向池外标记，并横穿水体所在的 section 边界，逐帧验证射线没有被内部封口挡住）。

用用户级环境变量 `MCVULKANRT_ACCEPTANCE_DIRECTORY` 指定 HMCL 26.2-RT-TEST 实例。启动可见套件时加 `-ShowWindow`，人工验收可再加 `-TimeoutSeconds 0`。可见套件默认请求帧生成，使用模组 JAR 内的 RTXPT 原生包。可用准备参数 `-FrameDeliveryProbe` 和 `-FrameGenerationSdk` 分别覆盖路径，也可传 `-DisableFrameGeneration` 做对照。运行库初始化失败或平台不支持时回退到原版呈现。

## 核对水体首界面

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

## 读取性能采样和退出状态

CPU 阶段耗时与工作量的采集方式见[日志和阶段计时](developer-debugging.md#日志和阶段计时)。计算总耗时时单独分析 CPU 等待段和 GPU 执行时间，两者可能重叠。

异常退出时先看本轮 `process-result.json`：有十六进制退出码、超时标记、实际提交上限和峰值；`JobMemoryLimitNotification` 表示启动器收到 Windows 的内存上限通知。没收到不代表一定没有触及上限，可结合 `memory.csv` 和 `client.log` 排查。旧的隐藏套件描述文件如果指向 HMCL，需重新准备。

启动器在开跑前保存三次 GPU 占用采样至 `gpu-before.csv` 和 `reference-policy.json`。任一次占用大于10%，或无法读取占用，则本轮标为 `internal-work-only`，继续追踪内部工作量与正确性，延迟和 FPS 绝对值不作性能参考。三次均不超过10%才具备性能参考资格；这不保证其他负载完全一致。不能用测试过程中的高 GPU 占用代替开跑前采样。

运行期间由独立 `nvidia-smi` 进程每秒写一条 `gpu-during.csv`：时间、GPU/显存占用、核心/显存频率、功耗、温度、显存用量、频率限制位、功耗上限/硬件过热/电源制动/软件过热状态。不进入游戏逐帧回调，启动器退出时关闭采样进程。没有 NVIDIA 工具或采样失败时仍继续游戏，错误保存在 `gpu-sampler-errors.txt`。占用率只表示驱动采样窗口内的活动，不能单独证明 RT 单元、显存带宽或整个 GPU 均已满载。

## API 8 隐藏 GPU 回归

### 水体连续帧

用 `-Suite WaterSweep -WaterSweepRoute ocean -WaterSweepSave <已关闭的1122存档目录> -Width 960 -Height 720` 准备，再用生成的 `launch.json` 启动。每条路线写入 88 帧：静止 12 帧、横移 64 帧、静止 12 帧，跨一个区块边界。RGBA8 行顺序从画面底部开始；同名前缀的 `-camera.csv` 记录逐帧相机矩阵和姿态。测试验证采样和接管状态；采到完整帧不等于画质通过。读回只在验收中运行，不作性能数据。

正常启动和 `WaterSweep` 默认启用效果水。加 `-VanillaWater` 可用同一份 JAR 跑原版水对照。验收会检查客户端实际使用的水模式，以及 RT 场景中发布的水体网格。加 `-WaterSweepTiming` 可关闭垂直同步、取消帧率限制并跳过像素读回，输出 87 个相邻世界帧的时间间隔。加 `-WaterSweepSkipOpticalDiffuse` 可关闭折射光照沉积，保留水体几何和相机折射。

`-WaterSweepSkipOpticalDiffuse` 使用统一的 `-Dmcvulkanrt.disableOpticalDiffuse=true`。直接调用 Gradle 的旧命令改用 `-PdisableOpticalDiffuse`；用旧参数生成的对照启动文件需要重新准备。

场景 fixture 以 `vanillaWater` 布尔值记录水模式。使用旧水体字段的输出目录需重新准备后再交给当前回放和性能采集工具。

### 彩色玻璃移动回归

资源包合成回归用 `-PopticalResourcePackTest` 选择，旧参数 `-PclearGlassVisualTest` 已合并到该入口。

从仓库根目录执行以下命令，验证在火把前横移时的彩色玻璃。

```powershell
$run = "build/acceptance/dielectric-motion-$(Get-Date -Format yyyyMMdd-HHmmss)"
tools/Prepare-AcceptanceSuite.ps1 -Suite LightingCorrectness -DielectricProbeScene dyed -Width 960 -Height 720 -RenderDistance 5 -OutputDirectory $run
$env:RTR_DIELECTRIC_PROBE_MOTION = '8.5,-57.5,8,1,64'
tools/Start-AcceptanceSuite.ps1 -Descriptor "$run/launch.json"
Remove-Item Env:RTR_DIELECTRIC_PROBE_MOTION
```

探针参数依次为世界坐标 `x,y,z`、原生起始帧号和原生捕获帧数（1–64）。测试跟踪同一世界点的覆盖和最终颜色。用 `client.log` 中两侧的 `sequence` 串起原生路径、共享纹理读入、合成和最终画面。`stage=no-signal` 表示该帧缺少介质信号。调试读回会改变帧时间。

在诊断启动参数里加 `-Dmcvulkanrt.dielectricStageOutput=<输出目录>` 会保存指定姿态的分层画面和原始介质信号。用 `-Dmcvulkanrt.dielectricStagePhases=sweep-7,sweep-14` 选择一个或多个姿态，省略则捕获 `sweep-14`。准备脚本对应参数为 `-DielectricStagePhases`，原来用单数 `Phase` 的命令需改用复数 `Phases`。`dielectric-coarse-signal.f32` 前三个小端整数为宽、高、通道数，后续四通道是线性 RGB 和带符号的首界面距离，第一行在画面顶端。

测试检查 RT 接管后的连续帧。生产日志的 `RT_WORLD_FRAME_UNLIT` 和 `RT_WORLD_FRAME_RESUMED` 分别记录缺帧和恢复。`opaqueReached=false` 表示当帧没有进入 RT 的不透明地形合成入口。

### 共享导入与光照功能

先运行 `tools/Prepare-NativeTests.ps1`，构建结束后再运行 `tools/Start-AcceptanceSuite.ps1 -Descriptor <本轮 launch.json>`。准备阶段只导出描述文件，运行阶段由 `rtrenderer_jvm_host.exe` 启动 JUnit，不能用普通 Gradle Test worker 初始化 RTXPT。所有窗口隐藏，构建与 GPU 串行，沿用上面的内存预算和 GPU 采样。

可用 `-TestClasses top.ceroxe.mcvulkanrt.renderer.NativeSmokeTest` 先跑共享导入冒烟；多个类用逗号分隔。不指定时执行全部 native 标签测试。摘要和 XML 在本轮 `reports`，无测试、跳过、失败、异常均返回失败状态。

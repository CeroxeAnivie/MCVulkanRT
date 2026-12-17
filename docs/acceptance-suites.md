# GPU 验收与性能采样

用验收套件在 Windows 上检查 RT 接管、画面或帧时间。先按 [README](../README.md) 配好 Java 和 Gradle 依赖，并安装带 `D3D12/D3D12Core.dll` 的 RTRendererAPI 原生 JVM 启动器。可用 `--jvm-host` 或环境变量 `RTR_JVM_HOST` 指定启动器。

## 启动隐藏验收

要查画面从哪一步开始失真，给 `CinematicAtmosphere` 指定 `--composition-save <存档目录> --composition-pose 'x y z yaw pitch' --composition-frames 12`。脚本只打开存档副本；锁住世界时间并隐藏 HUD，按每个基础帧横移 0.075 格。设为 `1` 只拍静帧。用新的输出目录运行，结果在 `game/world-stages`：每帧有相机矩阵、地形与最终深度、各实际执行阶段的 PNG；`13-world-final` 是世界合成结束，`14-display-input` 是交给显示后端的输入，不是生成帧。正常游玩不读回纹理。

从仓库根目录用 Python 准备并运行一轮光照检查。

```console
python tools/prepare_acceptance_suite.py --suite LightingCorrectness
python tools/start_acceptance_suite.py --descriptor "<准备命令输出的 launch.json 路径>"
```

Python 自动在 `build/acceptance` 下创建带时间戳的目录。把第一条命令打印的 `descriptor=` 后的路径传给第二条。只想确认启动参数时，准备阶段加 `--plan-only`；只检查已生成的启动描述时，启动阶段加 `--check-only`。

准备阶段生成 `launch.json` 后退出。启动阶段使用本轮目录下的 `game`，并将客户端日志和进程结果写入 `client.log`、`process-result.json`。客户端进程树默认不限提交量。需要 10 GB 总预算时，在启动命令上加 `--memory-limit-gb 10`，其中 0.5 GB 留给启动脚本。每轮使用新目录。保持实验输出在 Git 忽略的 `build/` 或仓库外。

## 选择套件

- HiddenCombinedStress：正式隐藏压测。先退出「新的世界」，准备脚本从 `MCVULKANRT_ACCEPTANCE_DIRECTORY/saves/新的世界` 复制存档；也可传 `--combined-stress-save <该存档目录>`。从 `(329.231, 94.36814, 186.926)`、偏航 `125.4°`、俯角 `9.1°` 开场，在 2560×1494、视距 12、模拟 5、RT 除数 3 下持续飞行 600 tick，每 tick 水平前进 2 格。保留分段转向、快速甩镜头和高度避障，报告仍记录累计位移、净位移、穿越区块和实际速度。旧 1122 结果只供离线读取，不能作为新路线的同场景基线。
- WindowedCombinedStress：在前台用生成地图运行混合路线并验收帧生成。保持前台直到采样结束。
- HiddenFastFlight：隐藏窗口；NORMAL 种子 20261025，原生创造飞行，视距 12、模拟 5、时间 9000、晴天冻结。默认 2560×1600，RT 除数默认为 3；可传 `--shadow-scale` 调整采样倍率。
- HiddenRainShadows：在隐藏窗口生成雨天、晴天和夜间截图。需要单看反射信号时，准备阶段加 `--debug-specular-plane`。
- WindowedManual：人工验收用，默认 1600×900。采样后停止自动移动并交还键鼠。H 显隐 HUD。创建本轮 `inspection-finished` 文件可结束验收。
- LightingCorrectness：在隐藏窗口逐个检查静态光源是否重复增亮，以及手持和掉落物能否正常照亮地面。通过时日志输出 `LIGHT_BRIGHTNESS_ACCEPTANCE_OK`。
- ChunkBuild：在隐藏窗口检查 RT 开关前后的区块网格更新。玩家离开后确认旧灯已移除，在服务端改一块金块；返回时客户端必须看到金块、跨界火把光恢复到 13，且相邻两区块全部 512 列的天光源高度与原版相同。通过时日志输出 `CHUNK_BUILD_SMOKE_PASS` 和 `LOCAL_CHUNK_ROUND_TRIP_PASS`。
- LampFaces：从 `MCVULKANRT_ACCEPTANCE_DIRECTORY/saves/1122` 复制独立存档，默认以 1280×960 隐藏运行。在 F3 机位 `-1042.915 -1.8 164.346 33.3 53.5` 检查海晶灯和南瓜灯顶面，再从下方检查底面。每个机位拍 6 帧静止和 8 帧横移，并拍摄关闭局部光源和 RT 等对照图。需要 Python、NumPy 和 Pillow；通过时输出 `LAMP_FACES_PASS`，照片在本轮 `game/screenshots/`，逐面数值在 `lamp-face-metrics.json`。
- OpticalCaustics、LocalCaustics：隐藏窗口介质焦散检查，分别覆盖透光介质和局部光源。
- VanillaWaterSmoke：隐藏窗口验证原版水面和近处烟雾的遮挡关系，分别覆盖普通和改进透明度两种设置。
- WaterSweep：复制指定的 1122 存档后隐藏运行，原存档不参与游戏启动。`--water-sweep-route` 可选 `ocean`、`ocean-up`、`ocean-floor`、`ocean-top`（真实海景），或 `pool-top`、`pool-top-open`、`pool-flow`、`pool-up`、`pool-up-night`、`pool-floor`、`pool-reload`、`pool-waterlogged`、`pool-side`（在副本内创建固定标记池；`pool-top-open` 在池顶标记板中心开天窗，用于区分遮光与有天光的池底照明；`pool-flow` 打开池壁让水流出，再冻结流体形状做重复采样；`pool-reload` 将相机传送离开以卸载池区块，再返回重载后采样；`pool-waterlogged` 在池内加入水浸木台阶，并沿 Z 轴穿过 z=240 的 section 边界采样；`pool-side` 从池内水平看向池外标记，并横穿水体所在的 section 边界，逐帧验证射线没有被内部封口挡住）。

用用户级环境变量 `MCVULKANRT_ACCEPTANCE_DIRECTORY` 指定 Minecraft 26.2 验收实例。启动可见套件时加 `--show-window`，人工验收可再加 `--timeout-seconds 0`。可见套件默认请求帧生成，使用模组 JAR 内的 RTXPT 原生包。可用准备参数 `--frame-delivery-probe` 和 `--frame-generation-sdk` 分别覆盖路径，也可传 `--disable-frame-generation` 做对照。运行库初始化失败或平台不支持时回退到原版呈现。

## 演示存档：启动、透明物体和阴影的七项对照

这是实景问题清单，不是已经通过的自动套件。使用存档副本，保留玩家原档。画面比较固定时刻、天气、视角、分辨率和相机轨迹，隐藏 HUD；先比较真实渲染帧，再单独检查插帧后的呈现。

| 项 | 复现 | 判断依据 |
|---|---|---|
| 1. 首次接管慢 | 分别用空缓存和同构建的热缓存启动 | 分开记录应用启动、各管线创建或命中、预热结束、进世界和首个 RT 帧。不能把耗时转移到首次移动。 |
| 2. 品红玻璃移动闪烁 | 从脚位 `(267.002, 44.287, 113.136)` 看 `(264, 43, 116)` 的品红染色玻璃，左右小幅往返 | 连续帧跟踪同一玻璃面内的点，与静止对照；不要把轮廓移入或移出像素算作明暗闪烁。 |
| 3. 贴近透明物体掉帧 | 分别靠近这组玻璃和普通玻璃，再原路退回 | 对齐玻璃占屏比例，比较真实帧时间与光学追踪、细化、合成、呈现各自耗时；不以插帧 FPS 代替。 |
| 4. 围合接缝漏光 | 实景灯在 `(194, 61, 111)`。脚位 `(196.4943, 61.88389, 108.3959)`，偏航 `42.3445°`、俯角 `36.417°`、FOV 70。另对照四面闭合与真实开口 | 地上向前和向右的两条断续白线都应消失；保留紫色透光，真实开口仍透亮。对照 RT 光照前后、关闭局部光照和最终画面，不能只看玻璃表面。 |
| 5. 灯面远处出现黑点 | 对同一排蛙明灯做静止、横移、靠近三组对照 | 跟踪同一灯面内部，比较原版底色、真实渲染帧与插帧，区分黑点和材质细节。 |
| 6. 方块表面对角亮线 | 脚位 `(165.402, 126.313, 41.182)`，偏航 `-45°`、俯角 `17.4°`，看准星处的蘑菇柄 | 对照原版与 RT 的同一方块面；检查亮线是否沿两片共面三角形的内部共享边。内部边不是投影轮廓。 |
| 7. 方块硬阴影斜边呈阶梯 | 不透明方块、点光源或平行光、平坦接收面；增加跨墙角、短投影线段及两个遮挡物重叠的对照 | 用真实轮廓棱的两端投影作参考，核对最终分辨率下的边位置、端点和像素覆盖率；缓慢横移时边不应按低分辨率阴影格跳动。不用全屏模糊或提高全局阴影分辨率来通过。保留面光源半影和染色玻璃透光。 |

第 7 项与第 6 项分开计分：前者看**该有的投影边**是否平滑、位置正确；后者看**不该有的对角线**是否出现。阴影贴图中拟合出一条直线，不能作为已经使用真实轮廓端点的证据。

第 7 项还要检查高空：在 FOV 70、相同显示分辨率和原阴影倍率下，把相机从离接收面 6 格升到 48 格，另从 80 格观察较长的太阳投影。固定光源和方块、对准同一段边，分别静止和缓慢横移；关闭 FG，取连续真实帧。对局部硬光，按最终显示像素比较实际边的位置、10%−90% 亮度过渡宽度和逐帧摆动量，并核对真实投影是否覆盖整段可辨轮廓。对太阳光，分开记录几何边和太阳圆盘应有的半影。同轨迹移除遮挡物作底色对照；不把纹理变化、端点或已经小于一个显示像素的线段算成远景发糊。

可复现的高空夹具（平面高度 `y=211`，1280×720，阴影格 427×240，偏航 `32°`、俯角 `80°`）：

- 局部灯：灯心 `(148.5,214.5,25.5)`，遮挡盒为 `[150,151]×[211,213]×[26,27]`，眼睛离平面 48 格。额外检查上下两块在中部共线的棱，不得把接点抹糊，也不能把真实外端点无限延长。
- 太阳：晴天冻结在 9000 tick，眼睛离平面 80 格，遮挡盒为 `[150,153]×[211,216]×[25,36]`。再把遮挡盒升高 10 格，让投影和方块接地处的原版顶点明暗完全分开。按本帧实际太阳方向投影八个角点，不用截图中猜出来的边作真值。
- 在同一进程、同一机位关闭再恢复轮廓重建。空地、透光玻璃和不能区分贡献的混合灯光，不得产生新的硬阴影线；重叠投影只看可见外缘。若接地处仍有宽过渡，先比较 RT 合成前后，不要为了消除原版接触变暗而调锐度。性能另取没有截图和读回的稳态真实帧。

## 核对水体首界面

`pool-side` 采样完成后，用 RTXPT 信号纹素中心和同帧相机矩阵核对首命中是否落在池外水界面。该验证将光子距离与 Minecraft 碰撞射线到实体方块面的距离分开：

```console
python tools/Verify-WaterSidePhoton.py --log build/acceptance/<本轮目录>/client.log --camera build/acceptance/<本轮目录>/benchmark/pool-side-960x720-camera.csv
```

完整的 `pool-side` 路线应输出 `WATER_SIDE_PHOTON_PASS frames=88`。

流动水的自由表面可能是斜面，不能拿流体方块的体素边界代替真实首界面。需要检查逐光子命中时，给启动描述追加 `-Dmcvulkanrt.waterBoundaryDumpDir=<目录>` 和 `-Dmcvulkanrt.waterBoundaryDumpSections=<section列表>`。section 列表使用世界坐标并以分号分隔，例如 `-640/64/240;-624/64/240`，只导出指定 section，避免写出视距内所有水网格。将导出的 OBJ 传给：

```console
python tools/Verify-WaterPhotonMesh.py --log build/acceptance/<本轮目录>/client.log --camera build/acceptance/<本轮目录>/benchmark/pool-flow-960x720-camera.csv --route pool-flow --mesh <目录>/water_-640_64_240.obj
```

该检查也可用于 `pool-top` 和 `pool-waterlogged`。准备时传入 `--dielectric-probe-motion=x,y,z,起始帧,帧数` 启用逐帧光子读回，并对与射线相交的每个导出 section 重复传入 `--mesh`。验证器按同帧相机和信号纹素中心计算 OBJ 的最近物理边界交点；跨 section 的配对封口相互抵消，单边界面才计入首命中。

## 读取性能采样和退出状态

CPU 阶段耗时与工作量的采集方式见[日志和阶段计时](developer-debugging.md#日志和阶段计时)。计算总耗时时单独分析 CPU 等待段和 GPU 执行时间，两者可能重叠。

异常退出时先看本轮 `process-result.json`：有十六进制退出码、超时标记、实际提交上限和峰值；`JobMemoryLimitNotification` 表示启动器收到 Windows 的内存上限通知。可结合 `memory.csv` 和 `client.log` 定位退出原因。

启动器在开跑前保存三次 GPU 占用采样至 `gpu-before.csv` 和 `reference-policy.json`。任一次占用大于10%，或无法读取占用，则本轮标为 `internal-work-only`，继续追踪内部工作量与正确性，延迟和 FPS 绝对值不作性能参考。三次均不超过10%才具备性能参考资格；这不保证其他负载完全一致。不能用测试过程中的高 GPU 占用代替开跑前采样。

运行期间由独立 `nvidia-smi` 进程每秒写一条 `gpu-during.csv`：时间、GPU/显存占用、核心/显存频率、功耗、温度、显存用量、频率限制位、功耗上限/硬件过热/电源制动/软件过热状态。不进入游戏逐帧回调，启动器退出时关闭采样进程。没有 NVIDIA 工具或采样失败时仍继续游戏，错误保存在 `gpu-sampler-errors.txt`。占用率只表示驱动采样窗口内的活动，不能单独证明 RT 单元、显存带宽或整个 GPU 均已满载。

## API 8 隐藏 GPU 回归

### 水体连续帧

用 `--suite WaterSweep --water-sweep-route ocean --water-sweep-save <已关闭的1122存档目录> --width 960 --height 720` 准备，再用生成的 `launch.json` 启动。每条路线写入 88 帧：静止 12 帧、横移 64 帧、静止 12 帧，跨一个区块边界。RGBA8 行顺序从画面底部开始；同名前缀的 `-camera.csv` 记录逐帧相机矩阵和姿态。测试验证采样和接管状态；采到完整帧不等于画质通过。读回只在验收中运行，不作性能数据。

正常启动和 `WaterSweep` 默认启用效果水。加 `--vanilla-water` 可用同一份 JAR 跑原版水对照。验收会检查客户端实际使用的水模式，以及 RT 场景中发布的水体网格。加 `--water-sweep-timing` 可关闭垂直同步、取消帧率限制并跳过像素读回，输出 87 个相邻世界帧的时间间隔。加 `--water-sweep-skip-optical-diffuse` 可关闭折射光照沉积，保留水体几何和相机折射。

`--water-sweep-skip-optical-diffuse` 通过统一的 `-Dmcvulkanrt.disableOpticalDiffuse=true` 关闭折射光照沉积。

场景 fixture 以 `vanillaWater` 布尔值记录水模式。

### 彩色玻璃移动回归

地面投影的粗网格跳动和移动模糊，用彩玻璃太阳光夹具单独验证。它沿同一条相机轨迹采 20 个基础帧，每帧保存原始间接光、正常合成、共用同帧底色和光照输入的清零间接光对照，以及最终画面。用一个未使用过的运行目录：

```console
gradlew.bat runClientGameTest -PopticalCausticTest -PshadowScale=3 -PopticalMotionCapture=motion-frames -PacceptanceRunDirectory=build/run/optical-motion-check
python tools/check-optical-motion.py build/run/optical-motion-check/motion-frames
```

比较脚本沿世界坐标中的同一玻璃边界取样，分别列出外沿与内侧色边的 10%–90% 过渡宽度、边位置偏移及实际光照网格尺寸。这里测的是地面投影，不是透过玻璃看到的背景图像；带读回的帧也不用于性能验收。

资源包合成回归用 `-PopticalResourcePackTest` 选择。

从仓库根目录执行以下命令，验证在火把前横移时的彩色玻璃。

```console
python tools/prepare_acceptance_suite.py --suite LightingCorrectness --dielectric-probe-scene dyed --width 960 --height 720 --render-distance 12 --dielectric-probe-motion=8.5,-57.5,8,1,64
python tools/start_acceptance_suite.py --descriptor "<准备命令输出的 launch.json 路径>"
```

探针只写入本轮启动描述的 `environmentOverrides`，无需修改终端环境。首个坐标为负数时也使用上面的等号写法。

探针参数依次为世界坐标 `x,y,z`、原生起始帧号和原生捕获帧数（1–64）。测试跟踪同一世界点的覆盖和最终颜色。用 `client.log` 中两侧的 `sequence` 串起原生路径、共享纹理读入、合成和最终画面。`stage=no-signal` 表示该帧缺少介质信号。调试读回会改变帧时间。

在诊断启动参数里加 `-Dmcvulkanrt.dielectricStageOutput=<输出目录>` 会保存指定姿态的分层画面和原始介质信号。用 `-Dmcvulkanrt.dielectricStagePhases=sweep-7,sweep-14` 选择一个或多个姿态，省略则捕获 `sweep-14`。准备脚本对应参数为 `--dielectric-stage-phases`。`dielectric-coarse-signal.f32` 前三个小端整数为宽、高、通道数，后续四通道是线性 RGB 和带符号的首界面距离，第一行在画面顶端。

测试检查 RT 接管后的连续帧。生产日志的 `RT_WORLD_FRAME_UNLIT` 和 `RT_WORLD_FRAME_RESUMED` 分别记录缺帧和恢复。`opaqueReached=false` 表示当帧没有进入 RT 的不透明地形合成入口。

### 共享导入与光照功能

先运行 `python tools/prepare_native_tests.py`，构建结束后再运行 `python tools/start_acceptance_suite.py --descriptor <本轮 launch.json>`。准备阶段只导出描述文件，运行阶段由 `rtrenderer_jvm_host.exe` 启动 JUnit，不能用普通 Gradle Test worker 初始化 RTXPT。所有窗口隐藏，构建与 GPU 串行，沿用上面的内存预算和 GPU 采样。

可用 `--test-classes top.ceroxe.mcvulkanrt.renderer.NativeSmokeTest` 先跑共享导入冒烟；多个类用逗号分隔。不指定时执行全部 native 标签测试。摘要和 XML 在本轮 `reports`，无测试、跳过、失败、异常均返回失败状态。

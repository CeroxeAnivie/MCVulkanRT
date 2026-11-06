# MCVulkanRT 1.0.0 · 原生底图＋RT 光照

Minecraft 26.2 Fabric 客户端渲染接入。当前主线为 **MC 原生清晰底图＋半宽半高 RTXPT 直接光／遮挡＋单张 RGBA8 紧凑增益图＋深度引导 GPU 合成**。GI、RR 和介质关闭。通过 `RtxptRenderers.openNativeLighting` 打开独立光照执行器，不创建第二套 Vulkan RT 世界。当前四模块 Maven Local 依赖为 **7.2.0-rc.10**，包含显式中心可见性和 host-contract 修复，正常依赖不需临时覆盖层。用户已要求提交上传后停止；[当前恢复效果和验收状态](validation/legacy-lighting-restoration.md)。

当前迁移保留旧 v3/v4 的经典增益公式、中性字节 128、分段解码和四邻点深度引导插值，原生底图逐 texel 读取；保留新版实体捕获、稳定资源身份、增量同步、合并调度和本帧严格校验。静态光恢复单位体素、中心方向和近表面遮挡终点，额外增亮仅限动态光；手持位置读取 MC 本帧物品提交。移动 180 FPS 是当前目标，下列旧 GI 路线成绩属于历史，不能作为新路线成绩。

**7.1.5 已审核并接入：** [审核、失败记录与实测](validation/rtxpt-715-audit.md)。主源码与 gametest 编译、72 项 CPU 测试、离屏 12 个 fresh 输出通过；隐藏完整地形／移动／山脊／尺寸往返通过。首场彩灯退出世界计数失败，修复 MC 光源生命周期后单独补验通过；OFF 首场在测试框架会合超时，修复恢复顺序后完整补验通过。用户清空 GPU 后已重测 OFF／SUMMARY／DEEP 三场景，初始 GPU 峰值 0%／0%／2%，完整数据见 [干净性能与收益表](validation/rtxpt-715-clean-performance.md)。真实前台全屏尚未验收，API 源码和发布物只读。

**MC 侧已继续修复：** 重新核对 MC／Indigo 实际路径，用 Mixin 截住 BLOCK 丢弃的最终法线，在原有区块编译线程准备切线和必要拆点；原生地形顶点较旧展开路径减少 33.33%，移动 IMPORT P95 2.3563→0.8774ms。诊断队列补唤醒并独立 flight 服务，DEEP／SUMMARY 丢行均为 0，运行时 OFF 停写通过；78 项 CPU、隐藏地形／移动／尺寸往返／彩灯、build 和 runtime 校验通过。新 [MC 修复与收益报告](validation/rtxpt-715-mc-side-fix.md) 包含三模式完整实测和新制品身份。OFF 谷地／移动／山脊为 113.41／92.76／124.12 FPS，较修前 +2.94%／+3.11%／+2.37%；DEEP 为 113.65／89.00／121.99 FPS，移动基本持平。先后测量未做 ABBA，不把小幅波动全部归因于补丁。

**历史热点证据：** [代码根因与责任](validation/rtxpt-715-code-root-cause.md) 记录了当时的资源分配、回收和准备问题，后续 API 已继续修复，不能将旧报告中的“仍未改”作为当前状态。当前直接光路线重新测量 CPU／GPU 热点，按实测继续迭代。

用户已允许测试和最终打包；不自动部署到启动器或覆盖存档。主代码编译、离屏测试和实际游戏画质／帧率／全屏验收分别报告。

旧 [API 交接 P01～P09](validation/rtxpt-715-code-root-api-handoff.md)、[审核](validation/rtxpt-714-audit.md) 和 [交接](validation/rtxpt-714-followup-api-handoff.md) 保留为历史。本轮不新增交接文档；新文件以功能命名，不附版本号，也不创建版本备份。

上述 7.1.5 性能、修复和交接描述均为历史证据，当前路线以下列接入说明为准。

## 当前接入

本项目推崇合适的歪门邪道，把 MC 擅长的难点交给 MC，截取结果后高效渲染：

- 在 MC 接受编译网格的生命周期采集地形，复用未变列表；ViewArea 退休后拒绝迟到提交，不每帧重新扫描 raster 资产集。
- 借用 ModelPart 局部网格及原生姿态，保留不支持捕获方式的最终顶点路径。RT 正确变换局部法线和非均匀缩放。
- 保留纯 albedo、染色、UV、lightmap 基准和实例姿态；mesh 去重包含 lightmap，避免照明变化漏同步。稳定身份和差异事务保留未变资源。
- 复用图集、按需 sprite 和原生动画时钟。只有确认所有纹理帧与顶点 alpha 都实心，才进入 opaque 射线快路；cutout 仍检查实际 alpha。
- 每个方块灯只发布一个旧版单位体素支持的紧凑 BOX 源，静态／动态分别做差异发布，以同一 revision 原子提交资源和光源。使用可见 RGB 通道最大值组合、L1 衰减；不展开六个解析灯，不因动态灯移动扫描静态灯表。连续过渡按本帧统一时间取值。
- 默认半宽半高直接光，GI 样本和强度为 0，重建固定 NONE。2560×1600 底图对应单张 1280×800 RGBA8 增益图，奇数尺寸向上取整；精确相机投影始终使用 MC 实际 framebuffer 尺寸。中性增益精确编码为 128，暗部线性、亮部对数编码。
- D3D12→GL 同 GPU LUID 校验，ready/completion fence 交接后仅 GPU 复制一张增益图。四邻点按相对深度差加权，仅插值光照，拒绝不匹配的薄边 receiver；恢复旧版原生颜色乘增益，雾影响保留在 RT 增益计算内，底图逐 texel 读取。MC 保留天空、透明地形、手部和 UI；仅本帧成功合成后跳过原版贴地圆影。

每帧提交并校验本帧 sequence、scene revision、attribute generation 和 clock，不缓存旧画面冒充优化。采用经典本地光公式，按可见 RGB 通道最大值修正原版 lightmap 基准，包含经典额外亮部增益。介质和光学传输关闭，不强制增加引导信号或全分辨率宿主 G-buffer。

旧完整 beauty 接管源码保留于 `src/rtxpt/{main,test,gametest}`，不参与当前构建。当前生产入口位于 `src/main`，使用原生光照 API。`RtxptComposedRenderer` 不参与此路线，不启用 GI 或 RR。

## 尺寸、帧率与诊断

普通客户端跟随实际 MC framebuffer 和玩家帧率设置。当前自动验收保持后台隐藏，不显示、置前、抢焦点或切用户全屏。用户暂缓一次性手动验收，标准保留：生存模式、允许指令，自动移动后释放鼠标和脚本按键，保留窗口直到用户看完。隐藏目标的 2560×1600 检查与真实全屏切换分开记录。

MC 26.2 用 **260 表示无上限**；验收使用该值并关闭 VSync。报告有效限速和 AFK／最小化节流原因。性能采样前使用 `tools/Measure-GpuBaseline.ps1`；初始 GPU 占用超过 10% 或未知，只看阶段相对耗时占比和热点排名，不以绝对 FPS 或帧率倍数判定性能。

诊断 HUD 默认开启。F8 总开关，F9 摘要／深度；运行时同步 API OFF/SUMMARY/DEEP，不重建 renderer。OFF 停止新 CPU／GPU／逐射线统计、CSV、JFR 和诊断快照，已有样本有界收尾。日志经有界队列异步写入、CSV 滚动，深度 JFR 上限 64 MiB／10 分钟。

MC 日志为 `frames.csv`、`cpu-stages.csv`、`gpu-stages.csv`、`scene-updates.csv` 和延迟／阶段报告；另有 `rtxpt-native-cpu.csv`、`rtxpt-native-gpu.csv`、`rtxpt-native-status.csv`、`rtxpt-submits.csv`、`rtxpt-lighting.csv`，关联 session／帧／revision／线程／scope，分列 API v5 实际线程 CPU 与墙钟，保留 resource／generation／reason／bytes／attempt／mode／ordinal。新增独立 `rtxpt-flight-cpu.csv` 和 `rtxpt-flight-status.csv`，首次 submit 前注册 monitor，native 子调用返回前仍可留证；`rtxpt-pressure.csv` 记录池、退休队列和年龄，其引用字节不等于物理 VRAM。`rtxpt-preparation.csv` 记录每个 session 的累计实例读取、依赖访问、map 检查、模型导出、姿态／属性处理、Java submit 分配及 native 准备访问／索引重建；不可用值为 -1。OFF 不获取这些快照。RR 生产 kernel 的 source／shadow 内部仍融合，明确标为未展开；SUMMARY 本轮没有 native 分层 GPU 样本，不能把缺测当成 0ms。只有显式 raw＋DEEP＋`mcvulkanrt.nativeLightingDeepDispatch=true` 才启用三段诊断执行，不把它的成本当作默认 RR 成本。GPU HUD 为累计均值，嵌套包含耗时不能直接相加。

## 构建与验证

Java 25、Fabric Loader 0.20.1、Fabric API 0.161.0+26.2；Windows、支持 RTXPT 和 GL/D3D12 互操作的 NVIDIA GPU。构建配置仅内嵌 api/core/nvidia/rtxpt 四个同版本模块；LWJGL、JOML、fastutil 复用 MC 版本。第三方许可见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

所有构建、测试、客户端和辅助进程经 `tools/Invoke-BoundedBuild.ps1`，整个任务进程树内存上限 10 GiB；Gradle 必须 `--no-daemon`，重任务不并行。代理只设置在运行进程中，不写入项目。

主代码检查任务：

```text
compileJava verifyRendererRuntime --no-daemon
```

旧 `nativeSmoke` 中的 Vulkan shader 对照不代表当前 RTXPT 接线验收；旧 `rtxptSmoke` 等完整 beauty 参数继续拒绝。测试必须区分当前原生光照路线与历史路径。

`test` 运行 CPU 单元测试，`nativeLightingSmoke` 使用 MC 配置和精确投影离屏执行当前 RTXPT 路线，严格使用随包 shader。它核对奇数光照尺寸、单张 RGBA8 直接增益输出、连续新帧身份、GI 射线为 0、RR 执行帧为 0、完整 beauty 帧为 0。旧双 HDR／RR 测试保留为历史能力检查，不作为当前默认专项。实际 MC 与 GL 合成由后台客户端验收，最终包由 `build` 生成。

旧路线取舍见 [MC 侧收缩记录](validation/native-lighting-route-20261103.md)。没有真实世界实测证据前，不宣称超过旧版帧率或画质。最终包以审核记录中的文件及哈希为准，不覆盖启动器配置、存档或已安装 Mod。

## 历史证据

- [切换前 7.0.5 README 原文](validation/rtxpt-705-readme-before-native-lighting.md)，保留完整 RTXPT 路线说明和检查状态。
- [7.0.1 接入验收](validation/rtxpt-701-mc-acceptance.md)、[MC 接入审查](validation/rtxpt-700-mc-audit.md)。
- [迁移前 6.0.4 README](validation/6.0.4-readme-before-rtxpt.md)。旧 v2／v3 为用户认可的画质和流畅性参考；历史成绩不等于当前实现已达到相同结果。

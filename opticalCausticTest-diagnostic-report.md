# opticalCausticTest 微移采样诊断报告

## 结论

唯一一次真实 GameTest 采样已完成，覆盖固定机位基线、相机 X 方向 `+0.08`、相机复位三个阶段。采样使用 `-PopticalCausticTest -PdebugGlassDiagnostics -PshadowScale=3`；构建期间 Java 诊断代码为 `UP-TO-DATE`，本次执行了 `:runClientGameTest`。没有重跑。

**已证实最窄结论：微移确实改变了原生 `INDIRECT_DIFFUSE` 场，而且同一 request sequence 的原生输出、共享纹理拷贝、完成 fence 和应用层读取对齐。变化不是日志漏采或误读了另一帧。**不过这不是严格的“只改相机”实验：移动时 host lightmap response 的 768 个分量中有 207 个变化，fog 也有浮点尾数变化。返回原位时光学场及 receiver plane 都逐位回到基线，但 host response 仍有 360 个分量不同。因此现有证据无法将移动帧的 48 个 RGB 变化唯一归因于相机矩阵，或唯一归因于 lightmap response。可确认的故障边界是**帧输入随观察到的微移而变化，并在本次运行中造成小范围而可复位的间接光场变化**；更精确的单变量因果根因尚不能由这一次有混杂变量的采样证明。

GameTest 最终失败于 screenshot A/B 的接收端像素公式断言：3942 个信号像素中只有 766 个满足断言预期（约 19.4%），尽管这 766 个都变亮。该断言失败不能推翻 GPU 读回中场本身的微移变化；它说明当前端到端“所有信号像素遵循预期 receiver addition”验收条件没有通过。采样没有证明这 48 个场 texel 引发了哪些具体屏幕像素，也没有定位渲染合成公式的根因。

## 实验与证据

运行日志：`build/run/clientGameTest/logs/latest.log`。Gradle 以 exit code 1 结束，原因为 GameTest assertion，不是编译或 native 启动失败。

| 阶段 | camera sequence / 位置 | INDIRECT_DIFFUSE 与 receiver | 结论 |
|---|---|---|---|
| 基线 | 450 / `(16.5000,-40.0000,16.5000)` | field SHA-256 `1ac0905762aa32ecc704a2eb48ba45ab7e85f80173cc6c9e2e1464f07adc46a0`；receiver SHA-256 `552d216f0365bcee02cf676c07e6f33bdcac86896b167343569632a2d1de2277` | `OPTICAL_TEST_SAMPLE` 标记 `matchesBaseline=true`。 |
| +0.08 X | 466 / `(16.5800,-40.0000,16.5000)` | field SHA-256 `1b5cecc8956764c3d72b3a2c19635259de3b8fc4018ed3640863310f0fadaa7c`；receiver SHA-256 `2ce620abd035c22494c784ae37750f80af255f3bbe2177351832d12ebb545989` | 48/57,600 RGB texel 改变，边界 `(142,99)–(176,123)`；11 暗转亮、14 亮转暗、23 仍亮；峰值变化幅度 0.2688。receiver plane 143/57,600 像素改变，主要是 alpha。 |
| 复位 | 472 / `(16.5000,-40.0000,16.5000)` | field 和 receiver SHA-256 均与基线逐位相同 | 0 个 field RGB texel 改变；GameTest 的复位比较也是 `changedBins=0/57600`、最大差 0。 |

原始采样行位于 `latest.log` 第 1376–1377、3097–3098、4163–4164 行；移动和复位的 host response 统计分别在 3106、4165 行。`OPTICAL_TEST_SAMPLE stage=moved` 报告的 field/receiver 变化来自本次实际 GPU 纹理读回，不是只比较摘要计数。

## 对齐与 native 处理

请求 sequence 6（基线）、22（移动）、28（复位）均有 native 事件报告：

- seq 6：46 events，45 matching，lost=0，cursor=899。
- seq 22：46 events，45 matching，lost=0，cursor=1635。
- seq 28：47 events，46 matching，lost=0，cursor=1912。

移动帧链路可直接交叉核对：request sequence 22 携带 cameraSequence 466 与位置 x=16.58；`submit-accepted` 的 `frameSequence=22`；native output sequence 22 报告 `presentCameraSequence=466`、extent 320×180、`hasIndirect=true`、`copyIndirect=true`；共享帧复制记录相同 sequence、完成 fence value 44，`copiedIndirect=true`、`copiedReceiver=true`、`glError=0`；present 日志 frame 21 也记录 `cameraSeq=466`。相应 native event 带 sequence 22，包含 `LightingPrepare`、`LightingMainRecord`、`LightingDirectional*Record`、`LightingDielectricRecord`、`LightingRefinementRecord`、`CommandSubmit` 和 `FrameOwnerExecute`。所以至少对这次微移样本，frame/request/output/copy/present 不是错配帧。

对齐行：日志第 3037–3043、3058–3079、3086–3096 行。基线及复位对应的 native output 和 `shared-frame-copy-complete` 也分别记录 seq 6 / fence 12、seq 28 / fence 56；事件汇总在第 1367、4155 行。

## 微移输入中实际变化的内容

`OPTICAL_INPUT_DIFF` 与 native request 记录确认移动阶段至少包含三类输入变化：

1. 相机位置从 x=16.50 变为 16.58（测试预期变更）。朝向、投影矩阵和 extent 保持相同。
2. fog RGB 从 `(0.46207705,0.6307572,1.0)` 变为 `(0.462077,0.63075715,0.9999999)`，其余 fog 参数基本一致。
3. host response 从 SHA-256 `a512dd3f…` 变为 `3f453f80…`，768 个值中 207 个分量变化。`OPTICAL_INPUT_DIFF_SUMMARY` 报告 3 个 changed fields；移动差异行位于第 3109–3112 行。

host response 是应用侧由 `MinecraftLighting.capture(LightmapRenderState)` 编码并作为 native publication 输入的 16×16 RGB8 lightmap 表；`NativeLightmapResponse` 的表值取决于 resolved `LightmapRenderState.Parameters`，其中包括 blockFactor 等系数。相关实现见 [MinecraftLighting.java](src/main/java/top/ceroxe/mcvulkanrt/bridge/MinecraftLighting.java) 与 [NativeLightmapResponse.java](src/main/java/top/ceroxe/mcvulkanrt/lighting/NativeLightmapResponse.java)。本次移动样本同一帧的 source 诊断显示 `blockFactor=1.3812298`（日志第 3030 行）。基线捕获后的 source 行显示 `blockFactor=1.3677227`（第 1308 行）。这证明编码后的 host response 不是恒定输入，但因记录时序及应用层没有针对 LightmapRenderState 所有字段逐字段与输出 texel 影响做隔离，本报告不进一步断定它独自造成了 48 个变化。

复位时相机回到原位置，field 和 receiver 精确回到基线；但是复位 host response hash 为 `3fcda502…`，相对基线 360/768 分量不同（第 4165 行），说明同一 output 不要求 host response 字节完全等同，也说明本轮数据不支持“host response 改变必然导致该光学区域变化”的简单因果说法。复位统计还显示输入 invariant signature 与基线不同；主要可见差异包括 fog 和 response。光学场的精确复位是很强的可重复性证据，但不等于单因素因果隔离。

## 接收端 A/B 断言

`verify()` 比较原始画面与将 indirect sampler 替换成零纹理后的截图，并按 `decode(off) + radiance * material * material` 计算预期，再以 3 个 8-bit code 值容差匹配；门槛要求匹配至少 90% 信号像素、亮化像素至少 64、且 control 区稳定至少 95%。实现见 [OpticalCausticGameTest.java](src/gametest/java/top/ceroxe/mcvulkanrt/OpticalCausticGameTest.java) 第 360–402 行。

本次结果：`signalPixels=3942`、`matched=766`、`brighter=766`、`controlPixels=287658`、`unchanged=234904`。匹配比例仅约 19.4%，unchanged/control 约 81.7%，因此匹配门槛和 control 稳定门槛都失败。A/B 图片位于本次目录 `build/run/clientGameTest/screenshots/0000_optical-caustic-on.png` 和 `0001_optical-caustic-zero-indirect.png`。移动前后摄像机读回的间接场差异属于另一项测试采样；A/B 验收本身失败只能说明截图差分与上述逐点模型/阈值不一致。日志不足以区分是 receiver 材质取样方向、屏幕重建/覆盖权重、截图之间的非光学画面变化，还是预期公式不适用于当前组合；不能据此宣称 native dielectric 或阴影阶段有错。

## 已证实 / 尚未证实

**已证实**

- 新诊断构建成功进入本次游戏测试；基线、微移、复位的采样日志齐全。
- 微移 request 与 native output、共享纹理导入、present camera sequence 对齐；GPU 拷贝无 GL error，fence 完成。
- 相机移动时 field 有 48 个 RGB texel 改变，复位后 field 与 receiver 均和基线完全一致。
- 移动阶段还有 host response 和 fog 输入变化；实验不是只操纵相机的严格 A/B。
- 端到端 A/B receiver 断言失败，且失败原因是公式匹配率和 control 稳定率未达阈值，而非光学场没有变化。

**尚未证实**

- 48 个 field texel 改变中有多少由相机矩阵单独造成；此次采样同时改变了 host response/fog，无法从一次观察拆分贡献。
- host response 的具体变化由 `LightmapRenderState` 的哪个上游输入/更新节奏导致；现有日志未记录足以作单变量归因的前后完整参数时间序列。
- receiver A/B 失败的唯一代码根因，以及 native 光学变化具体映射到哪些最终屏幕像素。
- native 内部着色器哪个具体运算造成了所见 48 texel 的变化；native events 是 CPU 阶段/命令提交时间线，不是 GPU shader 运算的逐像素因果追踪。

## 范围与停止点

本报告仅分析本轮单次采样和其日志，没有再次启动测试，也没有修改 RTXPT 源码或提交代码变更。诊断补丁编译成功；GameTest 的结果为失败（最终 receiver A/B assertion）。按要求到此停止，不追加采样或修复。

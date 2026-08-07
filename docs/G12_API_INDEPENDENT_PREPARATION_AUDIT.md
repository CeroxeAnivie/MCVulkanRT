# G12 API-independent preparation audit

审计日期：2026-07-30；首轮 smoke 前复审：2026-08-05
源码基线：`ede6864c Complete G8-G11 semantic handoff foundation` 加当前 G12 工作树
已解析 Provider：Maven Central `top.ceroxe.rt:renderer-api:0.5.2` 及其完整 runtime graph

本文件前半部分保留 0.5.1 首轮 smoke 前的历史证据；当前活动基线见文末的 0.5.2 复审。

## 结论边界

G12 的 API-independent host 工作已经完成，`0x31` 已通过 0.5.1 公共
`FramePrimitiveBatch` 接口接入，但完整 G12 仍为 `BLOCKED`。
当前代码已经把 Minecraft 26.2 的完整 transient inventory 分成三个互斥集合：

| 集合 | mask | feature | 当前结论 |
|---|---:|---|---|
| 已可组装 SceneTransaction | `0x1c6` | fire、leash、particle、weather、world border | host correctness PASS；最终 GPU 成本仍待 G12 实测 |
| presentation-owned | `0xe08` | name tag、block outline、entity outline、debug gizmo | 保留在原版 main target 后续 presentation 层，不伪装成 RT world geometry |
| frame primitive batch | `0x31` | block breaking、entity shadow、moving block | host preflight/CPU Oracle PASS；mesh/material residency、breaking receiver multiply 与逐帧 instance publication 已接入 0.5.1，仍待实机与性能收口 |

`0x31` 任一 feature 在资源 generation、纹理闭包、payload 形状、packed light、sprite
identity/UV 和 CPU Oracle 全部通过后，才允许准备对应 scene residency 与 immutable frame
primitive publication。residency 被 Provider 接纳前 publication 不可见；任一输入失败时不会发布
部分 SceneTransaction 或部分 frame batch，并分别保留 `INVALID_FRAME`、`STALE_GENERATION`、
`BLOCKED_TEXTURE` 和精确 failure site。

这不是完整 replacement PASS。未完成项仍包括 actor directional diffuse 的精确公开 API、Provider
apply/upload/BLAS/TLAS 性能、真实 runtime/world TLAS dispatch、GPU-shared composition、MC-like
heavy test、Minecraft smoke、JFR/NMT 和请求视口下的 1000+/500 FPS 门。当前禁止取消 vanilla
compile，也禁止把 host readiness self-test 的 PASS 外推为游戏内画面 PASS。

## 明确的 API 责任边界

本仓库当前阶段不实现 Path Tracing、DLSS Ray Reconstruction、DLSS Frame Generation、HDR、
LabPBR、Opacity Micromaps（OMM）或 Shader Execution Reordering（SER）。这些能力属于
`RTRendererAPI`/Provider 的通用渲染能力，由 API 侧另行设计、发布和验证；本项目只为其提供
经过 Minecraft 语义、ownership/revision、事务和 fail-closed 门禁验证的 host 数据交接。Caustica
中已经存在的上述能力不能作为 MCVulkanRT 的完成证据，也不能驱动本项目绕过当前 readiness gate。

## 已闭合的 host 链

- resource reload 时冻结全部 10 个 destroy-stage texture，并把 breaking 校验绑定 exact
  resource generation 与 vanilla `RenderShape.MODEL`。
- shadow 使用 primitive-only CPU Oracle 重建 exact transformed quad、UV 与 alpha/color fingerprint。
- moving block 捕获最终 baked quad；outline 二次提交不重复捕获主几何，zero-quad transaction
  不制造动态 owner，atlas UV 在 sprite owner 尚存时转换成 standalone texture 局部 UV。
- `RtTransientHostPreparation` 对三类 frame primitive 做两阶段全量验证；失败时不保留 partial prepared
  evidence，成功时同时发布 prepared kind/count/quad/vertex/byte/fingerprint。
- sprite validation 使用固定 65,536-slot epoch cache，常驻 `262,144 bytes`，无逐帧清表、Map
  或对象创建；epoch wrap 时才清零固定数组。
- scene reporter 和 JFR 同时记录 host-prepared/frame-primitive/failure kind/failure site/count/bytes/
  fingerprint，可从 MC capture 一直定位到 SceneTransaction admission blocker。
- reset、accepted scene reset、close 与异常路径清除 prepared delta/staging；Provider backpressure
  时保留同一 immutable delta，不重建或发布新帧。

## 联合性能审计发现与修复

本轮没有只看新增类，而是在同一工作树重跑 G0-G12 可执行门，并发现两类真实小对象放大：

1. actor unchanged frame 每帧调用 `RtActorModelOwnerKind.values()`，稳定分配一个 24-byte enum
   array。JFR 栈精确落在 `RtActorModelFramePayload.ownerKind`。改为显式 byte-to-enum switch 后，
   `rtActorSceneCompilerSelfTest` 恢复 `0 B/frame`，正式样本达到约 4.1-5.46M frames/s。
2. G6 每个 classification 构造反复通过三个 `knownMask()` clone enum arrays，使 cold evaluation
   达到 `20,648 B/evaluation` 并击穿 16 KiB 门。预计算私有 known masks 与内部枚举遍历表后，
   0.5.1 最终样本为 `5,320 B/evaluation`、约 136K evaluations/s；ordinal lookup 约 108M/s。
3. 0.5.1 接入后的首轮全链门暴露 frame primitive second-max `7.609 ms`，独立复跑吞吐又降到
   `86,563 FPS`。完整根因不是 `MULTIPLY` 运算本身，而是 breaking/shadow 的固定不可变 material
   被每帧重复构造。compiler 现在只保留 generation-bound 的 10 个 breaking + 1 个 shadow
   material，reset 清空，同代 texture ID 漂移直接失败；最终联合样本恢复到 `243,530 FPS`、
   `5,432 B/frame`、P95 `6 us`、second-max `0.151 ms`，没有放宽任何阈值。

额外审计清除了 transient failure/style/kind 解码的逐调用 `values()` clone，并让 particle mapping
复用冻结 sprite 的 `logicalTextureKey`，不再逐粒子拼接 String。`0x31` host-preparation 自测现在
独立要求三类合并 steady state 为 `0 B/attempt`，且吞吐不得低于 250K attempts/s；该门不包含
未来 API transaction 或 GPU 成本。

## 机械证据

同一工作树执行：

```text
rtActorSceneCompilerSelfTest             PASS, unchanged 0 B/frame
rtSemanticGateSelfTest                   PASS, 5,320 B/evaluation, one exact API blocker
rtTransientFrameOwnerSelfTest            PASS
rtTransientHostPreparationSelfTest       PASS, 3,110,327 attempts/s, 0 B/attempt,
                                         262,144 retained bytes
rtTransientSceneCompilerSelfTest          PASS
rtFramePrimitivePerformanceSelfTest       PASS, 243,530 FPS, 5,432 B/frame,
                                          P95 6 us, second-max 0.151 ms
rtReplacementReadinessGateSelfTest       PASS (host gate only)
clean check remapJar                     PASS, 29 tasks
smoke harness unit tests                 PASS, 52 / 52 (Minecraft not launched)
```

故障覆盖包括：三类 `0x31` 合并、mapped + presentation + frame primitive 混合帧、no-partial
transaction、breaking stage 0/9、shadow transformed vertices/color、missing texture、stale
generation、invalid moving-block packed light、sprite resolver exception、empty-frame evidence
清理、zero-quad moving block 和 UV normalization。

## API 0.5.1 接入状态

正式发布且由 Gradle 解析的 0.5.1 公共 API 已能表达 breaking/shadow/moving-block 的共享
mesh/material residency、逐帧 primitive batch，以及 breaking 对 receiver 的精确 `MULTIPLY`
composition。当前实现已经接回 transaction acceptance、deferred request identity、
submitted-only motion history 和取消/失败/关闭 discard，并用 Oracle 断言 breaking material 没有
退回 alpha-over。三类 geometry/transaction/no-partial 故障门已通过；实机 smoke 与 Provider 性能
证据仍未执行。不得读取 Provider 实现包，也不得在剩余 blocker 与性能证据闭环前让 G9/G10
把 `0x31` 计入最终 RT ready。

## 首轮 smoke 前的 world-layer 合成闭环

完整 CFR 复审确认 `GameRenderer.renderLevel()` 在 `LevelRenderer.render()` 返回后继续绘制手持、
屏幕效果与 3D crosshair；GUI 和 entity-outline blend 又位于更后的原版阶段。旧 G12 候选在
`LevelRenderer.render()` 返回后才复制 RT color，虽然能保住手持和 GUI，却会覆盖已经在 level
frame graph 中画出的 name tag、block outline 与普通 debug gizmo。此前的
`POST_RT_PRESENTATION` 因而只有分类，没有完整执行链。

当前候选把 RT copy 注册为 `LevelRenderer` frame graph 中的
`mcvulkanrt_rt_world_composition` read/write pass，位置在 transparency/weather/clouds 之后、
always-on-top 之前。只有 `composeWorld()` 返回成功才重放 display-space phases；失败或 warmup
时保留完整原版 frame graph 输出，不产生半重放。重放顺序保持为 see-through name tag、name
tag、world text、normal shape outline、normal gizmo，再单独从混合 `afterTerrain` phase 中选择
`ShapeOutlineFeatureRenderer.TYPE`。该选择不会执行同 phase 的 particle group，因此不会在 RT
粒子之上重复叠加 vanilla particle。entity outline 继续由后续 `doEntityOutline()` 合成，
always-on-top、手持、屏幕效果与 GUI 继续走原版后续路径。

正常 draw group 热路径没有新增过滤分支或 `ThreadLocal`。成功合成后才遍历少量 presentation
phase，并复用 vanilla 已准备、已上传的 `PreparedRenderType`/`StagedVertexBuffer` draw；不会重新
构建顶点或重新 upload。运行时新增 `postWorldReplays` 守恒计数，smoke harness 强制
`postWorldReplays == compositions`，孤立 replay 直接使 presentation gate fail-closed。

同一首轮 smoke 前候选的机械证据：

```text
compileJava                             PASS
rtVulkanLeasePresenterSelfTest          PASS, orphan replay fail-closed
clean check remapJar                    PASS
smoke/JFR Python tools                  55 / 55 PASS
remapped JAR                            103,027,554 bytes
SHA-256                                 166DEF69FF073D4C6DBA70D280D0757C
                                        5E3C298C4446098827F67452EAD793E4
build metadata                          rendererApiVersion=0.5.1
embedded renderer artifacts             api/core/nvidia 0.5.1; no 0.5.0
```

按用户要求，此候选停在第一次 Minecraft smoke 之前；没有用 host/Mixin 字节码证据冒充实机
Mixin application、视觉、JFR/NMT 或性能 PASS。

## 0.5.1 发布制品与剩余能力边界

Gradle 在刷新发布元数据后解析到的 Maven Central runtime graph 为 `renderer-api`、
`renderer-core`、`renderer-nvidia` 0.5.1。实际 JAR 证据为：

| artifact | bytes | SHA-256 |
|---|---:|---|
| `renderer-api-0.5.1.jar` | 266,596 | `01FDC719CAAAB5D41C23F105B02950877CCD69EB3412DDE2E72B6F1B2B898851` |
| `renderer-core-0.5.1.jar` | 3,640,776 | `9671A5D4971816BA536F1D46722AD4A03F134C841B0D39ABB72564DC47FD51B5` |
| `renderer-nvidia-0.5.1.jar` | 56,510,609 | `43EA8535AF1E8D3FACD9F93AC0015B0B0B0CBC3DF1EAE7A430C41B61678EA71B` |

Loom `processIncludeJars` 后的最终嵌套 JAR 会增加 Fabric 包装元数据，因此不能要求与 Central
原始字节哈希相同。最终 remapped JAR 中的嵌套证据为：API `269,908 bytes` /
`08EB78389D8DFCF41A69F3CF1914126F8EE07D96F8AED043346B381C905F0BD6`，core
`3,658,056 bytes` / `5D01216E5B08C14CDBD3DE589B955A129C9F6FF0B5D506668F79775F9FC85918`，
nvidia `56,512,276 bytes` / `1F4F15C32BB1C44DFEA08E1378E864E6905D1CB09F13F652F819F3B70D6784C9`。
嵌套 API 已机械确认包含 `CardinalLightingState`、`SurfaceOverlayState$CompositionMode` 与
`InstanceRenderState`，且 outer JAR 不含任何 renderer 0.5.0 条目。

0.5.1 的 receiver `MULTIPLY` 定义为 `receiver * mix(1, overlayRgb, alpha)`，因此 breaking
blocker 已真实解除。`CardinalLightingState` 则明确按未扰动几何法线的 dominant axis 选择六个
离散 multiplier；MC 26.2 `entity.vsh`/`light.glsl` 使用两条方向向量的连续 dot product，并在
`PER_FACE_LIGHTING` 下分别计算正负法线。CPU Oracle 的旋转法线 `(0.8, 0.6, 0)` 反例得到
vanilla 约 `0.982`、dominant +X 约 `0.497`，差约 `0.485`。因此 0.5.1 尚缺通用的
per-instance directional diffuse state；actor compiler 与 semantic gate 必须继续 fail-closed。

## 0.5.2 活动复审（smoke 前）

0.5.2 的 `DirectionalDiffuseState` 已完成公共契约 probe，并由 Gradle 依赖解析为活动
`rendererApiVersion=0.5.2`。MC 26.2 的两条方向光严格映射为：DEFAULT
`normalize(0.2, 1.0, -0.7)` 与 `normalize(-0.2, 1.0, 0.7)`，NETHER 仅将第二方向的
Y 分量翻为 `-1.0`；两条强度为 `0.6`、ambient 为 `0.4`。`PER_FACE_LIGHTING` 选择
`FLIP_ON_BACK_FACE`，普通面选择 `KEEP_AUTHORED`，坐标空间固定为 `WORLD`。

维度 profile 随 actor frame 的 owner/published-frame 生命周期传递，避免全局可变状态与
dimension transition 错配。profile 变化时编译器只发布 `SceneInstance.renderState` 更新；
CPU 回归验证 DEFAULT→NETHER 为 `meshCount=0, instanceCount=1`，因此没有把 root rotation
或维度光照退化成 mesh/BLAS churn。0.5.2 host probe、`compileJava`、actor scene Oracle、
semantic gate 已通过；第一次 Minecraft smoke、Provider GPU 实测、JFR/NMT 与实际 FPS
刻意未执行，等待该门之后再验证。

## Caustica clean-room 适配复审（smoke 前）

只读审计 `ComfyFluffy/Caustica` 后，当前实现只吸收“动态几何内容未变化时不重建 BLAS 输入”的
工程模式，不复制其 `LevelRenderer` 入口接管、presentation 实现或源码。Caustica 的流体 mesher
明确不保留 vanilla 的 light/overlay/normal，因此它只能作为覆盖范围和行为对照，不能作为本项目
的语义来源。

当前实现只落地了粒子 material-ID scratch 复用：`RtTransientSceneCompiler` 在 live 粒子数量
超过 high-water mark 时才扩容 `long[]`，`RtTransientParticleMeshBuilder` 只读取实际粒子数量的
scratch 前缀。它减少正常帧的数组分配，不改变粒子几何、材质、generation、owner/revision 或
SceneTransaction admission 语义。

本轮明确没有改变 particle、fire、weather、world-border 或 leash 的 mesh rebuild 语义，也没有
落地 transient payload 的 hash-only mesh reuse。该方案已主动否决：即使 fingerprint 无分配，64-bit
碰撞也可能误复用旧几何，违反 fail-closed 正确性。actor 链中原有的 transform-only mesh/BLAS
复用仍按现有 owner/revision 契约保留；本轮没有扩大其适用范围。Caustica 仅作为功能覆盖和算法
对照，未复制其直接 takeover/presentation 代码或 fluid 语义。

frame primitive 链则在现有两代 residency owner 内安全吸收了“内容不变才复用”的模式。breaking
以同一 resource generation 内的 exact block-state/model-seed/material identity 查找 frozen-model
候选；moving block 以稳定 owner identity 查找候选后，仍逐元素比较 position、normal、UV、light、
color、index 和 material ID，任一字段变化都分配新 mesh identity 并 retire 旧 residency。identity
和 fingerprint 都不单独承担正确性判定；generation reset、prepared discard 与空帧 removal 会同步
清除对应 binding。moving-block material ID 也改为可扩展 scratch，只消费 live quad 前缀。

新增回归覆盖两类 cardinality/完整性反例：前一帧粒子数较大、下一帧粒子数变小时不会读取 stale
material ID；同一 moving owner 改变 sprite/material 时必须重建并移除旧 mesh。JFR 定位到旧 mixed
frame-primitive 路径由每帧 frozen-model/geometry 重建触发多次 G1 pause，尾延迟连续击穿 5 ms 门。
exact reuse 后完整 `check` 样本为 `222,937 FPS`、`3,626 B/frame`、P95 `8.3 us`、second-max
`0.355 ms`、最大 `0.376 ms`，并把 allocation gate 从 8 KiB 收紧到 4.5 KiB。该 host 证据仍不代表
Provider GPU、Minecraft smoke、JFR/NMT 或请求视口 FPS 已通过；首次 smoke 前仍禁止取消 vanilla
fallback gate。

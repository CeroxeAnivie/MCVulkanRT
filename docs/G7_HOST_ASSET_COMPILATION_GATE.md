# G7 宿主资产编译与所有权门

审计日期：2026-07-27
审计仓库：`<local-root>\code\MCVulkanRT`
基线提交：`04a7052583431c3da799a6c195f79b590c690b51`

> 当前累计实现已完成 G10；本文保留 G7 的原始交付证据，并在末尾追加 G0-G10 收口时对
> G7 热路径的复审结果。G8 原子 transaction、HUD 与 Provider apply 性能阻塞证据见
> `G8_SCENE_TRANSACTION_GATE.md`；presentation 累计证据见 `G10_VULKAN_PRESENTATION_GATE.md`。

## 结论与边界

`G7 - host asset compilation` 在宿主 CPU 资产编译、稳定 ID、内存租约、队列和
completion validity scope 内为 `PASS`。同一源码链上的 G0-G7 构建、自测、故障注入、
Provider lifecycle 与 G7 专属 Minecraft/JFR/NMT 证据均已闭合。

G7 不调用 `SceneTransaction.apply()`，不拥有 GPUScene、BLAS/TLAS、frame、lease 或
presentation。`final performance/replacement cutover = BLOCKED`；1000+/500 FPS、真实 RT
dispatch/world TLAS/GPU-shared presentation 仍必须由 G8-G12 逐门证明。

## 架构

```text
G4 ready + exact dependency stamp
 -> client-thread semantic/resource preflight
 -> G5 immutable Section snapshot lease
 -> bounded/coalescing G7 task slots
 -> two workers read snapshot + immutable resource generation only
 -> exact two-pass quad walk and sized mesh allocation
 -> bounded completion queue
 -> client-thread full-stamp/resource-generation validation
 -> stable ID commit or exact rollback
 -> explicit result lease close at the pre-G8 boundary
```

- `RtAssetResourceCatalog` 在 reload apply 边界原子发布完整 generation；模型、quad、纹理像素、
  材质、tint 索引和引用闭包在发布前冻结。
- `RtAssetCompilationPipeline` 在 client thread 先处理 G4 authority debt 和 G6 blocker，再允许
  G5 capture；全局 G3/G4 ordered debt 存在时不消费 ready queue，避免把必败 preflight 搬入
  第二个等待队列。BLOCKED 与 retryable backpressure 仍使用各自有界 owner。
- `RtAssetCompiler` 使用 128 个固定 task slots、2 个 platform workers、64 MiB 全局结果预算和
  32 MiB 单结果预算。提交不等待 worker/GPU；同 key pending task 原位合并。
- worker 不读取 mutable authority registry。completion 回到创建 compiler 的 owner thread 后，
  才以完整 task stamp 和当前 resource generation 做 allocation-free validity 校验。
- 非空结果只有通过 completion validation 才 commit 稳定 mesh/instance ID 和 asset generation；
  stale/失败结果精确 rollback 新 ID reservation 与 result bytes。EMPTY 仅在已有资产需要 removal
  identity 时复用 ID，不为空 Section 预分配永久 ID。
- live owner 明确判定为全空气且 exact generation 从未发布 identity 时，在 preflight 本地 no-op；
  不占约 215 KiB snapshot slot、不进入 worker、不分配 ID。已发布非空资产变空仍走完整
  capture/compiler 路径，产生精确 mesh/instance removal，不能被该快路吞掉。
- result 是显式 lease；关闭前可读，关闭后 fail-fast。snapshot、task、completion、result bytes、
  ID reservation 和 worker shutdown 均有独立债务。

## G7 暴露并压下的劣化苗头

1. 初版 worker 在完成前读取单写者 registry 并创建 authority/content view，既有竞态风险，也在
   每次 build 前后制造对象分配。现已改为 worker 只构建不可变输入，owner-thread poll 统一校验。
2. 初版稳定 ID 在 worker 构建期即可提交，stale completion 可能留下错误 generation。现改为
   reservation/prepare/commit 三阶段，只有 owner 校验通过才 commit；stale 精确 rollback。
3. 初版 EMPTY build 会无条件建立 ID。现只有真实历史资产 identity 才生成 removal generation，
   从未发布过资产的空 Section 保持零 ID。
4. 初版 worker 定时 `poll()` 会空转。现使用 interruptible `take()`，close 以 interrupt + join
   收束；worker 未停止时保留可见债务，不竞争性伪清理。
5. 最终对抗审查发现两个未被 smoke 触发的故障边界：内部未发布结果曾走 public `close()`，以及
   worker completion backpressure 没有回到 pipeline retry owner。现分别统一到 exact
   discard/rollback，并进入既有 bounded deferred queue；独立计数避免与 submit backpressure 混淆。
6. resource preflight、authority drain、semantic blocked、capture backpressure、submit
   backpressure 和 completion backpressure 均分项记录；任何一类不能用总债务掩盖另一类。
7. G0-G10 累计 smoke 暴露出 ready queue 在全局 authority debt 存在时仍被消费，导致大量确定会
   失败的 live preflight。现 `snapshotAdmissionBlocked()` 直接暂停 admission，原 coalescing ready
   owner 保留所有 key；同 tick 罕见竞态仍通过 `requeueReadySection` 无损回到原 owner。
8. 独立 `RtAwaitingAuthoritySectionQueue` 只是在相同 owner 之间搬运稳定 key，增加约 4 MiB
   primitive 常驻内存且扩大状态空间。现已删除；兼容 snapshot 字段固定为零，便于历史工具继续
   解析，同时明确证明该债务不再存在。
9. 原 EMPTY 虽不提交 G8 change，仍会先占 snapshot/worker/编译预算。现新增
   `EMPTY_SECTION` admission 与 exact `hasPublishedIdentity` 判定；never-published 空 Section 本地
   结束，非空→空 removal 仍有确定性回归，避免性能优化破坏场景删除语义。

## 机械与故障门

专项入口：

```powershell
.\gradlew.bat rtAssetCompilerSelfTest --rerun-tasks --no-daemon --console=plain
```

覆盖：确定性模型变体、quad shape/winding/material closure、stable ID generation、EMPTY removal
identity、resource generation、AO/animation/fluid/origin blocker、closed/非法 snapshot、stale
completion、worker 禁读 mutable authority、wrong-thread poll、pending coalescing、异 key容量、
result bytes、重复 close、shutdown debt、ID ABA/rollback/retire，以及 G4 ready -> G5 capture ->
G7 completion 的累计链。

最终新增的 1-byte result-budget 故障注入证明：worker completion backpressure 不丢 Section，
只保留稳定 key 并重新执行 G4/G5 preflight；无 result lease/byte 泄漏，close 后 deferred/pending/
building/completed 债务全部归零。

最终累计门样本：G1 `1,409,543 commands/s`；G2 `30,798,038 events/s`、0 allocated bytes；
G3 `18,648,853 events/s`、80 allocated bytes；G4 `16,387,210 events/s`、P95
`0.3043 ms`、最大 `0.6213 ms`；G5 `10,616 captures/s`、`2,058 B/capture`、P95
`0.25 ms`；G6 `67 classified / 22 supported / 45 blocked`；G7 `1,923 heavy builds/s`、
P95 `1.049 ms`、最大 `5.3660 ms`、第二大 `5.0956 ms`。Provider open/close 为
`685.1409/50.9158 ms`，`cleanupComplete=true`。

此前累计门的保守 G7 样本为 `778 builds/s`、P95 `2.097 ms`、最大 `17.9723 ms`；两组
极值均保留，不能用最终较快样本覆盖历史累计运行。最终 remapped JAR SHA-256 为
`99A4080817ADCF1FB206CF954CDB18A9BFBB27A4ED821297F24315ACEF3FA985`，263 entries。

## G7 专属 Minecraft smoke

同一 G7 runtime 逻辑候选实际运行 120 秒：`-Xmx5G`、2560x1440、render distance 32、动态
视角、方块变更、1536-block traversal、JFR 与 NMT。smoke JAR SHA-256：
`9D0E786560F0A42D957A7CF41D9EA815731C6943FD701E244E432D78341FE7B3`。

最终连续三个周期为 `PASS`：

```text
captures=70020
acceptedCompletions=69592 resultsClosed=69592
built=132 empty=69460 stale=0 failures=0
ready/awaiting/deferred/task/resultDebt=0
semanticBlockedDebt=34260 (explicit BLOCKED, not retry debt)
submitBackpressure=428 deferredOffers=428 deferredPolls=428 maxDeferrals=1
stableIds=66/524288 stableIdPrimitiveBytes=409600
G7 p95=2048 ns max=3284800 ns secondMax=1376100 ns
G5 p95=250000 ns max=3113300 ns secondMax=1902700 ns
G4 rejectedStamps=0; G2 overflow/sequence/thread failures=0
```

日志逐字段证明 428 次全部来自 task-slot `submit()` backpressure：pipeline submission 与
compiler 总数均为 428，deferred offers/polls 也均为 428。最终对抗审查新增的 completion
backpressure 分支不在该 smoke 正常路径中；它由上述确定性故障测试单独覆盖，因此没有把旧
smoke 伪装成该异常分支的运行证据。

生产 harness 返回 1，仅因为 G8-G12 的 runtime dispatch、world TLAS、shared presentation、
replacement/FPS markers 尚未实现。G7 scope 与最终 replacement verdict 分开记录。

## JFR、NMT 与内存

- JFR：`<user-home>\AppData\Local\Temp\mcvulkanrt-smoke-1785149546.jfr`，
  SHA-256 `820F93F0C179F864C46DDF480E366623E927C43A6CFBC1DD65FE2D3C7AC2056A`。
- NMT：`<user-home>\AppData\Local\Temp\mcvulkanrt-memory-audit-28372.txt`，
  SHA-256 `D4FCA95E4E511C5845CB30D5D85EF5E40A1C841294E7312BCC9E057D793DE9FD`。
- peak working set `3,357 MiB`（上一候选 `3,719 MiB`）；private 约 `4,630 MiB`。
- Java heap committed `2,191,360 KiB`；审计采样 heap used 约 `1.40-1.73 GiB`。
- NMT committed `2,644,444 KiB`；MCVulkanRT 命名对象稳定 `15.241 MiB`。
- 161 次 GC pause 总计 `1.02 s`，P95 `15.4 ms`，最大 `33.9 ms`。
- JFR top allocation/execution 均无 MCVulkanRT；早期 worker validity view 栈在最终录制中消失。

正式 27-neighbor dependency stamp 约产生 `84.4 MiB` 分配，是 G4/G5 exact provenance 成本，
不是泄漏；G5 仍约 `2,059 B/capture`，低于 4 KiB 门。vanilla client 稳态约 300-330 FPS，
不能解释为最终 RT 1000/500 FPS，因为 G8-G12 尚未实现。

## 可排障性

异常从前向后定位：G2 event sequence/debt -> G3 owner generation -> G4 ticket/revision/stamp ->
G5 capture ticket/failure stage/lease -> G6 verdict/blocker/debt -> G7 admission trace/task state/
completion status/ID generation/result bytes。G7 能区分 authority drain、semantic block、capture、
submit 和 completion backpressure；stale completion 保存 section key、level/record generation、
capture ticket、resource generation、duration 和 rollback 后债务。无需从 shader、画面或 Provider
内部 BLAS/TLAS 倒推宿主问题。

G0-G10 最终收口新增低频 JFR aggregate `top.ceroxe.mcvulkanrt.G7AssetPipeline`。它只在
`mcvulkanrt.takeoverFlightRecorder.enabled=true` 时由 10/30 秒 reporter 发出，不在每个 Section
热路径创建事件；字段直接覆盖 preflight/EMPTY、submission/completion backpressure、三类队列、
compiler task、result lease/bytes、trace overwrite 与 gate failure。

## G0-G10 累计复审追加证据（2026-07-28）

最终同源码机械门中 G7 为 `1,968 builds/s`、P95 `1.048576 ms`；`clean check remapJar` 与
全部故障注入通过。80 秒真实世界负载记录：

```text
preflight attempts       89,408
empty local no-op        55,053
worker started           66
compiler EMPTY           0
preflight awaiting       0
task/result debt         0 / 0
awaiting primitive bytes 0
```

这与旧候选 `preflight=247,725 / worker started=23,404 / compiler EMPTY=23,383` 形成同类路径的
明确收敛证据。JFR 为
`<user-home>\AppData\Local\Temp\mcvulkanrt-smoke-1785174815.jfr`
（SHA-256 `20A015AC27ECA9E0FE81461199C465BDD9D60BABE87BBD7830C65522C9DFF7C9`），NMT 为
`mcvulkanrt-memory-audit-35788.txt`（SHA-256
`0D4B091277919FA92F95C2549EA7D44812A06F50175BE7BFEE91967BDEC0D00E`）；peak working set
`3,291 MiB`、NMT committed `2,596,845 KiB`。该轮 renderer 无 failure；harness 唯一失败是
当时 motion 参数隐式要求不存在的 screenshot producer，工具契约已修复，不能把工具假门写成
renderer 失败。

## G8 交接边界

下一门是 G8 `SceneTransaction` 原子接纳。G8 只能消费已验证且仍 open 的 G7 result，必须在
单一 transaction 中保持 texture -> material -> mesh -> instance 引用闭包，并在 accepted
revision 精确匹配后才前移 host ledger。G8 是逻辑 scene acceptance，不是画面接管；G9/G10
分别负责 rendered revision 和 GPU-shared present。

从 G8 开始增加左上角观察型 HUD：状态至少区分 `HOST ONLY / SCENE ACCEPTED /
FRAME SCHEDULED / RT PRESENTING / BLOCKED / FAILED`。在 G9/G10 尚无真实 completed/presented
RT frame 前显示 `RT FPS: N/A`，不得用 vanilla FPS 冒充；HUD 只消费 ledger/diagnostics，
不得反向驱动 gate。

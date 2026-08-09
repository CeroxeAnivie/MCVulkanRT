# G0-G5 累计联合验收

验收日期：2026-08-09
范围：G0 public boundary、G1 renderer lifecycle、G2 authority transport、G3 membership/ABA、
G4 content/light/dependency、G5 immutable snapshot handoff

## 结论与边界

```text
PASS     G0-G5 closed scope
BLOCKED  G6-G12 semantic/compiler/transaction/frame/presentation/final replacement scope
```

这是同一最终候选上的累计结论，不是六个孤立自测的拼接。G5 运行拓扑为：

```text
G0 public API/SPI audit + G1 real renderer owner
 -> G2 bounded MPMC event transport
 -> G3 single-writer membership/generation/reconciliation
 -> G4 ordered content/light/dependency readiness
 -> G5 MinecraftSnapshotSource
 -> fixed immutable pool lease
 -> bounded live auditor
 -> close/release
```

G6 semantic gate、G7 compiler、G8 transaction、G9 frame、G10 presentation 和 G11 dynamic owners
均未安装。日志中的 `G11 resource reload audit` 只命名资源输入 generation 生命周期；G5 的
resource-epoch snapshot 需要该输入，但没有安装 G11 environment/actor/transient owner，不能把
名称误判为下游语义链泄漏。

## 完整根因修复

真实 Fabric 事件顺序允许 `BLOCK_ENTITY_LOAD` 早于同 Chunk 的 `CHUNK_LOAD`。旧 registry 会把
这种合法乱序直接分类为 stale，导致 G3 看似局部正确、G5 实机却无法形成完整 snapshot owner。
修复后的不变量是：

- block entity admission 保留有界 reconciliation debt，Chunk admission 永远优先；
- 未发布的 `ADD -> REMOVE` 可以精确取消，不制造幽灵 owner；
- 只有连续 256 次 deferral 后仍无 Chunk owner 的事件才分类为真正孤儿；
- world transition 清空等待 debt；attempt/recovered/expired/max-deferrals 全部可观测；
- fault tests 覆盖乱序恢复、取消、超时、容量和 world transition，终态不允许遗留 debt。

G5 过去只证明 factory 存在，没有真实 consumer，因此无法证明 G4 ready 到 immutable close 的
交接。本轮新增的 auditor 只保留 64 个 primitive key，每 tick 最多扫描 64 个 ready hint、最多
执行一次 full capture，并受 `500 us` preflight wall budget 约束。它不安装 G6/G7 owner，捕获后
立即 close；任何 pool backpressure、错误线程、非法 source、release failure 都 fail closed。

另一个可观测性缺陷是 first-capture 冷样本曾被当成最终性能。现在 factory 和 auditor 在同一个
target-reached tick 导出同一最终快照；smoke parser 强制 capture/release/latency sample 与
P95/max/second-max 四字段逐项守恒，first-capture 不再具备终态资格。

## 机械累计门

最终累计机械样本：

```text
G1  1,287,735 commands/s, maxQueueDepth=4,095
G2  29,892,863 events/s, allocatedBytes=0
G3  17,076,779 events/s, allocatedBytes=80
G4  15,030,045 events/s, allocatedBytes=5,952
G5  15,743 captures/s, 2,016 B/capture
    P95=250 us, max=394 us, second-max=353.9 us
```

`compileJava + test` 为 `BUILD SUCCESSFUL`；smoke 工具 70 项测试全部通过。G5 自测还覆盖
full halo/center、resource/origin/dependency stamp、copy 中途 stale、异常释放、wrong thread、
pool ABA/backpressure、use-after-close、trace overwrite、entity/BE source validity 和 fatal
`Error` 不被误吞为可恢复 `SOURCE_FAILURE`。

Provider 自测会启动 NVIDIA `nvngx_update.exe`。这些子进程在 Provider JVM 退出后仍继承 stdout，
可让 Gradle 等待 EOF；只有父进程已消失且 executable 精确位于 NVIDIA DriverStore 的 updater
才被终止。该外部句柄行为与 MCVulkanRT gate 结果、Minecraft 进程内存分开归因。

## 最终 Minecraft Smoke

```text
candidate SHA-256  0DE946DA107AF2342F5A9BC90A8D7782C8137A3845592C96B1FBC613FE40907F
resolution         2560x1440
render distance    32
heap cap           -Xmx5G
world entry        automatic, 13.8 s after launch
active window      40.0 s after world entry
harness            PASS
```

终态守恒：

```text
G2 accepted=consumed, debt=0, overflow/thread/sequence/external failure=0
G3 stale=0, pending=0/0/0, retiring/tombstone/reclamation debt=0
   beOwnerWait expired=0, firstFailure=NONE
G4 pendingTotal/contentQueue/stagedSectionLights/frontiers/tickets=0
   stamps captured/validated=64/64, rejected/stale=0/0
G5 target=64/64, attempts/captured/released=64/64/64
   active leases=0, invalid/source/wrong-thread/closed/backpressure/stale=0
```

G4 peak debt 为 `60,267`，约 33 秒后清零；这证明下游 G5 没有通过绕过 readiness 获得样本。
最终 G5 live latency 为 P95 bucket upper bound `5 ms`，max `6.8243 ms`，second-max
`6.7837 ms`。它是 20x20x20 AO + 18x18x18 block/fluid/light + 16x16x16 seed/tint/fluid
surface 的真实同步复制成本，不得与 synthetic `250 us` 混为同一指标。一次 capture/tick 的隔离
预算下没有 slow-frame/stall；G7 必须另证大量 Section 的持续收敛速度。

`target=64/64` 证明的是 G4 ready 到 G5 immutable close 的真实交接，不是全 RD32 世界已被
编译或消费。G5 auditor 达标后停止主动抽取；尚未进入 G6/G7 的 Section eligibility 仍由固定容量、
按 key 合并的 ready owner 持有，并在 registry shutdown 清理，其数组与索引成本已进入本轮 retained
heap/NMT 边界。全世界持续消费速度和终态 ready debt 属于 G7，不得由本轮 64 个样本外推。

## JFR 与内存

JFR active 区间：69 次 GC collection，总暂停 `601.271 ms`，最长 `40.074 ms`；完整 recording
按 pause event 统计为 124 次、`786 ms`，median/P95/max 为 `6.37/13.7/40.1 ms`。二者统计口径
不同，均保留。active humongous GC、JFR data loss、slow-frame candidate、visible stall 均为零；
MCVulkanRT 不在主导 allocation/execution top。

| 候选 | peak WS MiB | heap committed KiB | live heap B | NMT committed KiB | MCV 命名对象 B |
|---|---:|---:|---:|---:|---:|
| G4 基线 | 3,464 | 2,027,520 | 1,157,495,880 | 2,518,362 | 11,217,784 |
| G5 上一候选 | 4,278 | 2,850,816 | 1,229,755,992 | 3,353,253 | 18,473,712 |
| G5 最终候选 | 3,708 | 2,269,184 | 1,233,262,576 | 2,764,371 | 18,473,624 |

最终相对 G4 的 live heap 增量是 `75,766,696 B`，其中固定 G5 primitive payload
`43,100,160 B`；相对上一 G5 候选，命名对象减少 `88 B`，heap commit 降低 `581,632 KiB`、
peak working set 降低 `570 MiB`。因此 `4,278 MiB` 已被证伪为 retained-growth 趋势；它是 JVM
自适应 commit/采样窗口波动。固定 payload、resource input catalog 与 MC world live set 仍分别
记录，不能用总量下降掩盖任一 owner。

证据：

```text
JFR    <user-home>\AppData\Local\Temp\mcvulkanrt-smoke-1786249629.jfr
       SHA-256 3B8653247D9A440CAB23754F03851F6BD54C4450469F79029B811A546798A2CE
NMT    <user-home>\AppData\Local\Temp\mcvulkanrt-memory-audit-40172.txt
       SHA-256 7B52385224C9F336A9DB0A3466383671D8202B43733C0371307167D485837174
log    D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\logs\latest.log
```

## 排障闭环

出错时按证据方向定位，不从最终画面反推：G2 sequence/debt -> G3 generation/reconciliation/
BE owner wait -> G4 ordered content/light/frontier/ticket/dependency stamp -> G5 preflight admission ->
capture ticket/status/failure stage -> pool lease/release -> final latency distribution -> JFR/NMT/live owner。
每一环都有稳定计数和终态，因此 transport 丢失、合法乱序、stale dependency、source failure、
pool 泄漏和纯 JVM commit 波动可以被区分。

## 停止点

G0-G5 closed scope 没有未解释 blocker、未收敛 debt、owner 泄漏或已观察到的性能增长模式。
这不等于 G6-G12 已通过，也不证明 RT 画面、BLAS/TLAS、presentation 或最终 FPS。按阶段约束，
本轮提交并推送后停在 G5，不进入 G6。

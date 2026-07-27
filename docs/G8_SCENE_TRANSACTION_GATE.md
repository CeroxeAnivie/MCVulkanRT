# G8 SceneTransaction 原子接纳门

审计日期：2026-07-27
审计仓库：`<local-root>\code\MCVulkanRT`
父基线提交：`201e8d45de16f280786c03698809532f553b9233`（G7，已推送）

## 结论与边界

`G8 - atomic SceneTransaction acceptance` 在宿主事务原子性、revision 因果、异常失败关闭、
result/retirement owner 和有界诊断 scope 内为 `PASS`。G0-G8 已在同一源码、同一
RTRenderer API 0.3.0 解析依赖和同一最终候选上累计构建与故障验证；最终 Minecraft smoke
证明 G7 completion、G8 result lease 和 pending transaction debt 均可收敛到零。

该结论**不等于全链性能通过，也不等于 RT 画面接管**。G10 累计复验已把 apply 分成
Provider execution、submission queue、owner observation 与 wall latency：最新重压中 execution
P95 为 `3 ms`、最大 `306.6509 ms`，早期 `2.1049631 s` 极值属于 owner observation/wall，
不得再错误归因成 Provider 单次执行；JFR 仍直接采到
`VulkanGpuSceneUploadPlanner` 的大块分配。0.3.0 已知的全场景引用扫描、active-map copy 和
GPUScene upload 放大仍为 `BLOCKED(PROVIDER_*)`。G9-G12 的 frame、rendered revision、
GPU-shared presentation、RT FPS 与 replacement 也全部保持 `BLOCKED`。

## 架构与权威边界

```text
G7 open result lease / exact retirement identity
 -> bounded latest-key result owner
 -> owner-thread current-stamp validation
 -> one dependency-ordered immutable transaction
      texture -> material -> mesh -> instance
      instance removal -> mesh removal
 -> single in-flight apply ticket
 -> exact acceptedSceneRevision comparison
 -> accepted ledger commit + result close + retirement acknowledgement
```

- `RtSceneTransactionAssembler` 是 client-thread G8 owner；同时最多一个事务 in-flight。
- `RtSceneTransactionFactory` 只组装公开 API transaction，不读取 Renderer 实现类、BLAS/TLAS
  handle、fence 或 timeline。
- revision 只在 submission lane 分配且不复用。只有返回 revision 与 transaction revision 精确
  相等时才推进 `acceptedSceneRevision`。
- `NOT_READY`、command queue full 与 Provider backpressure 保留同一 transaction 和同一批 G7
  leases 重试；Provider backpressure 使用 1 ms 起、50 ms 封顶的有界指数退避，退避期间仍执行
  G7/G8 maintenance。validation/order/state/device/mismatch/异常均 fail-closed。
- world/resource epoch 改变串行提交 reset。reset 接纳前不清理旧 stable IDs；接纳后才按
  level epoch 退休旧身份。
- Section retirement 在 removal 被 G8 接纳前保持 G3 `RETIRING`；`ABSENT/BUSY/READY` 精确
  区分无历史 identity、等待 acceptance 和可确认 retirement。

## HUD 与状态诚实性

左上角 HUD 通过 Minecraft 26.2 原生 `Hud.extractRenderState` mixin 只读消费 G8 ledger：

- 当前只可能显示 `HOST ONLY / SCENE ACCEPTED / BLOCKED / FAILED`。
- `FRAME SCHEDULED / RT PRESENTING` 仅为后续枚举预留，G8 不会伪造。
- G9/G10 尚无 matching rendered/presented lease，因此固定显示 `RT FPS: N/A`。
- HUD 不驱动 gate，不把 vanilla FPS、apply throughput 或 `accepted` 冒充 RT FPS/rendered。

## 故障、资源和联合回归

G8 专项测试覆盖：

- acceptance 是唯一 commit 点；apply admission 不推进 host ledger；
- command queue full 与 Provider backpressure 复用原 transaction；
- revision mismatch、apply exception、stale result、in-flight close；
- reset 串行化、显式 removal、G3→G8 retirement；
- 真实 G4→G5→G7→G8 pipeline unload；
- G7 submit backpressure 不能饿死 G8 maintenance；
- 无 identity 的 EMPTY completion 不占 scene-change batch 名额；
- HUD 对同一枚举状态复用不可变快照，空闲 tick 不创建空 drain；G7/G8 reporter 共享同一 tick snapshot；
- gateway/apply ticket 同步异常必须 fail-closed 并释放 batch；pipeline shutdown 必须先归还
  G8-owned result lease，再执行 G7 compiler 终局零债务审计；
- latency histogram 的空样本、bucket 等号、nearest-rank P95、maximum/second-maximum；
- empty/single/batched throughput、分配和最终 lease debt。

最终累计机械门（正常 GraalVM 配置）：

```text
G1  1,522,476 commands/s
G2  29,962,053 events/s, 0 B
G3  18,177,752 events/s, 80 B
G4  15,196,090 events/s, P95 0.4088 ms, max 0.7283 ms
G5  9,136 captures/s, 2,057 B/capture, P95 0.25 ms
G6  67 features / 22 supported / 45 explicit blocked / 0 unknown
G7  1,752 builds/s, P95 1.048576 ms, max 6.6755 ms, second 5.3307 ms
G8  batch 455,278 results/s, 350 B/result
    single 24,373 results/s, 1,777 B/result (8,192-result scored window)
    assembly P95 0.50 ms, max 0.3994 ms
```

GraalVM `jvmcicompiler.dll` 曾间歇性 access violation；崩溃批次不计代码结果。临时关闭 JVMCI
会改变 G6 冷分配基线，因此最终机械证据保持项目正常 JVM 配置、限制单 Gradle worker 后从
`clean` 完整成功重跑。G8 single-result 原 2,000 次短窗口曾在 10k-40k/s 间剧烈摆动；门没有
降低 20k/s 阈值，而是加入同 batch-shape 预热并把正式计分窗口扩大到 8,192 次，避免把
50-180 ms 的 JVM/OS 调度噪声写成算法确定性。

## G8 暴露并压下的劣化苗头

1. 初版 G7 submit backpressure 直接从 pipeline tick 返回，跳过 completion drain 与 G8 tick，
   会把 pending results、G7 leases 和 compiler completions 固定在容量上限。现只停止本 tick
   新 G7 admission，下游 maintenance 始终继续；确定性 blocked-worker 回归覆盖该环。
2. 无 identity 的 EMPTY completion 曾占用每事务 256 个 scene-change 扫描名额，稀疏真实资产被
   拆成更多昂贵 apply。现一次有界扫描会本地关闭全部 no-op lease，并单独收集最多 256 个真实
   scene changes；所有权计数严格守恒。
3. G8 reporter 曾在每个 accepted revision 打 INFO，未来高频更新会把诊断变成热路径负担。
   现只记录 installed、first-accepted、failure、30 秒 periodic 与 stopping；最终 smoke 仅 5 条
   G8 日志，同时保留完整漏斗。
4. latency 最初超过 10 ms 会落入 `Long.MAX_VALUE`，且没有 second maximum。现 bucket 扩展到
   20/50/100/250/500/1000 ms + overflow，并保留 maximum/second maximum；overflow 仍诚实显示，
   不截断真实超过 1 秒的 reset。
5. 原日志只有 transaction/debt，无法判断 apply 是否放大真实资产变化。现同时输出 result
   accepted/released、reset、texture/material/mesh/instance upsert、removal、P95/max/second-max。
6. 初版 HUD 每 tick 重建 `Component` 与 snapshot，且 G7/G8 reporter 对同一 tick 重复构造完整
   pipeline snapshot。现 HUD 按 takeover enum 预构建，publish 只有一次 volatile store；reporter
   复用同一 immutable snapshot，空闲 G8 tick 也不再创建空数组与 Drain record。
7. 同步 gateway/ticket 异常不能越过清理。`lifecycleSnapshot/apply/isDone/resultNow/failureNow`
   边界异常均 fail-closed，rollback retirement、释放 exact batch lease 并留下 failure code/type。
8. shutdown 的审计顺序必须服从 ownership 方向。G8 已从 G7 completion queue 取得的 result lease
   必须先归还，随后 G7 compiler 才能执行 terminal zero-debt audit；反序会把正常 in-flight close
   误报成 compiler leak。确定性回归直接覆盖该退出窗口。
9. Provider backpressure 原来可在相邻 client tick 立即重新进入相同的全场景 validation/upload
   planning，native capacity 尚不可能变化，却重复支付高成本。现保留 exact immutable transaction、
   revision、result leases 与 retirement marks，按 `1/2/4/.../50 ms` 有界退避；成功、终局失败、
   reset 与 close 都清除当前 retry debt。故障注入证明首次 backpressure 后不会同 tick 重提，最终仍
   以同一 transaction 接纳。
10. 仅有低频 INFO 无法把 JFR allocation/execution 与 G7/G8 owner 状态对齐。现增加
    `top.ceroxe.mcvulkanrt.G8ScenePipeline` aggregate，记录 retry deferred ticks/current/max backoff、
    transaction 漏斗、ownership debt、apply 四段 latency、upsert/removal 与 failure；事件只由既有
    reporter 冷路径发出，并有真实 `Recording` 逐字段回读测试。

## 最终 G8 Minecraft smoke

最终候选 remapped JAR：

```text
SHA-256 7B29450A27AA98508A04A238331B75211E0B60DE07C1573D1C8D262A30732826
size    45,314,845 bytes
entries 290
```

最终候选收敛运行：120 秒、2560×1440、render distance 32、方块变更、`-Xmx5G` 与 JFR。
生产 harness 返回 1，是因为默认仍等待 G9-G12 runtime dispatch/world TLAS/GPU-shared
presentation/replacement/FPS markers；G8 runtime marker 存在且最终 scope verdict 为 `PASS`。

```text
G7 completions/resultsClosed       66,635 / 66,635
G7 built/empty/stale/failures      40 / 66,595 / 0 / 0
G7 result leases/task debt         0 / 0
G8 logical built/accepted tx       39 / 39
G8 gateway admissions/backpressure 127 / 88 (same immutable transaction retries)
G8 accepted/released/stale results 66,631 / 66,635 / 4
G8 mesh/instance upserts           40 / 40
G8 pending/open lease debt         0 / 0
G8 apply failures                  0
G8 reset requested/accepted        4 / 4
G8 apply P95/max/second-max        100 ms / 578.5631 ms / 344.4085 ms
```

早期同一类候选为 101 个 logical transaction / 132 个 mesh upsert；identityless EMPTY 修复后
为 91/132；最终静态收敛场景为 39/40。不同 workload 的绝对 transaction 数不可横比，但三者
共同证明宿主不再按每个 no-op completion 提交 apply。即便如此，最终 apply P95 仍为 100 ms，
Provider O(scene) 成本不能被写成性能 PASS。

最终对抗审查后的候选另执行一轮用户可见 80 秒、`-Xmx5G` smoke。截图中的
`SCENE ACCEPTED / RT FPS: N/A` 是 G8 的正确诚实状态；它不代表 RT 图像已经接管。该轮主动叠加
32 区块视距、动态视角、方块 mutation 与 1536-block traversal，产生约 779k authority events、
89,400 resident Sections。截止快照仍处于活动压力而非静止 drain 点：G7 47,075 completions 与
47,075 results 已全部关闭，G8 `applyFailures=0`，但恰有 1 个 transaction / 2 个 result leases
in-flight；29,336 个 Section 因 G6 明示缺少 AO/fluid 输入而显示 `BLOCKED`。因此该轮是压力与
人工视觉证据，不冒充 quiescent zero-debt 样本；随后同一最终候选的 120 秒收敛运行提供了
上述 drain-to-zero 证据，确定性测试覆盖新增的异常与 shutdown 路径。

## JFR、NMT 与内存

- JFR：`<user-home>\AppData\Local\Temp\mcvulkanrt-smoke-1785154367.jfr`，
  SHA-256 `302F197F3EA82670581A4EC276D04E2D13570C030AEEFF955B89C9497893AFD5`。
- NMT：`<user-home>\AppData\Local\Temp\mcvulkanrt-memory-audit-556.txt`，
  SHA-256 `25DDE8531EB4652E17FBCAD420B3F4CBA437C1670FEB0AD1C0CAF7916B5A7A69`。
- peak working set `3,268 MiB`；采样 working set 最大 `3,244 MiB`。
- Java heap committed `2,084,864 KiB`；采样 heap used 最大 `1,749,353 KiB`。
- NMT committed `2,541,229 KiB`；MCVulkanRT 命名对象 `15,981,888 B`（约 `15.24 MiB`）。
- 活跃期 123 次 pause 共 `672.703 ms`，最大 `21.503 ms`；未发生 OOM。
- JFR top allocation 直接采到 Provider `VulkanGpuSceneUploadPlanner$Chunk`：41 samples、
  weighted `1,208.573 MiB`。这是采样估计，不是 retained bytes；它证明 apply 放大归因，不能
  解释为 MCVulkanRT retained leak。
- 最终 80 秒重压候选 peak working set `3,996 MiB`，heap committed `2,670,592 KiB`、采样
  heap used 最大 `2,511,657 KiB`，NMT committed `3,165,308 KiB`，无 OOM；更高占用与
  89,400 Section/大规模 traversal 同时出现，不能错误归因成 G8 retained leak。
- 最终 JFR 145 次 pause 共 `931 ms`，P95 `16.9 ms`、最大 `25.0 ms`；CPU top 为 Minecraft
  chunk/biome/render preparation，MCVulkanRT host 未进入 top。Provider
  `VulkanGpuSceneUploadPlanner$Chunk` 仍占 allocation pressure `3.54%`，已知 blocker 未消失。
- 最终收敛 JFR：`<user-home>\AppData\Local\Temp\mcvulkanrt-smoke-1785160834.jfr`，
  SHA-256 `489A8073E4FB3CAB3884871346F35680C0D10A6207D56765443FE59F9327395A`。
  205 次 pause 共 `1.16 s`，P95 `12.1 ms`、最大 `25.4 ms`；MCVulkanRT host 仍未进入 CPU top，
  Provider `VulkanGpuSceneUploadPlanner$Builder.build()` 占 allocation pressure `2.24%`。

## G0-G10 最终收口追加证据（2026-07-28）

最终同源码机械门为 G8 `1,031,816 batch results/s`；Provider backpressure 故障注入、真实 JFR
aggregate 回读以及 `clean check remapJar` 全部通过。正式 80 秒、`-Xmx5G` smoke 的 deployed JAR
SHA-256 为 `DE103F8C365767CC512BB7DE98E23E08DF595CDCD9D9153B62EF60D9155481`：

- JFR：`<user-home>\AppData\Local\Temp\mcvulkanrt-smoke-1785175267.jfr`，SHA-256
  `D714015FA27910E230D7B10DF6737F878128C8504EF8315A59FE0735B8761F80`。
- NMT：`<user-home>\AppData\Local\Temp\mcvulkanrt-memory-audit-10872.txt`，SHA-256
  `49BAA4AEFDB480496D94BE8BD13CF4B031214335DD8E298B9340D85B6D20003B`。
- peak working set `3,598 MiB`；heap committed `2,387,968 KiB`；NMT committed
  `2,844,375 KiB`。
- active GC pause 合计 `523.844 ms`、最大 `28.454 ms`；无 visible stall、slow-frame、JFR data
  loss、OOM。两次 humongous 前因均为 vanilla chunk/light/render。

该轮世界进入较晚，足以验证最终 G10 marker/fail-closed/内存门，但不足以替代前述 G7/G8 世界
负载证据。Provider `applyFailures=0`，宿主退避抑制重试放大；然而已实测的 Provider apply 最大值、
全场景扫描/active-map copy 与 `VulkanGpuSceneUploadPlanner$Builder.build` allocation 仍是
`BLOCKED(PROVIDER_*)`，没有被退避伪装为根因已修。

## 可排障性与 G9 交接

故障可以沿同一漏斗定位：G2 event/debt → G3 owner generation/retirement → G4 ticket/stamp →
G5 snapshot lease → G6 blocker/debt → G7 build/result owner → G8 transaction revision/apply outcome。
G8 日志能区分 no-op completion、真实 upsert/removal、admission/Provider backpressure、stale、
mismatch、reset 和 open result debt；异常不需要从 shader 或 Provider 内部 handle 反推。

下一门只能是 G9 frame admission/rendered revision。进入 G9 前必须接受一个事实：G8 correctness
基础已闭合，但 Provider 0.3.0 scene apply 性能尚未闭合。G9 不得用 frame queue、HUD 或
  presentation 掩盖该债务；最终 1000+/500 FPS 仍只能由后续 Provider 优化与 G12 动态压力门解除。

G10 累计记录还证明 resource generation 的 texture/material catalog 只在 generation 首次接纳时
上传一次，并未按每个 Section/transaction 重传；本轮 `1,228 textures / 1,290 materials` 对应
一次完整 catalog 发布。当前热点根因是完整 generation 上传叠加 Provider 0.3.0 全场景
validation/upload，而不是 G8 transaction 去重失效。

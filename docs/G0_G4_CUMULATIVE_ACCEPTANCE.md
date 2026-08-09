# G0-G4 累计联合验收

审计日期：2026-08-09  
仓库：`<local-root>\code\MCVulkanRT`  
权威指南：`<local-root>\scratch\mcvulkanrt-mc-26.2-RT-TEST-cfr\doc\MCVulkanRT_MC_26_2_RENDER_AUTHORITY.md`

## 结论与边界

G4 最终运行时代码已在同一条 `G0 -> G1 -> G2 -> G3 -> G4` 链路上完成累计机械门、故障注入、40 秒真实 Minecraft smoke、JFR、NMT 和 live histogram 审计：

```text
PASS     G0-G4 cumulative closed scope
BLOCKED  G5-G12, final RT visual takeover, Provider GPU work and target FPS
```

本结论只覆盖 public API/SPI reference、renderer lifecycle、bounded authority transport、membership generation/ABA/retirement，以及 content/light ticket/dependency revision/ready admission。它不证明 immutable snapshot、资产编译、BLAS/TLAS、scene/frame/presentation 或最终 RT 画面与 FPS。

## 为什么旧设计没有发现 G4 问题

旧 host 测试把输入 FIFO 一次排空，证明了事件分类和最终 revision，却没有模拟 Minecraft 中每帧只有固定 work/time slice、输入仍持续到达且 Section-light commit boundary 与普通内容事件交错的状态。因此旧实现虽然局部语义正确，却可能要求 FIFO 全空才提交 light，并对同一 Section 的每个输入重复推进 fanout/ready admission；真实 32-chunk 世界才会把这种跨帧放大显示为债务不收敛。

当前验收规则要求每个 Gate 的最终候选独立进入真实世界，并累计审计 `G0..G<N>`。G4 smoke 因而同时验证上游 sequence/generation 和下游 G4 债务曲线，而不是只看 host 终态或启动器退出码。

## 完整根因修复

1. Section-light dirty 以每 Section 最新 sequence 合并，并按已提交 boundary 消费有序前缀；不再等待整个内容 FIFO 为空。
2. 一个 bounded maintain 调用形成单写 fanout transaction。事件只登记 geometry、biome、light、shading primitive target，调用末尾按 `geometry -> biome -> light -> shading` 发布；同一 Section/域每批只推进一次，下一批仍产生新单调 revision。
3. 异常路径丢弃未发布 scratch 并永久 fail closed；world transition 清除 FIFO、frontier、ticket、staged light、pending owner、ready queue 与 fanout scratch。
4. 构造期固定 `LongConsumer` 避免每批 iterator/lambda 分配；没有增加每 tick work 或 time budget。
5. G3 stale 诊断分为 sequence、inactive level、entity end、entity section、orphan block entity，并保存首个 stale 的 sequence/type/subject；诊断只保留 primitive/enum，不持有 Minecraft 对象。

## 累计机械门

执行：

```powershell
.\gradlew.bat g4Check --console=plain
```

结果：`BUILD SUCCESSFUL`。同一任务图输出：

```text
G0_HOST_PASS apiVersion=0.5.2 unknown=0 providers=1/compatible:1
G1_HOST_PASS commandsPerSecond=1,005,006
G1_PROVIDER_PASS cleanupComplete=true
G2_HOST_PASS eventsPerSecond=29,370,387 allocatedBytes=0
G3_HOST_PASS eventsPerSecond=19,021,351 allocatedBytes=80 p95BatchWallNanos=155,300
G4_HOST_PASS eventsPerSecond=15,979,648 allocatedBytes=5,952
             p95BatchNanos=313,200 maxBatchNanos=945,600
```

G4 新回归用 64 个同 Section、不同 BlockPos 输入证明批内 geometry/shading 各只发布一次；下一 maintain 批仍发布新 revision。Mixin 隔离回归同时证明 G4 只安装 shared authority 与三个 G4 input hook，拒绝 G2-only 和 production-only hooks。

## 最终 Minecraft Smoke

运行条件：40 秒、`-Xmx5G`、2560x1440、view distance 32、自动进入 reusable managed world。Gate 直接读取日志/JFR/NMT/直方图判定，未用脚本退出码代替证据。

- smoke JAR SHA-256：`194D62D0222F78765C71561E3F3700AE3BA4F045640DCD7B271EF0054BC93FCD`
- 日志：`D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\logs\latest.log`
- JFR：`<user-home>\AppData\Local\Temp\mcvulkanrt-smoke-1786243264.jfr`
- JFR SHA-256：`AFBD72A3ED5B9B9491237CAD9A28FAE4BF11063713272FAF33A245C005A3AD05`
- memory/NMT：`<user-home>\AppData\Local\Temp\mcvulkanrt-memory-audit-35292.txt`
- memory/NMT SHA-256：`BEE326A726186BAE3AA763974E95C3580AE9F8E9FCD3EEFB51EBB794C7927C91`
- harness verdict：`smoke_harness_result=PASS`

终态：

```text
G3 stale=0
   staleReasons=sequence:0/inactiveLevel:0/entityEnd:0/entitySection:0/blockEntityWithoutChunk:0
   firstStale=NONE invalid=0 wrongThread=0 capacityRejected=0 reconcileFailures=0
   pending=0/0/0

G4 pendingTotal=0 contentQueue=0 stagedSectionLights=0 frontiers=0 tickets=0
   invalid=0 missingFrontier=0 invalidPacketTicket=0 membershipReleaseFailures=0
```

G4 峰值为 `pendingTotal=55,914`、`contentQueue=10,187`、`stagedSectionLights=45,727`、`frontiers=2,667`、`tickets=111`；债务持续下降并在约 27 秒世界活动后全部清零。

第一轮旧候选曾以 `stale=7` 失败。该候选还没有分项诊断，不能诚实还原七次 stale 的具体原因；成员终态守恒且最终候选未复现。当前分类诊断正是为避免再次出现不可判定总数而加入，最终候选五类均为 0。

## 性能与内存

JFR active 区间：

```text
allocationSamples=6,714 executionSamples=2,135 nativeSamples=783
gcEvents=69 gcPauseMs=462.554 gcLongestPauseMs=18.341
activeSlowFrameCandidates=0 activeVisibleStalls=0
```

MCVulkanRT 未进入 top allocation 或 execution。内存证据为 peak working set `3,464 MiB`、Java heap committed `2,027,520 KiB`、采样 heap used 约 `1.3-1.8 GiB`、NMT committed `2,518,362 KiB`。MCVulkanRT 主要 retained owner 是 `89,400` 个 `RtSectionRecord`（`10,728,000 B`）和 `3,725` 个 `RtChunkRecord`（`417,200 B`）；fanout owner 固定为一个 `144 B` 对象和五个 `16 B` consumer，没有批次泄漏或逐批 iterator/lambda 增长。

最终 smoke 后的本地重建 JAR 因 `mcvulkanrt-build.properties.epochMillis` 不同而整体 hash 不同；逐 entry SHA-256 对比显示两者均为 587 个 entry，唯一内容差异就是该构建时间戳。所有 class、Mixin 配置和运行资源与 smoke JAR 完全一致，因此测试补强和源码缩进整理没有制造未 smoke 的运行时变化。

## 排障顺序

1. G2：accepted/consumed、queue debt、sequence/thread/overflow；
2. G3：首个 stale reason/sequence/type/subject、level epoch、record generation、reconciliation/retirement debt；
3. G4：content FIFO、staged Section-light、frontier、ticket 的当前值和峰值；
4. light ticket 的 expected/staged/committed 与 commit boundary sequence；
5. geometry/biome/light/shading revision 和第一个 dependency-vector mismatch；
6. JFR allocation/execution/GC 与 NMT/live owner cardinality。

这个顺序可以区分 transport、membership ABA、commit ordering、fanout amplification、ready admission 和内存驻留，不需要从后续 shader 或最终画面倒推。

## 停止点

G0-G4 closed scope 已通过；G5-G12 保持 `BLOCKED`。本轮不进入 G5。

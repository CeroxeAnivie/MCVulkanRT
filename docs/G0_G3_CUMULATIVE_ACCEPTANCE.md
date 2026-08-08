# G0-G3 累计联合验收

审计日期：2026-08-08  
仓库：`<local-root>\code\MCVulkanRT`  
权威指南：`<local-root>\scratch\mcvulkanrt-mc-26.2-RT-TEST-cfr\doc\MCVulkanRT_MC_26_2_RENDER_AUTHORITY.md`

## 结论

当前最终候选上的 G0、G1、G2、G3 已完成同一条联合链路的机械测试、故障注入和真实 Minecraft 40 秒 smoke 复验：

```text
PASS     G0-G3 cumulative closed scope
BLOCKED  G4-G12 and final RT visual takeover/performance
```

`PASS` 只覆盖 G0-G3 的 public API/SPI reference、renderer lifecycle、bounded raw event transport、membership generation/ABA/retirement/capacity 和诊断契约；不外推内容/light、snapshot、asset、BLAS/TLAS、scene/frame、presentation 或最终 FPS。

## 最终候选

- JAR：`build\libs\MCVulkanRT-0.1.0.jar`
- SHA-256：`0d63230ee3adbf605abe55d16eb2ed95eb2b62466826f8e99e8739716ef19597`
- deployed JAR 与构建 JAR hash 一致。
- runtime identity：`version=0.1.0, revision=c25b7dd8a9e2, rendererApiVersion=0.5.2`。

## G0-G3 拓扑与隔离

```text
G0 public API/SPI reference audit
  -> G1 renderer lifecycle / single-writer owner
  -> G2 bounded MPMC raw authority events / single client-thread drain
  -> G3 final-state membership registry
       Chunk / Section / Entity / BlockEntity
       levelEpoch + generation + ACTIVE/RETIRING/TOMBSTONE
       exact retirement acknowledgement + ABA rejection
```

G3 profile 只创建 registry 及其真实上游输入，不创建 G4+ owner：content dependency、snapshot、asset、frame、actor、transient、scene、presentation 等均未安装。Mixin 入口与 `ClientModInitializer` 共用 fail-closed stage gate；G3 额外允许的唯一 G2 hook 是 level lifecycle input，因此真实世界能产生 `LEVEL_CHANGED`，但不会泄漏其它 G2 downstream owner。

## 机械验证

```text
gradlew.bat test g3Check remapJar --no-daemon
BUILD SUCCESSFUL
python -m unittest tools.test_run_mc_smoke
65 tests OK
```

G3 host gate（完整保留离群值）：

```text
events=2000000, eventsPerSecond=9271307, allocatedBytes=80
chunkBurst max/second/P95 batch wall = 13.7063/1.1844/0.5294 ms
chunkBurst max/second/P95 reconcile = 13.6976/0.5793/0.7500 ms
retirement max/P95 = 0.7208/0.6149 ms, allocatedBytes=0
```

G3 的 `RETIRING -> ACTIVE`、retirement release、tombstone/ABA、world epoch 回退均由确定性 self-test 覆盖。`RtAuthorityGenerationClock` 溢出 fail-closed；reporter 在无故障终态规范化为 `firstFailure=NONE`，parser 不接受 `null` 作为无故障证据。

## 真实 Minecraft smoke

G3 独立使用当前最终候选、`--gate-stage g3`、`--timeout 40`、`--max-heap 5G`、自动进入 managed world、runtime audit 和 memory audit。未使用 host/Fake Provider/合成事件替代真实烟测，未修改启动/终止生命周期。

日志：`D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\logs\latest.log`  
JFR：`<user-home>\AppData\Local\Temp\mcvulkanrt-smoke-1786230127.jfr`  
Memory/NMT：`<user-home>\AppData\Local\Temp\mcvulkanrt-memory-audit-34692.txt`

关键终态（最后一个 G3 registry `debt-cleared`/periodic PASS）：

```text
levelEpoch=2, levelActive=true, membershipEvents=7165
chunks=3269/3269, sections=78456/78456
entities=9/9, blockEntities=587/587
pending=0/0/0, retiring=0, tombstones=0, reclamation debt=0
stale=0, invalid=0, wrongThread=0, capacityRejected=0, reconcileFailures=0
firstFailure=NONE
```

自动世界入口为 `CodexSmoke joined the game`。G0 reference、G2 authority、G3 registry 和 G3 `REGISTRY_ONLY` isolation marker 均出现；G3 isolation marker 恰好一次；没有 G4+ owner marker、crash、OOM 或 mixin failure marker。

真实动态负载的 G3 registry latency 为 `max=14.4730 ms`、`secondMax=0.9359 ms`、`P95=0.7500 ms`。这些离群值必须保留，不能用 P95 宣称没有长尾；它们没有造成未收敛 debt 或 JFR 可见 stall。

### smoke 返回码语义

smoke harness 在证据窗口结束后会终止它自己启动的 Minecraft JVM。Windows 子进程因此可能报告 `process_return_code=1`；这是客户端终止返回码，不是 Gate verdict。工具现在同时输出 `smoke_harness_result=PASS`，由 marker、日志 failure reasons、JFR/NMT/memory evidence 直接判定 Gate。本次新候选实际输出 harness 返回码 `0`；回归测试也证明：所有证据满足时，即使子进程返回 1，`watch_process` 仍返回 0；没有放宽早退、crash 或缺失证据路径。

## JFR、GC 与内存

G3 JFR 使用显式 active boundary `--active-start 2026-08-08T23:02:40Z`，因为 G3 不产生 G10/G12 takeover marker：

```text
recordingStart=2026-08-08T23:02:13.342495500Z, recordingEnd=2026-08-08T23:02:49.083260800Z, duration≈35.74s
active allocationSamples=2645, executionSamples=1387, nativeSamples=321
active gcEvents=31, gcPauseMs=366.894, gcLongestPauseMs=29.021
activeSlowFrameCandidates=0, activeVisibleStalls=0
```

GC 明细：active G1 Evacuation Pause 29 次/332.892 ms/max 28.313 ms；G1 Humongous Allocation 2 次/34.002 ms/max 29.021 ms。JFR allocation/execution top 未出现 MCVulkanRT 热点。

内存证据：`peak working set=3337 MiB`（sample working set max 3335 MiB）、`peak private=4865 MiB`、`Java heap committed=1970176 KiB`（max observed used=1677418 KiB）、`Java heap max/reserved=5 GiB`、`NMT reserved=7170589 KB`、`NMT committed=2466125 KB`、`MCVulkanRT retained=10011328 bytes≈9.55 MiB`。

主要 retained 类型为 `RtSectionRecord`（79,704 / 9,564,480 bytes）、`RtChunkRecord`（3,321 / 371,952 bytes）和 `RtBlockEntityRecord`（598 / 47,840 bytes）。这是 G3 registry 的有界驻留成本，不是逐帧分配泄漏；后续 Gate 必须继续把它与 loaded membership、mesh residency 和 GPU/NMT 成本分开归因。

## 根因修复记录

1. G3 原先排除 `G2AuthorityLevelExtractorMixin`，真实世界进入后没有 `LEVEL_CHANGED`；现在只允许该 lifecycle input hook，仍拒绝其它 G2-only downstream mixin。
2. `RETIRING -> ACTIVE` 的四类路径曾跳过 retirement release；现在统一走 generation-safe release/acknowledgement，旧 token 不能删除新 generation。
3. reporter 无故障时从 `firstFailure=null` 规范化为 `firstFailure=NONE`，避免日志和 parser 契约分叉。
4. smoke 输出明确区分客户端终止返回码与 harness verdict；没有通过改退出码制造 PASS。

## 残余边界与停止点

- G4-G12 仍为 `BLOCKED`；禁止把 G0-G3 证据外推为 RT 接管画面、world TLAS、presentation 或最终 FPS。
- 未发生的动态语义不伪造为已验证；下一 Gate 必须在同一最终候选上重新累计 G0..G<N>。
- 最大值、第二大值、P95、working set、private/NMT、retained heap 均保留。
- 本轮完成后停止，不开始 G4 或恢复 G12。

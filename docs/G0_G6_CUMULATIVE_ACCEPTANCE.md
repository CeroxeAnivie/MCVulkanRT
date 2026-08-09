# G0-G6 累计联合验收

审计日期：2026-08-09
仓库：`<local-root>\code\MCVulkanRT`
阶段：G6 完成后停止，禁止进入 G7

## 验收原则

每个阶段都在自己的 runtime profile 中运行，并在推进前重新验证完整 `G0..G<N>` 前缀。
本报告使用同一最终候选、同一 `-Xmx5G` 真实 Minecraft smoke 和同一日志/JFR/NMT/class
histogram 证据。smoke Python 仅启动进程、自动进世界和采集证据；退出码不能替代 Gate
判定。G6 的 `scope=PASS` 与 `replacementReady=false` 同时成立，后者是 35 个真实输入
blocker 的诚实结果。

## 阶段闭环

| Gate | 累计 owner | 终态证据 |
|---|---|---|
| G0 | 发布 API/SPI reference audit | API `0.5.2`、probe passed、unknown `0`、公开 Provider identity 闭合 |
| G1 | renderer lifecycle/single writer | renderer READY、queue/in-flight/lease/worker/cleanup 因果链闭合 |
| G2 | bounded MC authority events | accepted/consumed 守恒、overflow/sequence/thread/external failure `0` |
| G3 | stable membership/generation/ABA | 3725 chunks、89400 sections、14 entities、763 BEs；retiring/tombstone/reclamation debt `0` |
| G4 | content/light/dependency fanout | content/light/frontier/ticket 终态 `0`；stamps `64/64` |
| G5 | immutable snapshot/lease | captures/releases `64/64`、active lease `0`、failure/backpressure/stale `0` |
| G6 | semantic expressibility | 68 features、33 supported、35 input-blocked、unknown/missing/duplicate `0` |

G6 细目和 blocker/debt 清单见 [G6_SEMANTIC_EXPRESSIBILITY_GATE.md](G6_SEMANTIC_EXPRESSIBILITY_GATE.md)。

## 机械性能门

```text
G1  800,890 commands/s
G2  28,934,850 events/s, allocation=0
G3  16,205,052 events/s, hot allocation=80 B
G4  15,267,059 events/s, hot allocation=5,952 B
G5  14,542 captures/s, 2,016 B/capture
G6  168,698 evaluations/s, 5,320 B/evaluation
    140,967,176 lookups/s, lookup allocation=6,544 B
```

这些指标是 owner 级机械门，不是最终 GPU/FPS 门；Provider scene apply、BLAS/TLAS、
presentation 和 RT replacement 仍不在 G0-G6 scope 内。

## 最终 40 秒 smoke

配置：2560x1440、render distance 32、`-Xmx5G`、自动进入专用世界。候选：

```text
MCVulkanRT-0.1.0.jar
SHA-256 253E68B6B72898103783F83D40E0C2F0EFCAE3A8E69D39EDC50DDA5158793D18
```

终态：

```text
G2 accepted=consumed, debt/failure=0
G3 pending/retiring/tombstone/reclamation=0
G4 pending/content/light/frontier/ticket=0, stamps=64/64
G5 attempts/captured/released=64/64/64, active lease=0
G6 scope=PASS, replacementReady=false, downstreamOwnersInstalled=false
```

文档后的 source-only 复验在临时关闭 GraalVM JVMCI compiler 后通过；该临时选项未写入仓库，
也未重跑 Minecraft smoke。复验 G6 仍为 `68/33/35`、`unknown/missing/duplicate=0`、
debt `55/148`、fingerprint `f812024a4f2074fd`。此前一次完整 wrapper 尝试的 crash 根因是
Oracle GraalVM `jvmcicompiler.dll` 编译 Gradle 自身 `BTreePersistentIndexedCache` 时的
native access violation，已由外部 JDK crash report 证实，不属于项目代码或 Vulkan provider。

JFR：`<user-home>\AppData\Local\Temp\mcvulkanrt-smoke-1786254884.jfr`，
SHA-256 `D7D4357FFCA677D806D9D7002F102D1124B8546923605DD1D463D723B5D42F9D`；活动期 GC
49 次、总暂停 `526.834 ms`、最长 `34.489 ms`，JFR data loss、slow-frame candidate、
visible stall 均为 `0`。`RtContentReadiness.dependenciesReady` 占活动执行样本约 `0.66%`，
记录为 G4 readiness 冷路径可见样本，不冒充主热点。

NMT：`<user-home>\AppData\Local\Temp\mcvulkanrt-memory-audit-37172.txt`，
SHA-256 `CAF5212A849AD6F35A5993295ED17C85B3AE88F25EF6BDA36D11729245BBDE46`。

## 内存审计

```text
G5 baseline peak WS 3708 MiB; G6 first 3681 MiB; G6 final 4782 MiB
G5 MCV named 18473624 B; G6 first/final 18486104 B
G5 live heap 1233262576 B; G6 first 1231623088 B; G6 final 1230455544 B
```

G6 final 的高 working set 与 heap/NMT commit 必须保留在记录中；两次 G6 live heap 没有增长，
命名对象只增加 `12,480 B`。因此当前证据不支持 retained growth，但也不授权把 JVM commit
波动抹掉；后续 Gate 必须继续做同口径趋势审计。

## 最终判定

G0-G6 在其声明的联合 scope 内是可复核的坚实前缀：所有已安装 owner 的债务、失败和
清理证据闭合，G6 分类无 unknown/missing/duplicate，且所有尚未拥有的语义和未测 Provider
性能以结构化 blocker/debt 保留。它不是 RT 接管画面验收，也不是最终性能 PASS。当前工作
在 G6 停止，不进入 G7。

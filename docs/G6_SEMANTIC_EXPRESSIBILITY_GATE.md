# G6 语义可表达性门

审计日期：2026-08-09
审计仓库：`<local-root>\code\MCVulkanRT`
权威指南：`<local-root>\scratch\mcvulkanrt-mc-26.2-RT-TEST-cfr\doc\MCVulkanRT_MC_26_2_RENDER_AUTHORITY.md`

## 结论与边界

G6 在“封闭 inventory、公开 API 能力、G5 输入归属、阻塞原因和性能债务均可审计”的
scope 内通过。当前发布基线是 Maven Central `RTRendererAPI 0.5.2`，不是历史文档中的
0.3.0；当前封闭 inventory 为 68 个 feature：33 项 `SUPPORTED`、35 项结构化
`BLOCKED(INPUT_*)`，`UNKNOWN=0`、`missing=0`、`duplicate=0`，API/owner blocker 均为 0。

这不等于 68 个 feature 已经进入 GPU scene，更不等于 RT replacement ready。G6 只对
G5 immutable snapshot 做一次冷路径语义分类，不生成 texture/material/mesh/instance/light，
不安装 G7+ owner，不调用 SceneTransaction，不访问 Provider 私有实现、shader 或
presentation。由于 35 个输入尚未由 G5 拥有，`replacementReady=false` 是正确且必须保留的
结果；后续阶段不得绕过这些 blocker。

## 根因与架构

“公开 API 能否表达语义”和“当前 Minecraft 输入链是否已经拥有语义”是两个独立事实。
G6 使用两套矩阵，并在分类时按 API 基线、API correctness capability、G5 snapshot input
的顺序 fail-closed：

```text
G0 public API/SPI capability matrix (0.5.2)
                 +
G5 immutable snapshot capability matrix
                 |
                 v
closed RtSemanticFeature inventory (68 fields)
                 |
                 v
SUPPORTED(exact generic mapping, granularity, cost, debt)
or BLOCKED(reason, retained exact mapping and expected cost)
```

`RtSemanticFeature`、capability matrix 和 debt model 使用 enum ordinal 定长表及 `long`
bitmask；没有 Map/字符串驱动的热路径查询。G6 profile 只复用 G0-G5 owner 链，新增一次
semantic report；Mixin 集与 G5 相同，`downstreamOwnersInstalled=false`。日志中的
`G11 resource reload audit` 是 G4/G5 所需的资源 generation owner 的历史 marker，不表示
G11 frame、actor 或 transient owner 在 G6 被安装。

## 分类结果

最终 smoke 的单一分类行：

```text
apiVersion=0.5.2 apiProbe=PASSED
features=68 classified=68 supported=33 blocked=35
blockedByApi=0 blockedByInput=35 blockedByOwner=0
unknown=0 missing=0 duplicate=0
debtFeatures=55 debtOccurrences=148
fingerprint=f812024a4f2074fd
```

35 个真实 blocker 按输入 owner 分项为：

```text
INPUT_ANIMATION_CLOCK       2
INPUT_ENTITY_RENDER_STATE   4
INPUT_BLOCK_ENTITY_RENDER_STATE 3
INPUT_TRANSIENT_RENDER_STATE 12
INPUT_FRAME_ENVIRONMENT     14
```

这些 feature 仍保留精确的通用 mapping 和 cost class；阻塞原因是输入 owner 尚未提供，
不是把公开 API 错报为不通用。`requireSupported()` 对 BLOCKED/UNKNOWN 抛出带 feature 和
reason 的结构化异常，后续 compiler 不能越门。

## 性能与内存

正确性 verdict 与 performance debt 正交。55 个 feature 共保留 148 个债务 occurrence，
包括 Provider scene apply/acceleration update/mesh update 未测量、整代纹理上传、sprite
indirection 缺失、CPU deform/BLAS、transform/TLAS 和 generic instance payload 缺失。
packed-light 窄路径没有被错误地继承 mesh/BLAS/TLAS 债务；这不代表 Provider apply 成本已
通过性能门。

最终机械门（同一源码树）：

```text
G1  800,890 commands/s
G2  28,934,850 events/s, allocation=0
G3  16,205,052 events/s, hot allocation=80 B
G4  15,267,059 events/s, hot allocation=5,952 B
G5  14,542 captures/s, 2,016 B/capture
G6  168,698 evaluations/s, 5,320 B/evaluation
    140,967,176 lookups/s, lookup allocation=6,544 B
```

这些数字只证明各 owner 的机械开销有界，不证明 G7 资产、Provider GPU、BLAS/TLAS 或
最终 FPS。G6 分类是启动/审计冷路径，缓存后为 ordinal lookup，不在渲染帧热循环中重建。

内存审计保留三个可比样本，不能只报告较低的一个：

```text
G5 baseline:  peak WS=3708 MiB, heap committed=2269184 KiB,
              NMT committed=2764371 KiB, live heap=1233262576 B,
              MCVulkanRT named=18473624 B, semantic=3080 B
G6 first:     peak WS=3681 MiB, heap committed=2273280 KiB,
              NMT committed=2757091 KiB, live heap=1231623088 B,
              MCVulkanRT named=18486104 B, semantic=15408 B
G6 final:     peak WS=4782 MiB, heap committed=3354624 KiB,
              NMT committed=3871141 KiB, live heap=1230455544 B,
              MCVulkanRT named=18486104 B, semantic=15408 B
```

G6 相对 G5 的命名对象增量为 `12,480 B`，可由 semantic 静态表解释；两次 G6 live heap
均未增长。最终样本的 `4,782 MiB` working set 与 heap/NMT committed 上升是 JVM 自适应
commit 波动，不能被写成“无内存风险”；后续阶段仍须以同口径候选趋势、live histogram、
NMT 和 JFR 联合复核。

## 故障、边界与可排障性

机械测试覆盖：

- 0.5.2 public API probe、build metadata 绑定、版本漂移/linkage/contract failure 全字段
  fail-closed；
- 逐项移除 correctness capability 必须产生对应 API blocker；逐项移除/补齐 snapshot
  capability 必须只改变对应 input blocker；
- missing、duplicate、UNKNOWN、可写数组 alias、fingerprint 不稳定、BLOCKED 越门和错误
  debt 归因均有故障测试；
- `NONE` 不作为 blocker 行输出，避免 SUPPORTED 行污染 blocker aggregate；smoke parser
  没有因此放宽，只接受结构化 input blocker 且总数守恒。

排障顺序固定为：候选 hash/API probe → capability/input mask → fingerprint → feature
verdict/blocker → mapping/granularity/cost/debt → 上游 owner 的 revision/lease/retirement
证据。JFR 只用于归因，不反向修改 Gate 判定。

## G0-G6 联合验收

最终候选部署 JAR：

```text
D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\mods\MCVulkanRT-0.1.0.jar
SHA-256 253E68B6B72898103783F83D40E0C2F0EFCAE3A8E69D39EDC50DDA5158793D18
```

已完成一轮独立 40 秒真实 Minecraft smoke：2560x1440、render distance 32、`-Xmx5G`、
自动进入专用世界；smoke 工具只负责启动和证据采集，Gate 直接读取候选身份、latest.log、
JFR、NMT 和 class histogram，不以脚本退出码替代运行时证据。

终态链路证据：

```text
G2 accepted=consumed, debt/failure=0
G3 chunks=3725, sections=89400, entities=14, blockEntities=763
   pending/retiring/tombstone/reclamation debt=0
G4 pending/content/light/frontier/ticket=0
   stamps captured/validated=64/64
G5 attempts/captured/released=64/64/64
   active lease=0, failure/backpressure/stale=0
   P95=5 ms, max=7.4085 ms, second-max=6.4402 ms
G6 scope=PASS, replacementReady=false, downstreamOwnersInstalled=false
```

文档写入后的 source-only 机械复验在临时 `JAVA_TOOL_OPTIONS=-XX:-UseJVMCICompiler` 下再次
通过；这只是规避本机 GraalVM 编译器崩溃的验证环境选项，不进入项目配置，也没有产生新的
Minecraft smoke 候选。该轮输出为 G1 `1,211,795 commands/s`、G2 `21,399,025 events/s`、
G3 `19,507,969 events/s`、G4 `15,733,116 events/s`、G5 `11,624 captures/s`，G6
`188,975 evaluations/s`、`146,701,777 lookups/s`，G6 计数与 fingerprint 与 smoke 候选完全
一致。

第一次尝试完整 `g6Check` 时，Oracle GraalVM 25.0.3 的 `jvmcicompiler.dll` 在编译
Gradle 自身的 `BTreePersistentIndexedCache$IndexBlock::find` 时发生
`EXCEPTION_ACCESS_VIOLATION`（`hs_err_pid29076.log`）。crash 当前线程是
`JVMCI-native CompilerThread0`，没有项目类、Provider 或 Vulkan 栈；关闭 JVMCI compiler
后的独立重试成功。该事件是外部 JDK 验证环境故障，不能被计入 G0-G6 运行时故障，也不能
被抹掉成“Gradle 通过”。

JFR：`<user-home>\AppData\Local\Temp\mcvulkanrt-smoke-1786254884.jfr`，
SHA-256 `D7D4357FFCA677D806D9D7002F102D1124B8546923605DD1D463D723B5D42F9D`。活动窗口精确
审计结果：49 次 GC、总暂停 `526.834 ms`、最长 `34.489 ms`、`jfrDataLossBytes=0`、
`activeSlowFrameCandidates=0`、`activeVisibleStalls=0`。执行样本共 3,486 个，
`RtContentReadiness.dependenciesReady` 为 23 个（约 `0.66%`），是 G4 readiness 冷启动漏斗
中的可见样本而非主热点。活动 allocation top/class/site 没有 MCVulkanRT 类；调用栈中保留
了 MC light packet 经 G4 wrapper 的样本，以及 Provider pipeline-cache 启动样本，不能把
“不在 top”夸大为“完全没有宿主调用”。

NMT：`<user-home>\AppData\Local\Temp\mcvulkanrt-memory-audit-37172.txt`，
SHA-256 `CAF5212A849AD6F35A5993295ED17C85B3AE88F25EF6BDA36D11729245BBDE46`。

## Gate 状态与停止点

G0-G6 的 owner、生命周期、authority debt、generation/ABA、dependency/light、immutable
snapshot、semantic classification、故障归因和内存/JFR 证据在同一最终候选上闭环；这只表示
当前 G0-G6 前缀在已声明 scope 内通过，不能外推为“所有 Minecraft 内容已 RT 接管”或最终
性能通过。G6 完成后停在 G6，不进入 G7；35 个 input blocker、148 个性能债务以及
G7+ GPU/Provider/presentation 缺失能力必须由后续阶段重新累计验证。

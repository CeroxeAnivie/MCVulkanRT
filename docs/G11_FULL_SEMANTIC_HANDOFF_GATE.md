# G11 Full Semantic Domains / Cross-Owner Handoff Gate

审计日期：2026-07-28
审计仓库：`<local-root>\code\MCVulkanRT`
Provider：Maven Central `top.ceroxe.rt:rt-renderer:0.3.1`

## 结论与边界

G11 在“Minecraft 全语义输入捕获、跨 owner 身份/代次、原子资源 reload、持久/actor/
transient/environment 交接、有限内存 residency、失败可定位性”范围内为 `PASS`。G0-G11 的
authority、revision、ownership、resource debt 和 fail-closed 链已联合复验；没有把 vanilla/
OpenGL 当成功路径，也没有把 G12 的真实 world-TLAS dispatch、最终视觉 replacement 或
1000+/500 FPS 门伪装成 G11 已通过。

G6 仍诚实保留未映射到最终 GPU scene 的 input/performance blocker；RTRenderer 0.3.1 的 TLAS
instance materialization 与 upload planner 分配也仍是 G12/Provider blocker。G11 的 `PASS` 表示
交接层不会丢、混代、无界驻留或静默 fallback，不表示 G12 已经完成。

## 全语义与 owner 链

- frame environment：camera basis/FOV、lightmap、sky/weather、medium 以同一 level epoch 和
  environment revision 原子发布；camera medium 与 surface/depth/volume 保持分离。
- actor：tracking membership 不由 visible list 创建或删除；entity/BE record generation、tick/
  visible pose、模型/材质冻结、offscreen policy 和 static/dynamic handoff 独立记账。
- transient：breaking、fire、leash、shadow、moving block、particle、weather、world border、
  outline、name tag、debug gizmo 使用有界预分配 payload owner；每类声明 lifetime、depth、
  occlusion、ray participation 和 overflow 门。
- reload：prepare/seal/activate/abort 分代；失败保留旧 active generation，成功只发布完整闭包。
- G8 只在 environment/actor/transient 的 exact frame identity 满足时接受动态 transaction；G9
  继续在 semantic blocker 下停止制造无效 frame，G10 不把 readiness rejection 当正常消费路径。

## Section mesh residency 完整根因与修复

旧 80 秒候选在 12,336 个 resident Section 下保留约 1.80 GiB direct backing，peak working set
达到 5,775 MiB。完整根因是“loaded Section membership 被错误等同于永久 mesh residency”，
不是 Java heap 泄漏。

修复后：

- membership 与 mesh residency 分离；相机逐出不修改 G3 loaded authority。
- soft/hard count 为 `6,784 / 8,192`，soft/hard direct bytes 为 `960 MiB / 1 GiB`。
- count 和 bytes 在 Provider `apply()` 前按 transaction 净增量原子验证；单结果越 hard limit
  fail-closed，retirement + replacement 按净增量通过。
- direct storage、compiler identity 只有在 Provider 精确接受 removal 后释放；回近时从当前
  authority/revision 重建，旧 generation completion 无法复活。
- 最多 256 个 eviction 并发，每次 maintenance 公平轮询 64 个 retirement；distance hysteresis
  防止边界抖动。
- vacancy 分为 `generalVacancyPermits` 与 `heldVacancyPermits`。普通 ready Section 不能抢走
  camera distance swap 已保留的 vacancy；只有全部 held candidate stale 时，孤立 held permit
  才能转回 general。

最新 smoke 的峰值为 6,364 meshes / 1,008,011,088 bytes，低于两个 hard limit；1,844 个 eviction
request、1,842 个完成，1,824 个 distance swap 中 1,822 个已接纳，截止采样仅 2 个 pending/
held debt，gate failure 为零。持续 traversal 截止时的有界 debt 只表示仍在工作，不冒充静止
zero-debt，也不冒充泄漏。

## Transient `INVALID_AMOUNT` 完整根因

旧 smoke 在 frame 4,695 报 `INVALID_AMOUNT`，当时 `observedKindMask=0x240`，粗粒度诊断无法区分
particle 与 block outline。对 exact Minecraft 26.2 CFR 的最终提交链审计确认：

- `SingleQuadParticle.extract` 把 `getQuadSize(partialTick)` 原样送入
  `QuadParticleRenderState.add`。
- 多类 fade-in particle 的 clamp 在首采样可合法产生 `scale == 0`。
- firework overlay 的 sine 曲线在首插值区间可合法产生负 scale。
- vanilla final quad stream 不要求 scale 为正；零值产生退化 quad，负值保持其最终顶点绕序/
  动画语义。

G11 原校验错误增加了 vanilla 不存在的 `scale > 0` 前置条件。现只拒绝非 finite scale，并以
Oracle/self-test 固定验证零值和负值原样保存。first-failure 现以单个 atomic long 同时发布稳定
`code/site`，日志和 JFR 可直接定位 `PARTICLE_QUAD`、`BLOCK_OUTLINE` 等生产边界，不再从 bitmask
猜测。正常 frame 热路径仍为零分配。

## 机械、Oracle、故障和性能证据

修复后执行：

```text
rtTransientFrameOwnerSelfTest          PASS
rtSceneTransactionSelfTest             PASS
Python smoke harness                   51 / 51 PASS
check                                  PASS
remapJar                               PASS
rtAssetCompilerPerformanceSelfTest     PASS, 838 builds/s, P95 2.097152 ms
rtRendererProviderLifecycleSelfTest    PASS, cleanupComplete=true
```

对抗覆盖包括：错误线程优先于 payload 校验、reentrant/half-frame abort、environment camera exact
causality、overflow、counter saturation、reload failure、generation stale completion、residency
hard/net-delta、EMPTY + retirement、Provider acceptance 前 ownership 不下降、reset/close/debt
守恒、普通 ready 不能消费 held vacancy，以及零/负 vanilla particle scale Oracle。

## 80 秒 Minecraft / JFR / NMT

配置：2560×1440、render distance 32、`-Xmx5G`、动态视角、方块 mutation、1536-block
traversal、JFR、NMT、RSS 审计。smoke 返回成功。

- deployed JAR：45,796,433 bytes，SHA-256
  `446063DA954255376542ED93096D0AD7D8783B51B91EFC822CF0A90488438AD5`。
- JFR：`<user-home>\AppData\Local\Temp\mcvulkanrt-smoke-1785248424.jfr`，SHA-256
  `F82BDDBFB2C82BCA73FABA16BD48CDD91807B7CD44E7E44D0905618CBE564453`。
- memory audit：`<user-home>\AppData\Local\Temp\mcvulkanrt-memory-audit-23820.txt`，
  SHA-256 `868688F8CFDA5C2B95964C6B2C4380CE1701139C79390AA5EC7C690426A5D8A0`。
- peak working set `4,452 MiB`；heap committed 最大 `2,334,720 KiB`，used 最大
  `2,138,970 KiB`；NMT committed `3,602,484 KiB`，`Other` 当前/峰值
  `805,844 / 996,386 KiB`，与有界 direct residency 交叉吻合。
- active GC 83 次，总暂停 `646.325 ms`、最长 `29.876 ms`；0 slow-frame candidate、0 visible
  stall、0 JFR data loss、0 OOM。
- G11 environment 9,404/9,404 发布，actor 9,411/9,411 发布；invalid/wrong-thread/reentrant/
  abort/failure 全零。该轮 transient 没有自然出现可见 payload，因此只证明 owner/frame 稳定性；
  payload correctness 由旧实机 hook 证据与修复后的确定性 vanilla-domain Oracle 共同承担，未冒充
  新实机 feature coverage。
- MCVulkanRT 不在 active allocation/execution top。top allocation 仍是 Provider TLAS instance、
  transfer plan 和 upload planner；这是 G12 必须解决/验证的已知 blocker。

## 排障顺序与 G12 入口

出现黑帧、错物体、闪烁或内存上升时按以下顺序定位：

```text
G2 event/sequence
 -> G3 membership + record generation
 -> G4 ticket/revision/dependency stamp
 -> G5 immutable lease
 -> G6 feature blocker/cost debt
 -> G7 result + direct residency + permit provenance
 -> G8 transaction/revision/apply execution+queue+observation
 -> G11 environment/actor/transient code+site/handoff
 -> G9 requested/scheduled/rendered
 -> G10 import/completion/surface/close
```

每层都有独立 identity、debt、failure 和 bounded evidence。G12 从这些已验证 owner 直接接入最终
GPU semantics、MC-like heavy workload、fault injection 与 replacement cutover，不回退到重建交接层。

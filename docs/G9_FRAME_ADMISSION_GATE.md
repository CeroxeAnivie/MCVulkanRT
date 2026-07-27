# G9 Frame Admission / Rendered Revision Gate

## 结论与边界

G9 的 host scope 为 `PASS`：真实 Minecraft 相机/环境与 G8 accepted scene revision 已进入
Provider 公共 `trySubmit`；completed GPU lease 只在 frame sequence、minimum revision、scheduled
revision 与 rendered revision 全部匹配后计数，并由 G9 exact owner 关闭。

这不是 RT 画面接管，也不是全链性能 PASS。G9 不导入、不等待 consumer GPU work、不 present
lease，HUD 继续显示 `RT FPS: N/A`。Provider 0.3.0 的 scene apply/upload 放大仍为明确
`BLOCKED`；G10 presentation、G11 全语义和 G12 1000+/500 FPS release gate 尚未完成。

## 所有权与因果链

```text
G8 acceptedSceneRevision
  -> immutable RenderFrameRequest(sequence, minimumSceneRevision)
  -> Provider single-writer trySubmit
  -> FrameSubmitted(sequence, scheduledSceneRevision)
  -> bounded primitive admission ledger
  -> Provider single-writer pollLatestFrame
  -> GpuFrameLease descriptor(sequence, renderedSceneRevision, resourceId)
  -> exact match + retire-through + close
```

- `RtFrameRuntime` 是 Minecraft extraction 与 G9 owner 的唯一发布点。
- `RtFrameCoordinator` 独占 prepared request、submit/poll ticket、revision ledger 和 lease close。
- `RtFrameGateway` 只通过 RTRendererAPI 0.3.0 公共 API 进入 G1 single-writer lane；host 不读取
  Provider 内部 fence、timeline、TLAS 或 image handle。
- Provider deferred 保留原 immutable request 与 sequence 重试；只有真实 submitted 才递增 sequence。
- scheduled 不等于 rendered；只有 matching active lease 才能 retire ledger。
- mismatch/stale/unknown lease fail-closed，但 lease 在 `finally` 中仍被 exact close。
- G9 close 先处理 completed poll，再清理 ledger；进程 shutdown 顺序为 G9 → G8/G7 → Provider。
- G9 激活后 takeover HUD 的 single-writer 权从 G8 原子交给 G9；G8 scene tick 的后续发布被
  mechanically ignored，避免 `SCENE ACCEPTED` 与 `FRAME SCHEDULED` 蓝绿闪烁。G9 关闭后才交回。
- 尚未由 G9 acquire 的 scheduled frame/command 在 shutdown 明确计入 `shutdownTransfer`，所有权
  仍在随后关闭的 Provider；不能通过清 ledger 把它伪装成已完成或已 close。

## Minecraft 输入边界

输入来自 Minecraft 26.2 `GameRenderer.extract` 完成点：实际 viewport、camera position/basis/FOV、
fog color/ranges、sky color、sun angle 和 rain brightness。camera basis 使用 vanilla
`forward/up/left`，显式转换为 RTRendererAPI 的 `right = forward × up` 约定。

实机对抗测试发现 vanilla 世界切换时存在一个合法的过渡态：`Camera.update()` 可先标记
initialized，而首个 game tick 尚未把 FOV modifier 从 JVM 初值推进，导致 FOV 为 `0°`。
该值不是可渲染 projection。G9 等待 vanilla 发布有限且位于 `(0, 180)` 的真实 FOV；没有用
默认 FOV 掩盖源数据。failure reporter 同时保留 code、exception type、bounded message 和一次
完整 stack，使同类问题不再只能从 JFR 反推。

## 确定性与性能门

`clean check remapJar` 在同一最终源码上通过。关键结果：

- G1：`1,208,769 commands/s`。
- G2：`25,424,558 events/s`，热分配 `0 B`。
- G3：`14,713,975 events/s`，steady-state 分配 `80 B`。
- G4：`13,072,117 events/s`。
- G5：`8,995 captures/s`。
- G6：`119,529,294 lookups/s`。
- G7：`1,467 builds/s`。
- G8：batch `814,654 results/s`，small transaction `789,407 results/s`；此前发现并消除的
  pending queue O(N²) 重扫没有回归。
- G9：`1,433,320 completed frames/s`，约 `1008 B/frame`（公共 immutable request/camera/environment
  与 completion 对象均计入）；ledger debt、lease debt 和 failure 均为零。

G9 故障测试覆盖 deferred 同 request 重试、admission/ledger backpressure、wrong revision、
superseded completion、poll not-ready、synchronous ticket exception、completed lease close、shutdown
和 sequence exhaustion。G8 另覆盖 result 乱序、duplicate latest-key、identityless EMPTY、validity
exception 与 exact result lease conservation。

## G9 专属 Minecraft / JFR / NMT

最终候选实际运行 80 秒：`-Xmx5G`、2560×1440、render distance 32、动态视角、方块 mutation、
1536-block traversal、JFR 与 NMT。候选 JAR SHA-256：
`1430EAFF281041753D7D70457AD08F63E1945E14F0CA11B4072EEEE0FBB0A177`。

最终活动样本：

- `18,283` scheduled，`18,272` completed leases，`18,272` leases closed，`10` superseded，
  debt `1`、peak `3`；守恒式 `scheduled = completed + superseded + debt` 精确成立。
- last scheduled `sequence/revision=18282/62`；last completed `18281/62`；resource `1`。
- Provider deferred `193`；submission conservation 为 `18477 = 18283 + 193 + 1 in-flight`。
- admission/ledger backpressure 均为 `0`，last failure 为 `NONE`。
- 活动压力截止存在 1 个 frame debt 和 submit/poll in-flight，是 harness 强制停止前的工作快照，
  不冒充 quiescent close；close 的 zero-debt/异常所有权由确定性测试证明。

内存与 JFR：

- peak working set `3,335 MiB`；Java heap committed `2,281,472 KiB`，采样 used
  `1.27–1.81 GiB`；NMT committed `2,752,372 KiB`，无 OOM。
- 活跃期 85 次 GC pause 共 `506.080 ms`，最大 `32.329 ms`；JFR data loss `0`，
  active visible stalls/slow-frame candidates 均为 `0`。
- G9 coordinator/ledger 没有进入 JFR top allocation/execution；live histogram 中 coordinator
  `232 B`、ledger `40 B`，没有 retained-growth 苗头。
- Provider `VulkanGpuSceneUploadPlanner$Chunk` 仍有 63 个 allocation samples，weighted
  `1,324,324,440 B`；G8 apply P95 `250 ms`、最大 `528.108 ms`。这是已有 Provider blocker 的
  再确认，不得归因给 G9，也不得隐藏。
- JFR：`<user-home>\AppData\Local\Temp\mcvulkanrt-smoke-1785166035.jfr`，SHA-256
  `5C810B5F1191BE26BBB4E3C73D12C64C525240F7C3D9C7F7125B10393FDDDF7B`。
- NMT/histogram：`<user-home>\AppData\Local\Temp\mcvulkanrt-memory-audit-17016.txt`，
  SHA-256 `5926DB39888FA0ACFF956F09A9C61BE92D065037A07A4D60C20CF90C3B48BD31`。

生产 full-replacement harness 仍返回 1，因为 G10-G12 takeover/presentation/replacement markers
尚不存在；G9 marker 与上述因果/守恒证据真实存在。该返回值没有被伪装成完整 smoke PASS。

## 排障顺序与 G10 交接

出现黑帧、卡顿或 lease 问题时按同一链条定位：G2 event debt → G3 generation/retirement → G4
ticket/stamp → G5 snapshot lease → G6 semantic blocker → G7 result lease → G8 accepted revision/apply
→ G9 requested/scheduled/rendered revision、ticket latency、lease debt/resource ID。`requests=0` 先查
camera/source；`scheduled=0` 查 submit/deferred；scheduled debt 增长查 poll/Provider；completed 与
closed 不等查 lease owner；revision mismatch 直接 fail-closed，不去 shader 中补救。

G10 只能消费 G9 已验证的 active lease，完成 Vulkan import/wait/layout/queue-family、consumer
completion、present 与 release；在此之前不得显示 `RT PRESENTING` 或真实 RT FPS。

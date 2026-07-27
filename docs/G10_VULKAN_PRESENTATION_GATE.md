# G10 Vulkan Import / Presentation / Lease Retirement Gate

审计日期：2026-07-28
审计仓库：`<local-root>\code\MCVulkanRT`
父基线提交：`98cbb1dd`（G9，已推送）

## 结论与边界

G10 在公开 RTRendererAPI 0.3.0 lease contract、Vulkan import/layout/queue-family、GPU copy/blit、
consumer completion、surface outcome、异常关闭和有界诊断 scope 内为 `PASS`。当前 G6 仍有
45 个诚实的 input blocker，所以最终实机候选正确保持 `BLOCKED / RT FPS: N/A`；G9 不制造
新 frame debt，G10 不接收不合格 lease。该结论不是 G11 全语义 PASS，也不是 G12 replacement
cutover 或 1000+/500 FPS PASS。

## 架构与所有权

```text
G9 validated active GpuFrameLease
 -> one-slot latest-frame mailbox (superseded lease exact close)
 -> public descriptor + Win32 memory/acquire-signal import
 -> EXTERNAL -> graphics queue-family acquire/layout transition
 -> vkCmdCopyImage when format/extent match; otherwise vkCmdBlitImage
 -> graphics -> EXTERNAL ownership return
 -> consumer completion: exported semaphore or bounded CPU fence ring
 -> surface presented/retired accounting
 -> release exactly once, then close exactly once
```

- `RtVulkanLeasePresenter` 只拥有 mailbox、import cache、surface outcome 与统计。
- `RtVulkanPresentationSession` 只拥有 Minecraft Vulkan device/queue、四个有界 frame contexts、
  command buffers/fences/semaphores 与 consumer completion。
- barrier/copy 记录拆入 `RtVulkanCopyRecorder`，session 保持 430 行，未形成新的巨类。
- 同 format/extent 走 copy；只有真实缩放/转换才走 blit。没有 CPU frame readback 路径。
- present 不是 consumer completion；lease 必须等 external signal ownership 已转交，或本地 fence
  完成后，才允许 release/close。

## 守恒与故障门

稳定诊断字段机械验证：

```text
accepted = submitted + queuedRetired + queuedDebt
submitted = releaseExternal + releaseCpu + pendingCpu
closed = releaseExternal + releaseCpu + queuedRetired
submitted = presented + retired + awaitingSurfaceDebt
inFlight <= 4
pendingCpu <= inFlight
readback = false
failure = NONE
```

确定性测试覆盖 semantic fail-closed、invalid/closed lease、mailbox supersession、external/CPU
completion 选择、copy/blit 选择、present-retire、close 与 200,000-lease 压力。异常路径不借用
shader、HUD 或 smoke 脚本补偿坏 ownership。

## 累计机械性能

同一源码执行 `clean check remapJar` 成功：

```text
G2  13.42M events/s, hot allocation 0
G3  15.11M events/s, hot allocation 80 B
G4  12.23M events/s
G5  6,466 captures/s
G6  67 fields / 22 supported / 45 blocked / 0 unknown
G7  1,224 builds/s
G8  737,022 batch results/s
G9  409,815 frames/s
G10 17,884,448 leases/s
```

Python smoke/JFR 契约测试 `51/51 PASS`。G10 smoke contract 与 G12 production contract 已分离：
G10 fail-closed 不要求 final takeover、stable FPS、world-TLAS/replacement 或 Provider device marker；
production 仍默认要求 NVIDIA identity 和完整 cutover telemetry。JFR analyzer 优先使用 accepted
replacement 边界；G10 尚未 cutover 时使用第一条 G10 accounting sample，不再要求人工填时间。

## 80 秒 Minecraft / JFR / NMT

当前 remapped/deployed JAR 完整哈希一致：

```text
SHA-256 7FC40013ED63AD446BDF6BF92810BA4EFB2A8CADCA7448A69D16236A8B2A2F02
size    45,395,126 bytes
```

实机配置：2560×1440、render distance 32、`-Xmx5G`、动态视角、1536-block traversal、方块
mutation、JFR 与 NMT。所有 G2-G10 marker 真实存在；最终 G10 sample 为：accepted/submitted/
presented/inFlight/pendingCpu 全部 `0`，`readinessSkips=16250`，`readback=false`，`failure=NONE`。
G9 为 `scheduled=0 / debt=0 / semanticBlockedSkips=12107`，证明 blocker 不再制造废弃 RT 帧。

首次 harness 返回 1 的唯一剩余工具原因是旧默认仍要求 `device=NVIDIA` 日志，而 fail-closed G10
不会启动产生该 Provider/G12 marker。修复后对同一新候选日志机械复判：missing markers `[]`、
accounting `PASS`、forbidden `PASS`、takeover/NVIDIA requirement 均为 `false`。没有为离线判定修复
重复启动 Minecraft，也没有把该结果冒充 G12 production PASS。

- JFR：`<user-home>\AppData\Local\Temp\mcvulkanrt-smoke-1785172791.jfr`，SHA-256
  `B5AF860DE6E525585ADCB4F6D07415AA76B4D9559A172FCDD48EB41493832847`。
- NMT：`<user-home>\AppData\Local\Temp\mcvulkanrt-memory-audit-3236.txt`，SHA-256
  `6A8F23735A0ED82DD7DBEF1EBCF82B044B31917AE6CF0BD579B6B1AA9EB988DA`。
- peak working set `3,708 MiB`；heap committed `2,547,712 KiB`；NMT committed
  `3,011,502 KiB`；MCVulkanRT 命名对象 `15.243 MiB`。
- active GC 76 次、总停顿 `718.736 ms`、最大 `34.761 ms`；无 JFR data loss、无 active
  slow-frame candidate、无 visible stall、无 OOM。
- G10 presentation 不在 allocation/execution top。主要项目 allocation 是一次完整 resource
  generation 的 Provider upload/validation；`1,228 textures / 1,290 materials` 只上传一次，
  仍保留为 G6/G12 performance debt，未伪装成已消失。

## 排障顺序与 G11 交接

黑屏或闪烁按 `G2 event -> G3 generation -> G4 ticket/stamp -> G5 lease -> G6 blocker -> G7 result
-> G8 accepted revision/apply execution+queue+observation -> G9 requested/scheduled/rendered -> G10
accepted/submitted/completion/surface outcome/close` 排查。每一层都有独立 debt、failure 和 revision；
不需要从最终黑帧猜测上游。

下一门只能是 G11：补齐 entity/BE pose、fluid/AO、transient、frame environment、camera medium
等 45 个 input blocker，并逐 feature 验证 static/dynamic owner handoff。只有 G11 解锁合格 lease 后，
G10 才会进入真实 presented 路径；最终视觉 replacement 与性能 release 仍归 G12。

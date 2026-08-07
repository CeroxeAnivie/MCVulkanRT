# G1 Renderer 生命周期与单写提交门

## 结论与边界

当前重验候选 `d1f19f0dab8c` 在 G1 lifecycle/single-writer scope 内为 `PASS`，并在同一
候选上累计复核 G0 reference/artifact/runtime-isolation scope。G2-G12 均未在本候选上
验收，保持 `BLOCKED/NOT_REVALIDATED`。

本结论证明 Renderer owner、状态机、单写 Provider 调用、受控关闭、失败冻结、有界
backpressure、trace 和资源债务闭合；不证明 Minecraft authority observer、场景语义、
GPU dispatch/presentation、RT replacement 画面或最终 FPS。

## 当前架构与不变量

- `MCVulkanRTClient` 是唯一 Fabric client entrypoint；`g1` profile 只安装
  `RtRendererLifecycle`，所有 Minecraft Mixin 与 G2+ owner 均 fail-closed 禁用。
- 每次 lifecycle 创建唯一非零单调 `rendererEpoch`，状态机为
  `NEW -> STARTING -> READY|FAILED -> CLOSING -> CLOSED`。
- `RtSubmissionLane` 是有界单消费者队列。Provider `open/apply/trySubmit`、health
  observation 和 `close` 只在同一 platform thread 执行。
- admission 使用 O(1) 非阻塞 `offer`。队列满时直接返回稳定
  `COMMAND_QUEUE_FULL`，拒绝路径不创建 command/ticket，不按事件输出热日志。
- `RtProviderSession` 是唯一持有公开 `RayTracingRenderer` 的 owner。主工程不访问
  Provider 私有实现、handle、BLAS/TLAS、fence 或 timeline。
- READY 要求公开 status/health 一致且 `VulkanFrameInterop` 存在；所有入口固定关闭
  CPU frame readback。
- command completion 只在 accounting 与 trace 发布之后完成。terminal/contract failure
  冻结后续 admission，并保留稳定 failure code 与诊断证据。
- `FrameAvailable` 的 lease 在 completion 前归还；close 不允许隐藏 lease/native/recovery
  债务。
- close 先关闭 admission，再串行排空已接纳命令并关闭 Provider，最后等待 submission
  worker 与 termination helper 停止。只有 queue、in-flight、lease、native cleanup、
  recovery 和 worker 债务全部闭合，`closeCompletion` 才能发布
  `cleanupComplete=true`。
- lifecycle owner 在首次 shutdown 未完成时不会被提前清空；JVM shutdown 可对同一 owner
  重试，从而保留完整可诊断拓扑。
- trace 是预分配 primitive ring；写入使用 claim/publish stamp，快照有界重试。回绕、
  并发 snapshot 或不稳定槽只增加明确的 overwritten/dropped 计数，不允许无限自旋。

## G0 + G1 累计证据

- source revision：`d1f19f0dab8c`。
- candidate JAR SHA-256：
  `8C65D84100866CCAB96ADAFB5F1F2A10786DFEE4CE47F32D164D960DCA5737D4`。
- RTRenderer 发布基线：Maven Central `renderer-api/core:0.5.2`。
- 机械门：`gradlew.bat test g1Check remapJar --no-daemon`，结果
  `BUILD SUCCESSFUL`。
- host 压力：100,000 commands，`603,093 commands/s`，高于固定
  `600,000 commands/s` 下限；trace overwritten/dropped 均为 0。
- 发布 Provider：`READY -> CLOSED`；open `8,642,529,500 ns`，close
  `304,055,700 ns`；最终 queue/in-flight/lease/native/recovery debt 均为 0，worker
  stopped，`cleanupComplete=true`。
- 40 秒 Minecraft：固定 `-Xmx5G`，原版 Quick Play 自动进入 integrated-server 世界；
  `CodexSmoke` login/join 可见；G0 reference audit PASS；G1 READY 恰好一次；最终
  `provider=READY`、`failureCode=NONE`、`queue=0/1024`、`inFlight=0`、`lease=0`、
  `nativeCleanup=false`、`recovery=false`、`interop=true`、`worker=true`、trace
  overwritten/dropped 均为 0。
- 隔离：G2+ runtime marker 为 0，G2+ retained type 为 0，fatal/crash marker 为 0。
- JFR：93 次 GC pause，总计 917 ms，中位 10.8 ms，P95 20.1 ms，最大 40.8 ms；
  MCVulkanRT 未进入 top allocation 或 execution。
- 内存：peak working set 3,728 MiB；Java heap committed 2,240,512 KiB；NMT
  committed 2,721,739 KiB；MCVulkanRT 命名对象 183 个、6,176 B；固定 primitive
  lifecycle trace 约 5 MiB。
- 对照：相同 32-chunk G0 cold-start 样本 peak working set 3,505 MiB、NMT committed
  3,081,197 KiB、heap committed 2,621,440 KiB。该次证据把主要内存增长归因到 Minecraft
  world/chunk cold-start；它不等于证明任意时长下绝无泄漏。

最终证据文件：

- JFR：`<user-home>\AppData\Local\Temp\mcvulkanrt-smoke-1786114362.jfr`
- NMT/class histogram：
  `<user-home>\AppData\Local\Temp\mcvulkanrt-memory-audit-27388.txt`
- Minecraft log：
  `D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\logs\latest.log`

## 故障与性能审计

覆盖 null/非法容量、close-before-start、Provider open failure、status/health/interop
契约失败、apply revision mismatch、null result、typed device failure、terminal freeze、队列满、
并发 producer、重复 close、pre/post-close lease/native/recovery debt、Provider close exception、
worker termination 竞态、trace 高频回绕和并发 snapshot。

本轮完整消除的劣化模式：

1. 二次 health observation 后泄漏已打开 Renderer。
2. worker 尚未终止时 `closeCompletion` 提前宣称 cleanup 完成。
3. trace writer 在不稳定槽上无限自旋。
4. `FrameAvailable` completion 与 lease debt 记账次序错误。
5. 满队列拒绝仍分配对象并洪泛 trace/log。
6. shutdown 首次失败后提前丢失 lifecycle owner，导致债务不可重试、不可定位。

## Smoke 启动器边界

本轮 PASS 不使用 smoke Python 进程退出码。启动器在完成 40 秒运行与 JFR/NMT/直方图
采集后触发自身 `world_username` 参数传递缺陷，因此其最终退出码不是 Gate verdict。
上述结论来自对候选身份、完整 Minecraft log、JFR、NMT 和 class histogram 的直接审计。
启动器只负责启动和采集；不得通过修改启动器断言或退出码来制造 Gate PASS。

## 固定 Gate 报告

- scope：G0 reference/artifact/runtime isolation + G1 lifecycle/single writer。
- source revision：`d1f19f0dab8c`。
- tests：完整 Gradle test、`g1Check`、`remapJar`、host concurrency/failure/property tests、
  发布 Provider lifecycle、40 秒 Minecraft/JFR/NMT/直方图直接审计。
- resource debt：最终 queue/in-flight/lease/native/recovery 为 0，worker stopped，
  cleanup complete。
- known gaps：G2-G12 未在本候选验收；无 authority event、scene、GPU frame、presentation、
  replacement 或最终 FPS 结论。
- verdict：`PASS (G0+G1 stated scope)`；`BLOCKED (G2-G12)`。

下一步只能是 G2 bounded Minecraft authority observers，并必须在 G2 最终候选上重新累计
验证 G0+G1+G2，不能复用本报告替代下一 Gate 的 smoke 与性能证据。

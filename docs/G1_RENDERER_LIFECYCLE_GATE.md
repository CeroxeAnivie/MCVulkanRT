# G1 Renderer 生命周期与单写提交门

## 结论

`G1 - Renderer 生命周期与单写提交门` 在严格限定的 lifecycle scope 内为
`PASS`。G0 引用、发布制品和能力边界已在本次 G1 收口时重新核对，未发生漂移。

本结论只证明 Renderer 的宿主所有权、启动、单写提交、失败冻结、受控关闭和有界
诊断基础可靠。本节原始阶段不证明 Minecraft authority observer、场景语义、GPU 帧呈现或
最终 replacement 性能；当前 G2-G7 已分别闭合各自 host scope，G8-G12 仍阻塞。

## 架构与契约

- `MCVulkanRTClient` 是唯一 Fabric client entrypoint，拥有唯一
  `RtRendererLifecycle`；首次 shutdown 未完成时保留 owner，允许 JVM 停止路径重试。
- 每次实例化分配非零单调 `rendererEpoch`。状态机显式区分
  `NEW/STARTING/READY/FAILED/CLOSING/CLOSED`。
- `RtSubmissionLane` 是有界单消费者队列。Provider `open`、`apply`、
  `trySubmit`、health observation 和 `close` 只在同一 platform thread 上执行。
- admission 是 O(1) 非阻塞 `offer`；满队列返回
  `COMMAND_QUEUE_FULL`，不等待 Provider 或 GPU。
- `RtProviderSession` 是唯一持有 `RayTracingRenderer` 引用的类；主工程不访问
  Provider 实现包、内部 handle、BLAS/TLAS、fence 或 timeline。
- 所有入口强制 `cpuFrameReadbackEnabled(false)`；READY 还要求公开
  `VulkanFrameInterop` 存在。
- command completion 只在计数和 trace 已提交后发布。异常完成携带稳定
  `RtLifecycleFailureCode`，terminal/contract failure 会冻结后续 admission。
- 同步 close 先阻止 admission、排空已接纳命令、与 Provider close 串行，再在同一
  总超时预算内 join submission worker。只有 queue/in-flight/lease/native/recovery
  债务全部为零才报告 `cleanupComplete=true`。
- trace 使用预分配 primitive ring。每槽以 CAS claim、奇数 writing stamp 和 release
  published stamp 防止回绕时出现旧序号与新字段混合；每条记录保存真实 thread ID、
  epoch、输入/结果 revision、稳定 failure code 和队列证据。

## G0 联合复核

- Minecraft runtime JAR SHA-256：
  `40896EE9F1E2BEC3C934DAAC7E93D41E9E3D9C2F8AE0CA366D52FFBFD1AFA290`
- 权威指南原始 G1 复核 SHA-256：
  `6FA1B5D33FE0459C7543006525BBD206A8CEDCA9EA26FE8E96FF9962DF0487EF`；
  2026-07-27 G0-G3 方法学修订后为
  `1E7EB3C2E44E7145175CFC76CEB6045BF62CD9ADD3081C5EC3FC51ED3698B856`。
  修订未改变 Minecraft/CFR、runtime JAR 或 G1 Renderer 契约事实。
- 保留 CFR Java 文件：`7055`
- RTRenderer 只读源码 HEAD：
  `bc2e76f820adf87f7b9a244ddb07ec2210a6a9c0`；工作树仍 dirty，未作为构建输入。
- 本节原始 G1 候选使用 `renderer-api/core:0.2.0`，原始 SHA-256 与当时 G0 报告一致：
  `F39C2C...47D9` / `51C8E3...7FC6`。
- 最终模组 JAR 中 Loom 处理后的两个嵌套制品只各新增一个 `fabric.mod.json`；API 的
  133 个、core 的 933 个原始 entry 均逐字节一致，无 dirty source 混入。

## 固定 Gate 报告

- scope：Fabric client lifecycle、RendererBootstrap、GPU-only config、公开
  status/health/interop、单写 apply/trySubmit、bounded admission、terminal freeze、
  Provider close、worker termination、bounded trace。
- source revision：MCVulkanRT base
  `917c04242cf54a3b017272934d48c134a085fa16` 加当前 G0/G1 工作树；RTRenderer
  当时发布能力固定为 Maven `0.2.0`，只读源码状态见上。当前累计 G0-G7 候选已升级并
  重新验证 Maven `renderer-api/core:0.3.0`；当前版本/制品身份以 G0 报告为准。
- tests：`compileJava`、`testClasses`、完整 `build`、host lifecycle self-test、
  发布 Provider lifecycle self-test、Gradle 三组 dependency report、最终 JAR
  metadata/entry/嵌套制品逐 entry 审计、smoke/JFR Python `43/43` 回归测试、
  `git diff --check` 与静态禁用项扫描。
- fault injections：null host input、非法 queue/trace capacity、close-before-start、
  null Provider、缺失 Vulkan interop、open status/health 不一致、open 失败 cleanup
  债务、apply revision mismatch、null Provider result、typed device failure、terminal
  admission freeze、队列满、并发 producers、重复 close、pre-close lease debt、
  Provider close exception、post-close debt、trace 高频回绕与并发 snapshot。
- performance sample：最终 clean build 内 100,000 条 host command，
  `75,123,900 ns`，`1,331,134 commands/s`，峰值队列深度 `1245/8192`；
  独立复核样本为 `1,285,076 commands/s`。发布 Provider open/close 样本为
  `681,969,500 / 54,421,600 ns`。这些只测 G1 lifecycle，不是 Vulkan RT FPS。
- resource debt before/after：host clean cases 的 queue/in-flight/lease 为
  `0/0/0 -> 0/0/0`；发布 Provider open 后 outstanding lease 为 0，close 后
  status `CLOSED`、lease 0、native cleanup false、device recovery false、worker 已停止。
- known gaps：G2-G12 未实现；未启动 Minecraft 客户端；未 acquire/present/release
  GPU lease；未验证 MC authority、scene revision ledger、视觉 replacement 或
  1000/500 FPS。G0 已记录的 Provider 全场景遍历/map copy/mesh-write BLAS 性能债务
  仍未解除。
- verdict：`PASS (G1 lifecycle/single-writer scope)`；
  `PASS (G0 correctness scope revalidated)`；
  `BLOCKED (G2-G12 and final performance/replacement cutover)`。

## 历史阶段边界与当前状态

本报告形成时下一门只能是 G2，且当时严格停止在 G1。当前累计实现已闭合到 G7；最新
host asset、Minecraft/JFR/NMT 和下一门边界见 `G7_HOST_ASSET_COMPILATION_GATE.md`。G8
transaction assembler、frame coordinator 和 presenter 仍未实现。

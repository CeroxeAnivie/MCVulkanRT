# RTXPT 诊断分析器

Analyze-RtxptDiagnostics.py 消费已有 CSV 和完整性能窗口日志，不启动 JVM、GPU 或客户端。

## 用法

    python -B tools/Analyze-RtxptDiagnostics.py <诊断目录> <客户端日志> <输出报告.md>

默认拒绝所有坏记录。崩溃留下文件末尾半行时，必须显式追加 --allow-truncated-tail；仅允许每个 CSV 最后一条没有换行且无法解析的记录被排除，报告记录文件、行号和原因。有换行的坏尾行、中段坏行、非法数字和混合 schema 始终失败。原文件不修改。

## 输入契约

- 当前 native CPU 使用 wall_inclusive_ns / wall_self_ns，旧格式使用 inclusive_ns / self_ns。完整或部分混用两套列名均拒绝，墙钟时间包含等待，不冒充线程 CPU 工作时间。
- 当前 submit 使用 sequence / entered_native_frame，以及 scope_id / failed / cancelled / truncated；旧格式显式识别 submission / rendered。entered_native_frame 仅表示曾进入，不能作为成功完成证明。
- native 与 submit 按 session / sequence / revision 匹配；有根身份时还核对 root_scope_id / scope_id。失败、取消、截断、active、非 rolling 和没有匹配完成 FRAME 的样本不进入成功帧统计。相同身份对应不同提交尝试时不猜测归属。
- 一次分析只接受一个 session；滚动保留的 sequence 不必从 1 开始。按数字轮转顺序读取 .10、.2、.1、当前文件，轮转段不能改变 schema。
- 每个性能 label 必须有唯一 BEGIN / END / WINDOW 标记。不完整崩溃窗口明确失败，不伪装为完整性能窗口；可单独选择已经完整保存的一次运行作为输入。
- GPU 和 status 是可选证据。JSON 提供文件记录数、gpu_available、status.available、各窗口原始与成功匹配的 GPU 记录数和排除数；缺少证据不补零。status 仅列末次值和观测最大值，不把累计 counter 逐轮相加。

## 耗时含义

CPU 排名为 wall self，包含等待；嵌套 inclusive scope 不能相加。GPU 按 queue / native_frame / 提交身份分别统计实际 scope 的均值和 P95。NativeLightingFrameFull 与旧 Frame 是队列 timestamp 经过区间，可能包括 CPU 发命令间隙、调度和抢占，不能称为 GPU busy。

只在同一队列和同一帧有唯一 NativeLightingFrameFull 或旧 Frame 时计算参考比例，不用 RequestFull 兜底，也不把 graphics / compute 的区间相加。8.0.0 最终事件清单尚待 API owner 确认；未知 scope 保留实测绝对值，缺少已知参考时比例标 unavailable，不伪造上游内部 Tracy 数据。

本工具不判断 180 / 200 FPS 已恢复。绝对 FPS 结论还需要独立初始 GPU 占用、相同场景和完整客户端运行证据。

## 定向检查

tools/test_rtxpt_diagnostics_analysis.py 包含 16 项 CPU-only unittest，覆盖当前/旧 schema、部分混列、失败/未完成身份、未知 scope、双队列、轮转、坏记录及可选证据缺失。经 Invoke-BoundedBuild.ps1 执行，MemoryLimitGB=1；脚本实际进程树提交上限为 0.5 GB，另留 0.5 GB 宿主预留。本次 16/16 通过，wall 0.209 s，tree CPU 0.250 s，提交峰值 0.016 GB，exit 0；不构建或运行 JVM/GPU/MC。该夹具检查不能代替 8.0.0 正式运行输出验证。

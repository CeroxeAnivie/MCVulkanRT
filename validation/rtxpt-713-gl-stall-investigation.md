# 7.1.3 的 49 秒 GL 停顿：离线追查

日期：2026-11-04。只分析既有录制，没有启动客户端、升级依赖或修改 API／MC 生产代码。

## 结论与当前处理

现场更支持**旧驱动相关的 GL 命令流异常**：渲染线程长时间停在原版 GUI 的原生索引绘制入口，持续消耗 CPU；第一条 NVIDIA 驱动错误紧跟在连续 draw 采样开始之后，第二条发生在结束前。世界 RT 的宿主调用已经返回，API 关闭发生在卡顿之后。

用户已确认更新驱动解决了驱动错误。本次只读 `nvidia-smi` 查询也确认当前为 **621.01**，故障客户端日志中的旧版本为 **616.92**。驱动错误按用户反馈记为已解决；49 秒停顿保留为更新驱动后的回归检查项。当前没有足够依据修改 MC 绘制顺序、强加 `glFinish` 或把这段时间算成 API 光照成本。

旧录制没有原生驱动栈、故障 draw 实参和逐 fence 完成轨迹，因此不能进一步确定最初触发驱动异常的具体 GPU 命令，也不能仅凭更新驱动就写成“49 秒卡顿已通过游戏回归”。这次不再启动旧包，等用户确认 7.1.4 就位后，在原定移动验收中检查。

## 1. 精确时间线

把 `mcvulkanrt.SlowFrame` 的区间与宿主 CSV 对齐，最长帧为宿主 **39550**、移动测试局部编号 **279**。两个编号属于不同计数器，不混用。

以下时间均为北京时间 UTC+8；机器可读输出保存 UTC 纳秒时间戳。

|时间|事件|
|---|---|
|14:56:10.4933439|最长帧区间开始|
|14:56:10.5160924|最后一个非 GUI draw 样本，在 `RtxptNative.resourcesMemory`|
|14:56:10.5364827|连续 GUI 索引绘制采样的首个样本|
|14:56:10.5554295|第一条 `nvlddmkm / Event 153`，RecordID 564106|
|14:56:32.0690215|测试线程抛出 `Real-time sample timed out`|
|14:56:56.2873050|第二条驱动错误，RecordID 564107|
|14:56:59.3035376|连续 GUI 索引绘制采样的最后一个样本|
|14:56:59.3170532|最长帧区间结束|
|14:56:59.3441120～14:57:00.7831956|随后采到 API `close`，不是此前 49 秒停顿的起点|

第一条驱动错误距首个连续 GUI draw 样本 **18.947ms**。这是两个观测点的时间差，不是精确测得的 draw 入口到报错时长，也不能单独决定谁先触发了谁。

## 2. 这 49 秒内线程实际在哪里

- 宿主帧墙钟 **48,823.7003ms**，渲染线程 CPU **47,750ms**，占 **97.80%**。CPU 是整帧口径。
- 精确最长帧区间内有 **2318** 个渲染线程样本，其中 **2316** 个在 GUI 的 `nglDrawElementsInstancedBaseVertex`。另两个分别在 Java `HashMap.get` 和 `RtxptNative.resourcesMemory`。
- 2316 个连续 GUI 样本覆盖 **48,767.055ms**，全部是同一个 OS 线程 9912，JFR 状态为 `STATE_RUNNABLE`；采样间隔中位数约 20.447ms，最大约 62.592ms。
- 精确最长帧区间内，JFR **未记录 GC 暂停**。原报告“末尾窗口 3 次 GC、8.539ms”的窗口比这一帧更宽，两个统计并不矛盾。
- 连续 GUI 采样期间没有新的宿主场景变更、资源变更或 RT 提交自定义事件。不能把采样间隙解释为执行了这些工作。
- `ThreadCPULoad` 的后四个观测点中，system 在该线程 user＋system 中占约 **81%～88%**。这些是周期统计，不当作 GL 子调用的精确 CPU 分解；它们与高 CPU 长原生调用的判断一致。

调用链为：

`GameRenderer.render → GuiRenderer.render/draw/executeDrawRange/executeDraw → RenderPass.drawIndexed → GlCommandEncoder.executeDraw/drawFromBuffers → nglDrawElementsInstancedBaseVertex`。

JFR 在这里能确认长时间停留在这个原生入口。它不能区分“一次 draw 一直没返回”和“多个 draw 在采样间隙返回后又进入同一入口”，也没有记录具体 pipeline、顶点／索引 buffer 和数量。

## 3. CPU 帧和 GL 时间戳发生了错位

`gpu-stages.csv` 的列名是 `delivery_frame`，但 GL 行实际写入的是 `GlCosts.Span.frame`，也就是**源宿主帧**；`RTXPT-command-range` 行才使用结果交付时的当前帧，而且可能是多样本加权均值。不能统一按交付帧解释。

|源宿主帧|CPU 整帧|GL frame-command-stream|GL native-world-and-rt|
|---|---:|---:|---:|
|39549|95.6022ms|48,897.691808ms|6.583936ms|
|39550|48,823.7003ms|8.115328ms|7.139712ms|

上一帧命令区间的 GL 时间戳跨度很长，CPU 却卡在下一帧的 GUI draw。这说明不能把这笔 GL 时间戳直接算成第 39550 帧 GUI 的实际 GPU 执行时间，更不能说“某个 GUI shader 算了 49 秒”。

异步命令推进停顿、提交背压和驱动异常都可能产生这种错位；现有输出没有每个 query 的原始起止时间戳及设备恢复状态，不能进一步区分，也不能排除异常后的时间戳失真。GL 时间戳区间包含空闲和停顿，不等于 GPU 忙碌时间。

第 39550 帧 CPU 的 `WORLD_RT` 只有 **29.3043ms**、`LEVEL_RENDER` **32.2368ms**，`GAME_RENDER` 独占部分为 **48,788.6434ms**，长停顿在世界 RT 宿主 scope 之外。外部纹理复制、合成和准入的毫秒成本仍是各自的性能问题，不能拿它们冒充这里的 49 秒。

## 4. MC 接线复核与超时日志的额外问题

以指定的 MC 26.2 反编译源码核对：

1. GUI 从 `StagedVertexBuffer.getExecuteInfo` 取得自己的顶点／索引 buffer、offset 和 index count，设置 pipeline、纹理与 scissor；GUI 调用的 instance count 固定为 1，first instance 为 0。
2. `GlCommandEncoder.executeDraw` 先配置状态、绑定 VAO，再进入 `drawFromBuffers`；后者在原生索引 draw 前重新绑定索引 buffer。
3. MC 的 `_glBindBuffer` 和 `_glBindVertexArray` 在这里直接调用 GL，未发现把上一套合成器绑定误认为仍有效而跳过绑定的分支。MC 合成本身也通过 MC encoder 执行。
4. 活跃光照路径使用 DSA 外部纹理导入和复制；合成读取 MC 自有 gain／GI。审阅的 `BufferBuilder` albedo 拦截只附加侧带元数据，没有在 GUI build 路径改写顶点或索引。

这次静态阅读没有找到能解释故障的 MC 参数／绑定错误；运行时实参仍需下一次采集才能核实。

另外确认了**测试超时报告会被收尾拖后**：`RealtimeWindow.run` 在测试线程检测超时并抛异常，但 `finally` 又调用 `ThreadingImpl.enterPhase(PHASE_TEST)` 等游戏线程回到测试阶段。本次异常已在 14:56:32 抛出，渲染帧到 14:56:59 才返回，相隔 **27.248 秒**，最终失败日志随后才打印。

所以，日志上的 14:57 不是实际检测超时的时间；现有测试 deadline 也不等于能立即终止正在原生调用中的渲染线程。这是诊断／收尾可用性问题，发生在长停顿之后，不能反过来解释停顿原因。下一次采集必须让独立观察者在等待恢复之前留证并输出超时状态，避免再次只看到最后的异常日志。

## 5. 证据、复算与验证范围

- 原始录制：[20261104-145350](../run-client/clientGameTest/diagnostics/render-cost/20261104-145350/)，保持原样。
- 提取器：[AnalyzeGlStallJfr.java](rtxpt-713-audit-evidence/AnalyzeGlStallJfr.java)。流式读取既有 JFR，保留精确 UTC、完整 Java 栈和事件。
- 原始提取：[样本 CSV](rtxpt-713-audit-evidence/gl-stall-samples.csv)、[事件 JSONL](rtxpt-713-audit-evidence/gl-stall-events.jsonl)、[可读 JFR 摘录](rtxpt-713-audit-evidence/gl-stall-jfr.txt)。
- 关联分析：[analyze_gl_stall.py](rtxpt-713-audit-evidence/analyze_gl_stall.py) → [gl-stall-analysis.json](rtxpt-713-audit-evidence/gl-stall-analysis.json)，包含时间线、样本、CPU／GL scope 和输入 SHA-256。
- 驱动：[既有错误事件](rtxpt-713-audit-evidence/system-gpu-events.json)、[当前驱动查询记录](rtxpt-713-audit-evidence/gl-stall-current-driver.json)。当前版本查询只核实安装状态，不冒充更新后的游戏验收。

离线 Java 提取与 Python 关联分析执行成功，均经过 `Invoke-BoundedBuild.ps1` 的进程树限制，Java 峰值不超过 0.98GB，Python 约 0.03GB。此次没有重新编译 MC、运行单元／图形／游戏测试或制作最终包，也没有新增或拆分 F01～F10 API 需求。

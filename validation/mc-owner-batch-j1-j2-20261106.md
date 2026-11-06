# MC 场景更新与光照提交合并

移动实测：旧调度 **98.2595 FPS → 合并调度 104.9969 FPS（+6.86%）**；P95 **25.1028 → 21.0478 ms**，P99 **43.3204 → 39.9602 ms**；超过 50 ms 的帧 **8 → 5**。保留合并调度为默认。180 FPS 尚未达到。

这两轮使用同一份 MC 主源码／gametest 源码和冻结的 API 7.2.0-rc.5 四模块，仅改变 `mcvulkanrt.batchLighting`。执行顺序为新调度 J1、旧调度 J2，属于单组 BA，并非重复 ABBA；结果为本次测量值。初始 GPU 分别 0% 和 2%。

## 改动

- 正常帧不再为了检查未变化的诊断级别同步切换 API 线程；诊断切换和早退时仍及时执行 OFF。
- MC 渲染线程先生成不可变属性增量；场景／稀疏光源更新、属性发布、最低 revision 更新和 native submit 在同一 owner 任务里依次执行，与 MC 不透明绘制重叠。
- 本帧合成前等待同一任务。校验提交序号、场景 revision、属性代数、时钟和尺寸；API／lease 操作仍在创建线程上执行。
- `frames.csv` 增加 `owner_scene_apply_ns`，保留移走的实际耗时；没有将 owner 并行工作加入渲染线程独占耗时。
- `-SeparateLightingApply` 保留同源码旧调度控制入口。

## 测量

隐藏窗口，原生 2560×1600、光照 1280×800、两个 HDR 信号、真实 RR／一跳 GI；原版 260 无上限、VSync 关闭。两轮均包含原生对照，CICompilerCount=2，画质与采样未变。

|场景|旧调度 J2 FPS|新调度 J1 FPS|变化|
|---|---:|---:|---:|
|谷地|116.7575|121.1138|+3.73%|
|236 格移动|98.2595|104.9969|+6.86%|
|山脊|126.5482|128.8201|+1.80%|

主线程活动帧的 `WORLD_RT` 平均 1.1531 → 0.5507 ms；`SCENE_APPLY` 0.4819 → 0.0006 ms，但新路径的场景更新在 owner 上仍平均占 0.4131 ms，并非工作消失。`API_JOIN` 平均 1.6197 → 1.8399 ms。

GPU 完整光照平均 6.5154 → 6.5212 ms，RR 平均 2.9684 → 2.9631 ms。此改动降低 CPU 串行等待，没有缩减 GPU 工作；GPU 仍是达到 180 FPS 的主要剩余限制。

## 验证

- compileJava、compileGametestJava、84 项 CPU 测试、verifyRendererRuntime 通过；编译 Job 峰值 1.855 GB。
- 两轮 ComplexTerrainBenchmark 完成并正常退出；三场均 waiting／fallback／unexpected／reused 为 0。
- 四类 MC 诊断队列丢失均 0，队列最终深度 0；无无效 MC scope 样本。
- J1 的 16 组、J2 的 19 组已保留慢帧树均完整，并与实际 submission 对上。
- J1／J2 客户端 Job 峰值分别 8.882／8.491 GB；与 API 重型构建错开。
- 本次没有重跑尺寸往返、彩灯和完整正确性矩阵；本报告只记录已执行的检查。

## 证据

- 新调度：`build/renderer-audit/7.2.0-rc.5/mc-owner-batch-deep-j1`
- 旧调度：`build/renderer-audit/7.2.0-rc.5/mc-separate-apply-deep-j2`
- 解析与输入 SHA256：`validation/rtxpt-720-evidence/rc5-mc-owner-batch-j1-j2-analysis.json`
- J1 JFR 摘要：`validation/rtxpt-720-evidence/rc5-mc-owner-batch-j1-jfr-summary.json`

J1 移动段主线程 400 个采样中，175 个落在 GL indexed draw 的 native 入口；owner 还有完整静态源表 diff。MC 代码另确认 `BlockLightIndex.removeChunk` 会在无关区块卸载时清空 source snapshot 身份，造成重复全表比较。该后续修复尚未包含在 J1／J2 中，留待 rc.6 同 MC 源码对照之后单独验证。

# 活动更新长尾修复与启动前交付

日期：2026-11-07。用户要求继续修复待办，并在下一次人工验收启动前停下。本批不自动启动任何MC客户端，不使用computer-use；原目录、原分支修改，不创建worktree。API生产源码仍由原API子代理独占。

## 已确认代码根因及本批措施

- 树祖先在refit/rotate时重复登记脏节点，PrepareQueryNodes复制跨多次Apply尚未上传的全部日志，再sort/unique。改为上传epoch与本次Apply各自去重，查询准备只消费本次变化，上传日志保留未完成状态；删除dirtyNodes乘128的预留。
- 区域删除在每个覆盖cell内线性查找root。改为root与cell双向槽位索引，以swap-remove维护反向索引；保留既有treelet选择、覆盖对称差、最终cell合并发布及光照语义。
- 闪退现场为Job提交预算贴顶后G1申请2MiB失败。7.3.0已消除诊断重复搬运；本批补全CPU payload、device-local、mapped upload、retired/pool及真正空闲整页的容量分类。未证实的容量不盲目收缩，不提高保护限制。

## 主线已完成

- 显式NativeMemoryProfile只允许深度诊断；按用户最新要求，下次内存专项默认启用JVM NMT detail，可显式选择summary，实际级别写入run.json；JFR每秒记录NativeMemoryUsage/Total与DirectBufferStatistics。普通验收不增加NMT参数。
- RendererJfrEvidence保留type/reserved/committed，Analyze-Movement区分全录制与移动窗内存分类。缺失保持null；各类峰值不相加；NMT包含Java堆，不覆盖全部第三方native分配，也不等于任务管理器working set。
- 复用Capture-RendererMemory，增加显式立即采集、private阈值触发与SnapshotTag，分别保存基线/增长/释放后的隐藏VMMap与jcmd；保留原运动结束后采集。采样若与移动重叠，FPS只能列观测。
- 既有快飞短入口支持显式正常地形和视距；默认历史地形/视距保持不变。已准备但本轮未启动。

## 已通过定向检查

|检查|结果|耗时|进程树提交峰|
|---|---|---:|---:|
|主源码与gametest源码编译（7.3.0依赖）|通过|25.098s|1.052GB|
|纯JDK真实JFR录制→提取→内存分析|通过；12条total、27分类、1MiB direct正确，4断言|3.295s|0.380GB|
|内存分析边界|7断言通过：缺失不补零、按时间取最后值、独立峰值|未计专项耗时|未计专项峰值|
|PowerShell脚本语法与参数元数据|通过|未计专项耗时|未计专项峰值|

证据：build/renderer-audit/active-update-fix/。API首轮原生检查已通过：60事务journal登记尝试77,411次，实际入队7,232次（减少90.66%，仅工作量）；25k源区域支持/发布/upload oracle通过；内存OFF/ON与新增容量日志通过。首轮原生构建及测试wall82.845s/进程树提交峰1.178GB。42,191源大批混合修改的旧7.3.0成本对照先触发区域遗漏断言，正在区分夹具与旧实现缺陷，暂不报告成本收益；不放宽断言。正式发布及主线接新版本的验证仍在本批进行中，完成后更新此处。

## 尚未取得的运行结论

本批没有新的MC静止/移动FPS、任务管理器内存或闪退稳定性成绩；180FPS和完整native常驻归因未代签通过。崩前46.7446FPS、API_JOIN平均15.2991/P95 34.4539ms与UPDATE平均12.3867/P95 26.4281ms仍属7.2.3人工现场，不能改写为本批修后数据。原始详细证据见manual-crash-diagnostics.md。

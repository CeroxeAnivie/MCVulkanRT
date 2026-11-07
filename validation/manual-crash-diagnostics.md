# 人工运行崩溃与慢帧根因

本轮 manual-rebuild-resources / API 7.2.3。初始GPU0%，正常地形、视距16、创造、允许指令。用户自行操作；窗口1600×1000启动后被用户改成2560×1494。未用computer-use。
2026-11-07 00:48:29（原日志本机时间，UTC+08:00；UTC为2026-11-06 16:48:29）客户端PID35608发生G1 virtual space提交2MiB失败，窗口自行退出。本轮失败，不是稳定性验收通过。一次亮窗授权已经用完，未重开。

## 一、静止与移动FPS

|场景|旧FPS|本轮FPS|绝对差|百分比|平均帧间隔ms|P95 ms|样本|
|---|---:|---:|---:|---:|---:|---:|---:|
|正常静止|无同条件旧值|未捕获|不适用|不适用|未捕获|未捕获|0|
|光源扫描队列为零的人工移动|无同条件旧值|46.7446|不适用|不适用|21.3928|44.4529|2102|
|仍有光源扫描的人工移动|无同条件旧值|47.9012|不适用|不适用|20.8763|46.7673|1149|
|暂停菜单（不能代替正常静止）|无同条件旧值|272.6390|不适用|不适用|3.6679|5.1951|8178|

只取相邻两次5秒日志同为game/非暂停或同为PauseScreen的区间，并各去掉首尾1秒；移动由端点位置变化判定，不能保证区间内每一帧均在移动。不把暂停272FPS当正常场景性能，不与旧amplified快飞或口述200FPS计算收益。未分类区间包含初始化、暂停转换和保守边界，不混入表内。

## 二、已锁定的问题与修复状态

|项目|原代码|修改后/状态|绝对差|百分比|
|---|---|---|---|---|
|CPU monitor事件采集|每次重新复制最近8192条，再在Java创建全部对象；下游才过滤ordinal|API 7.3.0真正的native增量poll已发布并接入主线；读取成本见定向实测，尚无修后客户端收益|MC收益未测|MC收益未测|
|GPU诊断|持锁格式化CSV，再String.split和parse|API 7.3.0结构化增量读取已发布并接入主线；保留旧入口兼容|MC收益未测|MC收益未测|
|MC诊断CSV|每个CPU事件拼临时String，RotatingCsv再getBytes生成编码副本|已改复用行缓冲及固定字符缓冲；含poll接线在内9项定向测试零失败，wall102.869s/Job峰1.820GB；尚无客户端收益|待客户端验证|待验证|
|旧全量packet解释|此前怀疑512MiB级包峰|本轮8229事件，真实capacity峰6,029,312B/used峰5,975,030B；不能继续用大包归因|不是同场优化对照|不适用|

全恢复JFR分配抽样权重合计77,557,701,016B，诊断调用栈24,964,639,352B（32.19%）。这是约4分钟的累计分配估计，绝不是常驻24.96GB。诊断确实制造了大量垃圾和GC压力，但不能据此宣称全部native内存均由诊断占用。

代码路径：RtxptDiagnostics.monitor维护了Java cursor，但7.2.3 JNI只传afterTrigger；rtxpt_diagnostics.h每次重新复制8192事件和最近1024 submission，decode又重新造对象并排序分布。MC独立flight每100ms和常规writer每250ms各一套monitor，重复放大；慢帧group本身已按trigger增量，不能说慢组全部每次重放。MC的NativeFlightRecorder.write/NativeDiagnosticWriter.writeCpu大串拼接及RotatingCsv.getBytes是另一层可消除分配。

## 三、步骤延迟

以下均为本轮光源扫描队列为零的人工移动，2102帧；这仅指pendingLightChunks为零，地形和实体仍可能更新，不是全部加载已结束。旧值没有同条件记录，所以差值/百分比不编造。每行平均和P95来自同一筛选；inclusive重叠，不相加。

|步骤|旧平均ms|本轮崩前平均ms|绝对差|百分比|本轮P95 ms|本轮P99 ms|最大ms|
|---|---:|---:|---:|---:|---:|---:|---:|
|帧间隔|无同条件值|21.3928|不适用|不适用|44.4529|56.2622|99.0334|
|主线程RT frame|无同条件值|20.8563|不适用|不适用|42.7785|55.4943|76.5998|
|API owner全部工作及等待|无同条件值|15.4357|不适用|不适用|34.5911|44.4405|59.1495|
|API owner线程CPU（Windows量化）|无同条件值|12.8152|不适用|不适用|31.2500|46.8750|62.5000|
|Java场景应用|无同条件值|1.0937|不适用|不适用|2.8809|3.4332|8.0889|
|API UPDATE|无同条件值|12.3867|不适用|不适用|26.4281|34.6454|50.8066|
|API_JOIN|无同条件值|15.2991|不适用|不适用|34.4539|44.3451|59.0037|
|SCENE_SYNC|无同条件值|0.2617|不适用|不适用|0.6967|1.1253|7.4298|
|BLOCK_LIGHTS|无同条件值|0.4350|不适用|不适用|1.2894|1.4659|15.9217|
|DYNAMIC_LIGHTS|无同条件值|0.2730|不适用|不适用|0.3481|0.4065|0.6067|
|ATLAS|无同条件值|0.0666|不适用|不适用|0.3708|0.4742|0.7488|
|GPU_WAIT|无同条件值|0.8192|不适用|不适用|3.4852|5.0213|10.9404|
|GL_READY_ENQUEUE|无同条件值|0.5781|不适用|不适用|3.2104|4.7913|10.5988|
|COMPOSITE_DRAW|无同条件值|0.0202|不适用|不适用|0.0265|0.0498|0.2589|
|GPU NativeLightingFrameFull|无同条件值|5.8821|不适用|不适用|13.3358|17.4389|26.9478|
|GPU NativeLightingUpload|无同条件值|0.1057|不适用|不适用|0.3780|0.7198|2.2224|
|GPU NativeLightingDispatch|无同条件值|0.7448|不适用|不适用|1.0278|2.3397|4.5762|
|GPU NativeLightingEncode|无同条件值|0.0167|不适用|不适用|0.0287|0.0429|0.0793|
|GPU SharedSignalCopy|无同条件值|0.0120|不适用|不适用|0.0240|0.0400|0.0556|

DIAGNOSTIC_STATE在发生采集的帧平均2.8843/P95 3.5649ms，每250ms一次，不能当每帧都支出2.8843ms。GPU full是包含上传/AS/排队的跨度，不等于光照shader独占；GPU样本只有1298，不假设覆盖全部2102帧。

## 已证实的慢帧父链

- seq9301 UPDATE221.0474ms：SPARSE_REGIONS117.0451/self95.3993ms，线程CPU self93.75ms；区域发布20.3097ms/36,875项，SPARSE_QUERY_PREPARATION23.6760ms/610,872项，SPARSE_UPLOAD35.8211ms。此处是真实区域更新CPU热点，不是全归GPU或诊断；父子范围不能相加。
- 该批610,872是脏节点记录，不是live灯数。RetainedLightTree的refit/rotate沿祖先直接dirty.push_back，PrepareQueryNodes先复制dirtyNodes，再sort/unique并按高度排序，重复记录直到此处才去重。区域层对拓扑变化传播epoch、生成Coverage并逐cell查哈希/修改成员链；RemoveRoot还在每cell线性find。已有bounds-only成员复用和覆盖对称差，不能误写成每次全量重建。此代码路径解释可重复维护工作，但尚无该循环单独的修后收益。
- seq12250 UPDATE67.7299ms：STAGING_ALLOCATE单次27.8628ms/1MiB，RESOURCE_INDEX5.8914ms/5,374项，SPARSE_REGIONS7.1682ms。此提交落在保守分段外，单列为全程慢帧证据，不能冒充上表移动窗口平均。
- 稳定移动主线程API_JOIN平均15.2991/P95 34.4539ms；owner线程CPU平均12.8152ms（计时15.625ms量化），不是单纯线程没调度。暂停owner平均0.8156ms，活动UPDATE平均12.3867ms说明场景变化链仍是大头。

## 诊断修复的定向实测

同一受测DLL，冻结相同的8192条CPU/4096条GPU历史、不新增业务事件，各读取32次。旧入口返回完整历史，新增量入口不重复消费旧记录；独立reader/遗漏/恢复/关闭语义另验。不是MC FPS对照，也不是常驻内存测量。初始GPU10%，此处只报告CPU读取成本。

|指标|旧值|新值|绝对差|百分比|
|---|---:|---:|---:|---:|
|CPU idle读取分配 B/read|3,733,386|1,392|-3,731,994|-99.96%|
|CPU idle读取平均 ms|2.489928|0.010425|-2.479503|-99.58%|
|CPU idle读取 P95 ms|3.339400|0.026200|-3.313200|-99.22%|
|GPU idle读取分配 B/read|6,068,328|1,200|-6,067,128|-99.98%|
|GPU idle读取平均 ms|7.420766|0.005153|-7.415613|-99.93%|
|GPU idle读取 P95 ms|9.894200|0.011800|-9.882400|-99.88%|

新GPU完整4096条结构化窗口仍返回所有记录：分配1,000,696B/read，平均0.638284ms、P95 1.3203ms。新idle返回0条；不是删掉未读业务事件，也未降低采样频率。该隐藏原生专项通过，wall156.762s/Job峰3.288GB；它不证明MC当前内存峰值或180FPS已经达标。

## 修复措施与状态

|根因|修复措施|当前状态|
|---|---|---|
|CPU诊断重复搬运、解码旧历史|新增通用Monitor.poll，把event/submission/slow三个游标传入native，只复制未读记录；保留旧snapshot滚动语义、独立reader、覆盖缺口及关闭检查|API 7.3.0 Java、原生合同及隐藏真实JNI专项通过；GitHub→Maven Local正式发布与69项身份核验通过，主线已接入|
|GPU诊断锁内构造CSV，owner线程重复split/parse|GPU环直接存结构化记录，用primitive packet及独立游标返回新scope；文本只在最终CSV写出时生成；不降低采样频率|API 7.3.0数值/64位身份/遗漏及实际GPU专项通过；完整/增量成本见上表|
|MC两路CPU日志每行构造大String和编码byte[]|复用StringBuilder行缓冲，RotatingCsv用固定char[]写入并直接计UTF-8字节，保留有界轮转及独立flight|正式7.3.0Local接线编译及9项定向检查通过：NativeFlightRecorderTest 5项、RotatingCsvTest 3项、SlowFrameCsvTest 1项，零失败/错误/跳过|
|树祖先脏记录反复入队、区域覆盖维护大批次长尾|下一批优先在变更产生处按节点/代次去重；保持最终状态、节点删除/复用、拓扑覆盖与本帧语义；再按实测受影响cell优化删链和发布|代码根因已确认，本批尚未实现，不能报修后收益|
|Job提交预算贴顶后G1扩堆失败|先消除已实锤的诊断分配；补全CPU/native/GPU、resident/retired/pool与空闲整页分账后才回收确实空闲的容量；不提高10GiB保护、不压低堆制造OOM|直接触发已证实；额外native驻留尚未完整归因，未宣称闪退修好|

7.3.0是新增公开接口的兼容次版本。正式源码/工具/文档提交65810faff901330c455ff9f9a2550023dc2d7413已先上传GitHub，随后四模块Maven Local发布成功，最终发布记录6eacb196c184e10d47510c1ed1c33e2b223e9d17已上传，69项身份核验通过；未发布Maven Central。API证据见<local-root>/code/APIs/RTRendererAPI/docs/quality/data/incremental-diagnostic-release.json。

主线依赖已接7.3.0，compileJava、compileGametestJava、verifyRendererRuntime及上述9项定向测试通过，独立核对的四模块哈希与发布记录一致；本次有界构建wall102.869s，进程树提交峰1.820GB。此次没有重开MC客户端，没有修后FPS、任务管理器内存或闪退稳定性验收成绩。表中崩前数据不会改写成修后成绩，也不把诊断读取专项当作MC帧率收益。主线现有改动保留，未自动提交或推送主线。

## 闪退触发条件和未闭合部分

fatal为GC Thread#1扩展G1时2MiB提交失败，Job进程树提交峰9,519,140,864B，包装器保护为9.5e9B；最后客户端private8,600,768,512B/working set5,221,859,328B。任务管理器内存仍用working set口径，不能用private替代。父wrapper另有Stack overflow/0xC00000FD，不覆盖客户端明确的G1 fatal。
fatal末尾还记录system-wide physical 32175M/10764M free、AvailPageFile11947M；当时整机仍有约10.5GiB可用物理内存和提交余量。包装器明确设置JOB_MEMORY，拒绝发生在验收进程树预算贴顶的条件下，不能说整台机器RAM已经耗尽，也不是GPU OOM证据。保留现有保护，不提高限额掩盖占用问题。究竟哪些常驻/临时内存把进程树推到保护线，仍需继续分账。
JFR最后完整GC后heapUsed1,482,292,616B，崩前GC前3,086,613,896B；fatal堆committed3,177,185,280B。全程271个GC pause，平均4.2491/P95 9.8550/max22.3106ms。大量临时分配解释一部分扩堆/GC压力，但还没把额外native提交逐项对齐。
原生arena末939,524,096B，leased558,759,936B/free380,764,160B；free含页内空洞，不等于全部可释放。上传驻留约33MB；packet峰约6MB；payload_bytes/buffer_capacity_bytes是累计工作量，不是live。属性GPU buffer只增不缩确实存在，但缺少当前容量，不能编成数GB根因。
结论：低FPS主要等待链、区域慢帧和诊断重复复制的代码根因已锁定；闪退的直接触发已确定，总驻留内存的完整分账尚未闭合，不能宣称所有闪退已修好。

## 数据完整性

JFR五分片已恢复。原始CSV未改；显式排除4个文件各1条最后截断行，详情见manual-crash-analysis.json。诊断队列末四类dropped均0，不代表fatal后文件完整。JFR帧身份与frames.csv交集之外还有81帧未落CSV，不能补零或宣称全覆盖。
本轮没有正常静止控制窗，也没有同条件旧版对照；没有重新启动客户端。

原始证据：<local-root>\code\MCVulkanRT\build\renderer-audit\manual-rebuild-resources

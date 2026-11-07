# 移动资源更新延迟与命令池闪退

## 2026-11-07 人工窗口自行退出：新增故障

本轮API7.2.3的manual-rebuild-resources在本机00:48:29（UTC+08:00）发生G1 virtual space提交2MiB失败，客户端PID35608/GC Thread#1；不同于下文历史空句柄访问违规和7.2.2 CPU bad allocation。Job提交峰9,519,140,864B，最后private8,600,768,512B/working set5,221,859,328B；不提高保护上限掩盖失败。父wrapper另报Stack overflow，不覆盖客户端fatal。
fatal还记录物理空闲10764M、可用页文件11947M，整机仍有余量；包装器设置JOB_MEMORY=9.5e9B。因此本次触发是验收进程树提交预算贴顶后G1申请失败，不能改称整机物理内存用完或GPU OOM；总native分账仍未闭合。

恢复五分片JFR后，保守活动移动2102帧46.7446FPS，API_JOIN平均15.2991/P95 34.4539ms，API UPDATE平均12.3867/P95 26.4281ms。诊断API未使用event/submission cursor，重复复制8192事件和1024提交并重建Java对象；GPU诊断重拷最多4096条CSV后Java再拆分，MC两路writer重复放大。诊断栈累计分配抽样权重24.965GB/全JFR32.19%，不是常驻。主packet真实峰capacity6.03MB，不能继续用旧512MiB包解释本次。真实区域慢帧seq9301仍有SPARSE_REGIONS self95.3993ms/线程CPU93.75ms。

完整三组表、代码路径、GC/内存口径与数据缺失见[人工崩溃诊断](manual-crash-diagnostics.md)。本轮失败；总native常驻分账未闭合，不能宣称闪退已完全修复。API 7.3.0通用CPU/GPU增量poll已按GitHub源码→四模块Maven Local顺序交付，69项身份核验通过；主线已接正式依赖和CSV缓冲复用，compileJava/compileGametestJava/verifyRendererRuntime及9项定向测试零失败，wall102.869s/Job峰1.820GB。区域更新长尾尚未修；未重开客户端，尚无修后FPS/内存/稳定性成绩。一次亮窗授权已结束，不自动重开窗口。

以下为历史各批次证据和当时状态。

日期：2026-11-06。当前两个目录原地修改，不切分支、不创建 worktree；API 版本保持 7.2.1。用户最新要求：API 修好并完成本批必要验证后，先全量提交源码／正式工具／文档并推 GitHub，成功后再四模块发布 Maven Local，MC 主线立即接新制品验证。生成制品不上传 GitHub。

## 修前证据

原始目录：`build/renderer-audit/manual-lighting-performance-root/`。DEEP，1600×1000，初始 GPU 峰值 2%；用户实际操作，非固定自动路线。暂停约 30 FPS 不能计入移动性能；旧约 200 FPS 不属于本轮同条件基线。

|时间／场景|FPS|P95 帧耗时 ms|最大帧 ms|
|---|---:|---:|---:|
|22:12:46，位置稳定、正常游戏|297.4037|5.7153|55.6958|
|22:12:51，同位置转向|96.1711|31.8502|44.4112|
|22:13:22，快速移动|39.6865|64.6931|970.5673|

不同位置／视角／工作量，不能把表内差值当作优化收益。

|完整 API submit 类型|样本|平均 ms|P95 ms|最大 ms|
|---|---:|---:|---:|---:|
|STEADY，无资源更新|17014|0.7938|1.1589|5.4997|
|UPDATE，有资源更新|3766|4.6434|10.6066|292.8354|

来源 `diagnostics/rtxpt-submits.csv`；非 FPS，非主线程 API_JOIN。

|主线程阶段|全程平均 ms/frame|末尾滚动 P95 ms|
|---|---:|---:|
|API_JOIN，等待 API|1.739284|8.6668|
|DYNAMIC_LIGHTS|0.242271|0.3138|
|GL_READY_ENQUEUE|0.309157|0.5308|
|COMPOSITE_DRAW，CPU|0.012229|0.0227|

平均取全程 `costs.md`；P95 取 `latency.md` 末尾最多 2048 帧，窗口不同；inclusive 不能逐项相加。GPU composite 全程平均 0.042198ms。`RTXPT-command-range` 的全程聚合包含不同边界／初始化，126ms 不能当稳定 shader 时间。

## 已确认的性能热点与责任

- seq20189 UPDATE 292.8354ms：SPARSE_REGIONS self 112.6681ms；SPARSE_REGION_PUBLISH self 31.7012ms；SPARSE_QUERY_PREPARATION self 25.6265ms；SPARSE_UPLOAD self 46.2200ms；STAGING_ALLOCATE self 累计 19.7928ms。
- seq20191 UPDATE 122.383ms：STAGING_ALLOCATE self 累计 61.4047ms；SPARSE_REGIONS self 15.2619ms；SPARSE_UPLOAD self 6.7196ms；RESOURCE_INDEX self 5.7072ms；STAGING_ACQUIRE self 累计 5.0982ms。
- 稀疏区域是局部增量维护，不能误写成每帧全表重建。当前 `UpdateRoot` 对受影响根仍递归列举全部成员，`Coverage` 枚举受影响包围盒格，跨 treelet 拓扑变化可能移除并重挂覆盖，`PublishCell` 重排列表与写脏 words。更新粒度仍可能过粗；API 子代理负责修复与测量。
- NVRHI `UploadManager::suballocateBuffer` 无足够大的已完成可复用 chunk 时，`createChunk` 调用 D3D12 `CreateCommittedResource`。全程创建 2294／释放 2170 chunks，创建总量 298385408B，末尾驻留 25296896B；65KiB committed 创建 713 次。重复分配已观测；现有每命令池 4MiB RetireExcess 是否解释全部分配尚未证实。
- 事务 arena 常态 4MiB／峰值 8MiB，本次证据不支持把问题直接归因于事务页 warm 策略。主线程 API_JOIN 把 owner 更新尾延迟传到呈现关键路径。

进一步核对线程 CPU：seq20189 的 SPARSE_REGIONS self112.6681ms 对应 CPU self109.375ms，发布31.7012ms 对应31.25ms，查询25.6265ms 对应31.25ms，确认稀疏区域确有真实计算量。Windows线程CPU以15.625ms量化，短 scope不能逐个解释为精确CPU占比。seq20191暂存分配249次累计61.4047ms，对应CPU31.25ms，墙钟还可能包括驱动／调度等待。

另一个独立慢提交seq20169：SUBMIT180.1104ms、owner CPU31.25ms；INSTANCE_CACHE163.859ms 里的 TASK_WAIT163.8403ms，2267个实例／4个worker任务，owner CPU0。这是等待任务完成，不能归成owner的资源计算。

外部另一场 `fullRegression assemble` 进程创建于21:52:31，覆盖本次22:10～22:13诊断。没有终止它。初始GPU2%不保证CPU无竞争，因此本轮仍不能作为干净同条件前后收益对照；后续性能验证必须在外部回归结束后串行执行。代码热点和空指针故障证据分别保留。

目前这些是已测热点和已核代码路径，尚未证明能解释约 200→40 FPS 的全部差异。

## 闪退代码根因与修复

`run-client/manual-inspection/hs_err_pid39620.log` 及同名 JFR：原生 `EXCEPTION_ACCESS_VIOLATION` 读取地址 0。匹配 PDB 栈为 `HostPathTracer::ApplyMemoryResources`，`rtxpt_memory_resources.inl:466`，调用 `ResourceCommand(); command->open()`。不是 OOM，也不是依据 JVM 名称推测编译器崩溃。

真实错误在 `rtxpt_retained_scene.inl` 的退休回收：

1. 循环起点 `reclaimer->Available()` 只检查当时容量。
2. `RecycleMesh` 的淘汰可能先填满回收队列。
3. 退休命令句柄已经 `std::move` 进复用池。
4. 随后的 `Enqueue(*i, ...)` 失败，本代保留等待下一轮。
5. 下一轮再次回收本代，已移空的句柄被放进池；`ResourceCommand()` 不检查，交给调用者直接解引用。

修复：命令回收仅一次，随后将 `recycleCommands=false`；入池只收有效句柄；获取时跳过残余空项；命令创建失败抛明确异常，禁止空指针解引用。没有改等待所有 fence 的语义，也没有复用未完成 GPU 命令。

## 故障路径验证

夹具 `build/renderer-audit/resource-command-retirement/check.py` 从 Git HEAD 和工作区提取实际 `ResourceCommand` 方法与回收代码块，用当前依赖真实 NVRHI `RefCountPtr` 编译。只模拟后续入队失败，未替代指针移动语义。

结果：`RESOURCE_COMMAND_RETIREMENT PASS originalNullReproduced=true retries=10000 cacheBound=8 overflowOwned=2 skipNull=true allocationFailureException=true`。旧源码稳定重现空句柄，修后 10000 次重试通过；池上限 8、溢出命令仍由退休代持有、历史空项跳过、分配失败转异常均通过。10GiB Job 包装，编译峰值 0.099GB。

API 7.2.1 已先全量上传 GitHub、再发布 Maven Local，最终 GitHub 提交 `353751c81140f4ba598d9f97dfeab27f3741d94b`。API 最终 DLL 7 帧 GPU、96 帧上传/12 份逐字节捕获、32 次实际 NVRHI 碎写/逐字回读及 28 项制品身份检查通过；主线四主 JAR 和 `verifyRendererRuntime` 一致。MC 主源码/gametest 编译及 11 项定向 CPU 通过，新编码 native 6 个 fresh 单平面、GI/RR/beauty=0 通过。此处定向故障注入不能代签客户端长期稳定性。

两轮隐藏快飞均正常退出。第一轮mainline-light-response-fast-flight初始GPU29%，FPS谷地237.69／快飞133.86／山脊304.77。用户清空GPU后第二轮mainline-light-response-clean-flight初始GPU0%，FPS谷地258.08／快飞45.59／山脊439.52。输出均在build/renderer-audit下；2560×1600、amplified、seed=20261025、DEEP、709格快飞。关闭visibleAcceptance/visibleMotionDemo，窗口创建即隐藏，无computer-use。

两轮MC源码及四主JAR一致，但异步加载使快飞RT区段峰值1241→2657、加载chunk最低59→228、末端高度107→157。不是等工作量AB，不把133.86→45.59归因代码或GPU。原1600×1000正常地形人工39.6865也不是同条件基线。180FPS目标未达。全部三组表及平均/P95见validation/clean-flight-performance.md。

新快飞755个JFR帧身份全部匹配、frame缺失0，四类诊断丢失均0；上一轮缺654个frame行且队列合计丢10592条。FPS由独立FrameProbe统计。新快飞API_JOIN平均11.2394/P95 35.1274ms，FRAME平均21.8783ms，COMPOSITE_DRAW平均0.08784ms。快飞UPDATE n483平均15.3854/P95 40.1586ms；全运行UPDATE平均7.8226/P95 21.7868，口径不同。保留原生慢树IMPORT单次max24.1842、STAGING_ALLOCATE max40.6736、SPARSE_REGIONS max54.3341、SPARSE_UPLOAD max33.1013ms；原生样本不完整、嵌套不可相加。API子代理继续定位修复，semver兼容修复7.2.2，先GitHub全量后Maven Local，不发Central。

MC代码根因：AtlasReader.Atlas.find网格失配后扫描全atlas，边界UV使此路径在新mesh映射中反复触发；快飞Render thread有64个JFR顶层样本落在原第250行。ATLAS平均2.5514/P95 11.3019/max157.5285ms。现改SpriteUvIndex闭区间候选表，保留原grid优先级及fallback顺序，无每次查找分配。主/gametest编译、3项新索引和3项材质CPU测试通过，Job8.570s/1.739GB；尚未运行修后客户端，此前45.59不是该修复后的FPS。

## 修前／修后收益

### 继续修复的真实代码路径

- API rtxpt_native_lighting.h，UploadChangedAttributes→FreeAttributeRangeAt：旧实现每释放一段属性都sort整个freeAttributeRanges，再从头合并；批量删除反复做全表排序。7.2.2改地址有序区间，仅合并左右邻居，保留first-fit分配顺序和尾部回收。对应ResourceIndex慢范围12.526ms的父链是FRAME→UploadChangedAttributes，不是CommitResources逐mesh索引；不能把全部12.526ms算作排序独占时间。
- API rtxpt_sparse_regions.h，Mark：同一64B节点每个word变化都push，随后SparseUpload再sort/unique。7.2.2改同一上传周期每节点只入队一次，Uploaded或全量重包时清标记；保持本帧修改、coverage和字节输出。seq6450区域self39.856ms、上传self18.598ms是父范围观测，旧采集没有独立“重复Mark耗时”，不能冒称全部已节省。
- API rtxpt_memory_resources.inl，ApplyMemoryResources：每mesh先分配并复制position/normal/tangent/uv四个临时vector，再写入自有网格数据；每geometry还线扫materialInputs。7.2.2改已验证packet的临时只读视图，最终网格仍持有独立数据；法线贴图材质用索引查询，不引入跨调用借用内存。
- 40.674ms的StagingAllocate父链为1024B纹理上传→64KiB CreateCommittedResource，不是稀疏大批碎写。上一批adaptive页增长未覆盖这个冷纹理分配，不把它说成已解决。

主代理已只读审阅上述实现；API子代理独占修改与定向验证中。主线等待其按用户要求全量GitHub→Maven Local发布7.2.2，然后合并MC图集修复做一次隐藏快飞验证。

7.2.2已完成上述发布：GitHub发布前源码提交93f95b0763b7b7aa97b02bc8df40e48ac939c878，四模块Maven Local及38项正式身份通过。543个公开API class未变；真实runtime依赖/shader1621项和NVIDIA21个native文件与7.2.1逐字节一致，最终RTXPT JNI为ca1611e9562b63aad615b2743761992d618a669a593a648530a161773cd779cb。主线四JAR和verifyRendererRuntime通过，隐藏快飞mainline-hotpath-clean-flight进行中、初始GPU0%。新增真实图集oracle仅在图集建立时执行，不在测量热路径扫描全表。

真实DLL受影响检查新增失败：旧五参Publication只传512 lookup且null host response时，rtxpt_native_lighting.h的baselineLookup扩展为640个float2后，Donut float2默认构造不保证清零；旧256项之后384项包含未初始化值，JNI全量校验随机失败“Invalid baseline or host response lookup value”。此前显式hostResponse的7帧检查没有覆盖此旧接口缺口。本批7.2.2显式初始化全部float2(0,0)，加旧512/null兼容用例；已过拓扑6帧/三信号/1025行扩缩容不无故重跑，只补失败及依赖受影响项。首次失败证据由API子代理保留。

|指标|修前|修后|绝对差|百分比|
|---|---:|---:|---:|---:|
|正常地形人工→amplified快飞 FPS|39.6865|45.5870|+5.9005|+14.87%（异场景观测）|
|全运行UPDATE 平均 ms|4.6434|7.8226|+3.1792|+68.47%（异场景观测）|
|全运行UPDATE P95 ms|10.6066|21.7868|+11.1802|+105.41%（异场景观测）|

修后必须快速飞行，记录初始 GPU、有效限速和诊断级别；不同路线不能冒称同条件对照。

## 7.2.2快飞结果与新的分配失败

2026-11-07整理已结束的mainline-hotpath-clean-flight，不重复启动客户端。初始GPU0%，隐藏DEEP，2560×1600，amplified，709格快飞。谷地322.9321、移动75.5978FPS；移动帧间隔平均13.2279/P95 38.3175/P99 67.7492/max220.7950ms。旧7.2.1初始GPU0%时移动45.5870FPS，但本轮RT区段峰2657→4323，加载chunk最低228→384，不是等工作量AB。完整三组表见validation/hotpath-flight-performance.md；新轮山脊未捕获，整轮未通过，180FPS仍未达。

快飞本身active1207/fallback0/unexpected0/reused0。1208个JFR帧身份全匹配、frame缺行0，四类诊断丢失0。快飞图集查找平均2.5514→0.3147ms，P95 11.3019→0.8932ms；API_JOIN平均11.2394→7.3344ms，P95 35.1274→24.3345ms。真实图集oracle最多32550项全部通过，不把定向工作量检查当FPS收益。补核日志发现00:15:50 chest图集首次出现的校验位于00:15:39～00:15:55快飞窗口；这次校验还扫描已有blocks图集，额外开销已包含在实测值，不能说它完全在测量外。不是每帧常开；下一轮没有新图集改动时不再启用已通过oracle。

现有JFR重建证据已保存为rebuild-memory-evidence.json。旧close后elapsed130.436s客户端private降至5.984GB/working set4.103GB，随后重建峰升8.121/5.501GB，证实旧原生资源确有释放，不支持两个完整native session并存的说法。失败前最后GC后Java heapUsed约1.783GB、heap committed约2.967GB；不能把进程private总量都归为Java活对象。16:16:04～12 UTC分配抽样主要包含MeshConverter数组及MeshAsset.copied不可变副本、RtxptDelta.Selection.variants装箱；采样权重不是驻留量，不能直接相加解释峰值。

补取原始JFR的jdk.DirectBufferStatistics到jfr-buffer-evidence.csv，未重启采样：16:16:03.335 UTC重建前全部直接buffer容量36,410,172B；16:16:08.622重建中572,911,900B；16:16:13.866失败后2,486,556B。它们是全JVM总量，不能逐块归给PacketPool。源码确认RtxptMemoryResources.PacketPool按幂次allocateDirect，clear仅置null、增长替换同样等Cleaner；存在确定性释放缺口，但不能声称本轮旧pool已有512MiB未释放。更明显的是同一地形重建时全量包容量突增，与512MiB新块相容，原始used/capacity没有逐包记录，不能拿GPU plannedBytes冒充包大小。API拟以显式生命周期、减少全量包过量预留和reset冗余分配修复，待验证。

### 本轮剩余API长尾的父调用链

现有快飞帧身份关联后的原始范围另存api-slow-root-evidence.json，没有重跑客户端：

- seq7953：SUBMIT74.0488ms→FRAME69.0968→SPARSE_UPLOAD67.886（550016B/155项）→STAGING_ACQUIRE34.8331（9984B）→STAGING_ALLOCATE34.7807（1MiB）。D3D12 createChunk里的CreateCommittedResource是被计时调用，不能把67.886与34.7807相加，也不能把等待全叫CPU计算。与旧6386的1024B纹理/64KiB分配是不同现场。
- seq8259：SPARSE_REGIONS45.1786ms，self34.3389ms，线程CPU self31.25ms（Windows量化），区域维护确有真实CPU大头。当前UpdateRoot已经复用纯bounds refit的成员表，只有topologyEpoch命中才Members；后续应定位快飞新增/删除源带来的拓扑传播、Coverage和PublishCell，不把已有成员复用当未修。
- seq8317：IMPORT21.9569ms/self18.7974ms；FRAME内RESOURCE_INDEX30.5903ms/self14.4123ms/6354项。UploadChangedAttributes已按HostDelta处理且空闲区已邻接合并，剩余不能笼统叫“每帧全表排序”。缓冲扩容、属性PackVertices、映射/上传等仍在，需要按子范围下钻。

静态暂存池条件：UploadManager先用当前页，再扫描version==0或submitted且完成版本满足的足够大页，否则createChunk；这里只读lastCompletedInstance缓存，commandlist打开及GC会刷新。RetireExcess从池开头逐个转交fence退休，保持每池4MiB，不区分已完成可复用页与在途页。它是否解释seq7953的具体miss，当前scope没有页身份/可复用容量证据，尚不能确认；下一步针对miss原因和页生命周期，而不是绕过fence复用或增加无限缓存。

API下一批已落三条低峰值路径，尚待正式交付：大包>1MiB按64KiB对齐；同步resourcesMemory成功、Borrow退出后在sparseLighting前显式释放full rebuild包；reset不预留无用dirty日志、BuildLightTreeInto复用目标vector。JDK25 Arena内存不计入旧DirectBufferStatistics池，必须结合新ResourcePacketMemory事件和进程提交判断，不能把直接buffer指标变小冒充总内存收益。新包生命周期与受影响CPU检查、27376源四次bulk节点地址复用、独立覆盖oracle已通过；真实JNI检查/发布/主线人工验收仍待完成。用户指定下一次客户端显示窗口、窗口化且由用户操作，不能先隐藏快飞替代；这不构成本批性能已完成的结论。

新失败触发于ComplexTerrainBenchmark.measureMotion：快飞结束收敛4410 meshes后，截图RT、disabled=true关闭渲染器、截图原生，再disabled=false重建同一地形。run.log先有旧Streamline shutdown=0，00:16:06打开新renderer，00:16:11在RtxptNative.sparseLighting→RtxptRenderer.submitFrame:667→TerrainRenderer.submitCurrent:252抛IllegalStateException: bad allocation；随后诊断读取closed只属于附带失败。测试等待ACTIVE超时，最终exit1。它与旧空命令句柄读0的原生访问违规是不同故障，不能宣称旧闪退复发。

进程采样build/renderer-audit/mainline-hotpath-clean-flight.processes.csv记录Job提交峰9,504,124,928B；Invoke-BoundedBuild.ps1实际以(memoryLimitGB-0.5)*1e9设Job限制，即MemoryLimitGB=10时9.5e9B。客户端PID37020在elapsed135.646s采样private约8.12GB/working set约5.50GB，末期6.14/4.36GB是回落值。这里提交量用于调查分配失败，用户的“内存”仍指working set。不得提高限制掩盖失败。API静态核对表明sparseLighting此入口在CPU事务容器构建/应用阶段，GPU资源分配在后续上传，因此现有证据不支持GPU OOM；CPU具体失败容器与重建峰值来源仍待定位，不预判泄漏。

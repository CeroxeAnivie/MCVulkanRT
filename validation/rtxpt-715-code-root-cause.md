# 7.1.5 卡慢的代码根因与责任

2026-11-05。这里补的是代码与调用栈因果，不把“AS慢／上传慢”当根因。本轮没有修改只读API工程，也没有把诊断扰动运行混进收益表。新的完整API执行入口为 [rtxpt-715-code-root-api-handoff.md](rtxpt-715-code-root-api-handoff.md)，早先的交接保留为历史。

## 结论与责任

|问题|具体原因|负责方|证实到哪一层|
|---|---|---|---|
|移动偶发几十至两百毫秒卡顿|同步资源提交中，对新网格逐个创建顶点、索引和BLAS的独立 committed GPU allocation；驱动内存创建直接挡住MC渲染线程|API资源执行／分配策略；D3D12和驱动执行这些调用|v5同请求细分＋匹配发布PDB的原生栈，已到 `CreateCommittedResource3 → NtGdiDdDDICreateAllocation`|
|已有池却仍频繁分配|buffer要求两个尺寸同时精确相等；BLAS要求完整几何计数相等；池仅64项，池满不换掉不适用项；每退休代只回收前8mesh，剩余被放弃|API|代码确定；移动session扣首submit后1645次build、1639次新分配，仅6次BLAS池命中；不能把回收上限单独当全部卡顿的唯一原因|
|导入仍有数毫秒CPU成本|MC未提供法线，Java导出展开三角形角点；native再逐顶点转换、遍历三角形生成切线并打包|MC缺属性与API无条件兜底共同放大|MC/API代码＋native导入scope内 `vectorToSnorm8<4>` 栈；已确认当前MC材质不设置normal texture|
|索引仍有约4ms尾部|数量／结构变化走全实例、全geometry的dense索引核对，重建字符串并hash；写入虽局部，CPU扫描仍是全量|API|native `UploadAttributes` 栈与实际循环；没有把所有RESOURCE_INDEX都混为同一函数|
|稳定场景仍约110～122FPS|1280×800每帧重新primary trace、命中后直接光＋两次一跳GI及其源／阴影查询，再执行真实RR；dispatch和RR合计占光照GPU约90%～96%|API光照执行与真实RR成本|已定位生产shader与RR调用、同帧GPU区间；融合kernel内各遍历／阴影的独立占比和RR内部网络仍未测到，不能编造某条指令为唯一GPU根因|
|DEEP诊断丢8361行|MC的256项共用队列，消费者空闲睡100ms，生产者入队不唤醒；每帧CPU及多条GPU结果共用容量，writer还负责flight与报告|MC诊断|有界队列满时的明确丢弃代码；不归为API monitor漏读，后者本轮注册后missed=0|

## 1. 干净测试的最慢请求究竟做了什么

输入为 `run-client/clientGameTest/diagnostics/render-cost/20261105-154407`，SUMMARY初始GPU=0%，驱动621.01。使用相同session、sequence、revision、thread及scope去重关联，父子包含耗时不相加。

|请求|MC实际事务|API主要耗时|判定|
|---|---|---|---|
|session2／sequence1153／revision542|reset=false，18 mesh＋18 instance＋3 texture，无删除|submit211.058ms；18次BLAS_ALLOCATE共167.92ms；buffer分配共9.54ms；该请求全部RESOURCE_RETIREMENT约0.35ms|这次主要是BLAS的CPU创建，不是GPU build时间，也不是同步析构再次卡35ms|
|session2／sequence1226／revision580|reset=false，11 mesh＋11 instance，无texture／删除|submit约136.58ms；buffer分配三项60.2708／39.7504／17.4760ms，分别仅35328／56832／11736字节|UPLOAD父scope的122.6173ms不能解释成拷贝带宽；大头是很小资源的创建|

1153的18个网格在 `ApplyMemoryResources` 的RESOURCE_PLAN均为Inflow；BLAS分配reason=1025，即Inflow|CapacityGrowth，没有PoolHit。这是API资源名表里真实新ID，并非同一个网格被每帧无差别重建。MC端 `MinecraftScene.java:80–119` 仅在sections列表变化时同步，按位置／层保留renderer ID，`sameContent`未变不上传。该证据能排除这两次由MC全场reset造成的重复构建；不能据此保证所有捕获路径永不产生多余变化。

整个移动session扣除首次submit后（含正式窗口前warmup）为1645次BLAS_BUILD、0次REFIT、1639次BLAS_ALLOCATE、6次执行池命中；新建率99.64%。其中mesh计划Inflow1604、Topology41。主要输入是地形流入，不应为了让refit计数好看把不同拓扑硬做refit。1153的pressure采样仍保留约6.11MB mesh池、6.55MB BLAS池，pending releases=0；“池有字节”不等于尺寸和拓扑兼容。

## 2. 原生栈把分配拆到了D3D12调用

只补了一段隐藏motionProbe原生栈＋独立JFR，第二次有效采样的客户端PID20276、渲染线程TID38020。游戏测试完成，Job峰值8.338GB，exit0。首次尝试因JFR目录未创建启动失败；修目录后的第一次运动运行完成，但Windows线程名没有跟随Java线程名，未取得PC；随后改用jcmd的native TID定位，第二次取得5955个样本。没有继续重跑三模式性能。

发布PDB与DLL记录一致：GUID bytes `42b75afe1d929142be32e164448828b6`、age227。符号只从本机API SDK及Agility SDK读取，没有联网补符号。WPR启动曾被系统profile policy拒绝，未调整系统策略，改用同权限进程采样。

按同线程、同QPC时间区间匹配到：

|有效诊断运行中的scope|墙钟／样本|实际栈|邻近GC|
|---|---|---|---|
|sequence349 rev148 BLAS_ALLOCATE|30.4416ms／2个样本|`Device::createAccelStruct` → `Device::createBuffer` → `CDevice::CreateCommittedResource3` → `NtGdiDdDDICreateAllocation`|±2ms容差内无|
|sequence1132 rev626 BUFFER_ALLOCATE|36.8994ms／2个样本|`ApplyMemoryResources` → `Device::createBuffer` → 同上驱动内存创建链|±2ms容差内无|
|同请求另一BUFFER_ALLOCATE|31.4446ms／2个样本|同上|±2ms容差内无|
|sequence969 rev521 IMPORT|7.8704ms／1个样本|`ApplyMemoryResources:158` → `vectorToSnorm8<4>`，位于切线生成／打包循环|±2ms容差内无|
|sequence1202 rev681 RESOURCE_INDEX|3.1131ms／1个样本|`RtrNativeLightingPass::UploadAttributes:434`，geometry字符串／索引循环|±2ms容差内无|

全部配对中，buffer allocation有58个scope取得原生样本，BLAS allocation有15个；主要看到CommittedResource创建，另有1个样本落在 `Buffer::getMemoryRequirements → GetResourceAllocationInfo2`。因此不能把包含这两种调用的BLAS_ALLOCATE一概猜为prebuild查询慢。

采样会短暂停线程，暂停P50=0.6666ms、P95=1.8086ms、最大32.247ms，合计4.573s；以上时间只用于定位，不能算性能收益。211ms历史请求没有当时的原生PC，原生采样证实的是相同分配路径的复现，不能伪称后来采到了历史那一次。JFR全程有200个GC pause、最大37.6708ms，所以其他慢帧仍可能含GC；表中三次分配的邻近窗口没有GC，不能将这几次推给JVM。

NVIDIA私有符号只有最近导出名，不能根据 `NVAPI_*`／`NVENCODEAPI_*` 的显示名推断调用了某项功能。已证实阻塞位于GPU内存分配系统调用；内核内部究竟是页提交、驻留、锁还是清零，需要内核调度／驱动证据，当前没有这部分。API应先消除渲染线程上逐资源committed分配这个可控根因，无需等到猜出驱动私有函数才行动。

## 3. 具体代码与可执行修法

API根目录为 `<local-root>/code/APIs/RTRendererAPI`，以下均为只读审核位置。

### A. 分配与池：API负责

- `renderer-rtxpt/src/main/cpp/rtxpt_memory_resources.inl:38`：vertexBytes和indexBytes必须同时精确相等；未命中在50／53行各createBuffer。没有容量分桶／best-fit，也没有在当前路径显式设置virtual并绑定共享heap。
- `renderer-rtxpt/src/main/cpp/rtxpt_retained_scene.inl:651`：BLAS池通过 `CompatibleBlas` 搜索；655–657行createAccelStruct后再查memory requirements。
- 同文件314行 `CompatibleBlas` 同时用于池复用及clone/refit，要求vertexCount、indexCount、geometry数等相等。**不能直接放宽这一个共同函数**，否则可能用不兼容拓扑做refit。存储容量复用与更新兼容必须分别判断，build仍遵守D3D12要求。
- 同文件326行：两个池各64项／64MiB，只在空位与字节许可时插入；没有不适用尺寸淘汰策略。350–378行每代 `recycleBudget=8` 后立即 `recycled=true` 并整代转后台，剩余mesh不会下一轮再入池。这个上限应变成可续跑cursor，或让后台保留可复用存储并异步交回，而非把“每帧有界”实现为“永久放弃剩余项”。
- `build/rtxpt-sdk/External/Donut/nvrhi/src/d3d12/d3d12-raytracing.cpp:882–911`：createAccelStruct查询prebuild后，为每个BLAS创建dataBuffer；`d3d12-buffer.cpp:151` 的CreateCommittedResource3分配独立heap/resource。`d3d12-buffer.cpp:336–345` 的memory requirements又调用GetResourceAllocationInfo2／旧接口。

修法应覆盖三类：有界heap／arena／placed-resource与容量分桶复用；池中不适用项的预算内淘汰和完整退休回收；后台预备资源与明确的defer／原子发布。缓存已知allocation info，分开测create、prebuild和allocation-info。尺寸复用不得改坏refit规则、descriptor范围、graphics／compute reader寿命。单纯把8改成更大值仍会在下一种批次复发，也不会消除首次真实流入的分配成本。

### B. 法线、切线与复制：MC和API分别负责

MC `src/main/java/top/ceroxe/mcvulkanrt/renderer/MeshConverter.java:44–73` 构造positions／UV／lightmap／colors／indices，build时没有normals／tangents。API `renderer-rtxpt/src/main/java/top/ceroxe/rt/renderer/rtxpt/RtxptScene.java:284–311` 见缺normal就为每三角形复制3个角点并生成平面法线；普通四边形4顶点因此变6顶点，顶点部分增加50%。这只是数据量推导，不是已测FPS收益。

native `rtxpt_memory_resources.inl:127–160` 再拷贝向量、累积bounds；tangent为空时，无论material是否用normal texture，都分配tangent／bitangent数组，遍历所有三角形，再归一化和snorm打包。当前MC材质只接base texture，没有normal texture；`RtrNativeLighting.hlsl:134` 仅在UseNormalTexture时读取tangent。当前场景生成切线没有被该分支消费。

MC修法：优先在原生quad／模型捕获处保留已有法线；BLOCK无该属性时，对不可变网格按实际三角形语义计算一次并缓存，平面quad保留索引共享，非共面／硬边正确拆点，保留绕序、UV、alpha和lightmap。不能给全部共享点硬塞一个平均normal来节省顶点。API修法：按实际材质依赖生成缺失切线；没有normal map的受影响geometry不做切线构造与无用传输，仍保持通用API的normal-map正确性。两边分别验收，不要求API理解MC的方块。

### C. metadata索引：API负责

`rtxpt_native_lighting.h:389` 在instance／geometry数量改变时置metadataDirty；412–449行扫描全部instance与geometry，构造 `meshName + ':' + geometryIndex` 字符串、查hash表、扫旧索引。451行后虽然只上传变更range，但这不能消除前面的全量CPU遍历。原生栈在434行附近反复命中该循环。

修法是让scene变更计划携带插入／删除／dense index迁移清单，普通增量更新只处理受影响记录；全局重排／扩容才执行可解释的一次迁移，稳定geometry key避免重复字符串构造。保留719／977／4096规模访问数验收，不能把本轮4ms直接推成N²，也不能因上传字节少就声称CPU已局部化。

### D. GPU预算：API负责，当前仅关闭了调用级定位

真实RR生产入口是 `RtrNativeLightingReconstruct.hlsl:25–50`，每个光照像素重新trace并写guides；`RtrNativeLighting.hlsl:507–520` 的GI2为每个有效receiver再发两条确定性一跳射线，bounce命中调用RtrIncident，继而源遍历与阴影查询。源循环在388–465行，shadow RayQuery在221行；不是MC重复执行了一遍完整beauty。`rtxpt_native_lighting.h:557–604` 记录生产dispatch，`rtxpt_native_rr.h:127–137` 调真实slEvaluateFeature，之后还有resolve。

干净DEEP谷地光照GPU P50/P95=6.3451／8.0164ms；移动7.2739／9.9438ms；山脊6.7768／7.8980ms。同帧dispatch占52.1%～55.0%、真实RR占35.7%～44.1%。仅光照区间已经吃掉180FPS的5.56ms整帧预算，所以只修CPU allocation不会直接得到180FPS。这里没有测到融合shader内部哪类source／shadow最贵，也没有证明寄存器、带宽或RR某层网络是唯一底层瓶颈；后续优化需要生产等价的GPU profile与固定输入对照。不能靠降GI语义、关真实RR或复用旧信号代签4ms。

### E. 诊断丢行：MC负责

`RenderCosts.java:37` 的CAPACITY=256；224–252行GPU及帧行入队仅推进written，没有unpark。306行writer队列空时park100ms，297–303行同一writer还先做协议／CPU flight；324–326行同步刷新多CSV与报告。高帧率原版对照每帧不止一行，256项不足以覆盖睡眠加其他输出的突发量，队满明确dropped++。这解释MC诊断为何会丢行，不能写成API事件环漏读。

MC应在空→非空时唤醒writer、按事件预算合并GPU结果／降低报告频率、让flight观察与大量CSV输出互不挤占，并记录分类型丢失和高水位；不能无限增大队列或改成渲染线程同步写盘。本轮独立FrameProbe收益窗与API monitor记录继续可用，但MC全链路排名不能声称完全无损。

## 4. 7.1.4旧热点与收益没有混淆

|场景|7.1.4 DEEP FPS|7.1.5干净DEEP|收益|
|---|---:|---:|---:|
|谷地|104.69|110.76|+5.80%|
|移动236格|72.57|89.88|+23.86%|
|山脊|120.22|122.07|+1.54%|

旧同步退休最大34.8667ms → 新DEEP0.3048／SUMMARY0.3412ms，这项在本路径已收敛。旧AS最大71.1017ms → 新DEEP13.0919ms，但SUMMARY仍171.938ms；上传SUMMARY仍122.6173ms。因此退休改善成立，移动分配长尾未解决，不能挑DEEP一次较低值宣称AS整体修好。7.1.4与7.1.5是同配置历史对照，未做同期ABBA。三模式所有窗口见 [clean性能报告](rtxpt-715-clean-performance.md)。

## 5. 证据与复核

- `validation/rtxpt-715-audit-evidence/code-root-cause.json`：两次干净请求的完整stage／资源／reason，原生scope→PC样本及GC邻近检查，输入SHA256。
- `validation/rtxpt-715-audit-evidence/analyze_code_root.py`：关联分析器；显式过滤TID38020和采样时间，排除临时目录里第一次运行遗留的`.2`段，不将两次session1混合。
- `build/api-715-root-cause/native-stacks.jsonl`：5955个原生PC栈；`jfr-compact.csv` 为JFR流式摘要；原始 `run-client/clientGameTest/diagnostics/render-cost/715-root-cause/external-root.jfr` 保留。
- `tools/NativeStackSampler.cs`、`Sample-715Native.ps1`、`SummarizeRootJfr.java`：采样与JFR精简工具。`Invoke-715RootCause.ps1` 已改为每次唯一RunTag，避免重用目录残留旧轮转段。
- API代码、Maven Local和发布DLL未修改。当前包仍为已通过72项CPU测试及verifyRendererRuntime的 `build/libs/mcvulkanrt-1.0.0.jar`，SHA256 `04e5d5025aaefe96d252ef0fe14c557b92ae36ef000327954d39875f2d58abf8`。本报告找到的分配／属性／诊断问题尚未修复，不把定位当成修复收益。

隐藏功能、完整三模式地形窗口已完成；719／977／4096固定规模36窗、长期资源压力与真实前台全屏仍未完成。本轮没有部署启动器或改玩家存档。

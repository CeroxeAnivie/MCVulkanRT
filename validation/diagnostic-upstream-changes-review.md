# 7.0.0 之后的诊断链与上游边界审计

审计日期：2026-11-07。此报告只读固定 Git 对象，不以正在重接的工作树为证据；没有构建、测试、启动 MC、跑 GPU 或使用 computer use。唯一写入是本报告。

## 一、范围和判断规则

|对象|固定身份|范围|
|---|---|---|
|API 排除基线|`eb38882ce6341f5cc0327ceff92124dfd71982a9`，7.0.0|基线本身及此前已有改动不算后续新增|
|API 审计终点|`fe0e0af0bb84db571c6f95b9ba02a5bc9185dafb`|只审计 `BASE..END` 的诊断相关变化，并检查终点接线|
|MC 审计终点|`93222d26fd0e99b03897605929b33aa0f4564c5e`，依赖 7.3.3|有效构建路径为 `src/main`；`src/rtxpt` 是停放的旧完整 beauty 路线|
|NVIDIA 原版参照|RTXPT `303b408ab81790a5051abd7573830b7a4112eb8e`，v1.9.0|只用 `git show`，不读取被补丁修改的 SDK 源文件|
|原版依赖参照|Donut `e50042f4bbd762971cc90431261e967404855b81`；NVRHI `6b96fb03e07539f08327aea76c56d55f1de9d906`|身份来自上述 RTXPT/Donut 的 gitlink，不取当前依赖工作树|

MC 的提交历史没有单独可定位的 7.0.0 接入快照：`058e168d` 的 `gradle.properties` 是 6.0.4，后继 `d556dac2` 已直接是 7.2.0-rc.10，随后为固定终点。不能按日期把中间未提交状态伪装成精确版本。MC 终点接线可以逐行核实；MC 两次大提交中的每一项不能进一步精确归到某个 API 小版本。

用户最终边界是：**所有自有视觉、诊断、兼容、资源修复均独立到桥接层，禁止进入 NVIDIA RTXPT 本体；把自有文件复制进原版源树、再修改其编译项，也属于进入本体，必须外置。** API 自有独立 recorder、计数器、GPU query、JNI、增量协议、字段和格式允许 DIY，不因放在 API 就违规，也不要求全部搬到 MC。下文把 RTXPT 本体、Donut/NVRHI 依赖和 API 自有实现分开列。

状态含义：**已验证问题**表示固定源码可直接确认的问题；**静态风险**表示代码有额外成本或使用约束，尚无本轮运行证据；**历史已修**不再作为终点现存根因；**证据不足**不补性能/画面/稳定性结论。

## 二、先给结论

1. **真实诊断搬运退化已经有修复，不能再套到终点。** 7.3.0 将 CPU event/submission 和 GPU scope 的读取改为真正的 native 增量传输，完整快照仍保留兼容语义。7.3.2 将逐资源 memory census 拆成独立 opt-in；终点默认不在每次资源创建中查 allocation info、建字符串表和抓栈。
2. **`NativeLightingFrameFull` 是队列完整经过时间，不是纯 shader 工作时间。** 开头、结尾由单独 timer command 提交，中间可能含 CPU 发令间隙、队列等待、调度/抢占；它还不覆盖 Java 中先于 `frame()` 的全部资源准备。不能把这个数直接当 GPU busy 或完整 API 提交成本。
3. **为了诊断改过 RTXPT 本体，但要分清引入时间。** GpuProfiler HostToken 注入和光学 trace 改造在排除基线 7.0.0 已存在，不算本轮后续新增。后续新增确有 `SampleCommon/SampleBaseApp.cpp` 初始化内存探针和 rc.10 的 `OmmBaker.cpp` CPU 探针；另有 Donut/NVRHI 的资源、staging、scene growth 探针。
4. **DEEP decomposition 确实改执行路径。** 它是额外显式开关，三段 dispatch、每像素 120B receiver 中间存储、额外常量缓冲和通用 shader 变体，不能拿这些子段相加冒充生产 fused 路径的细分耗时。MC 已明确标注，且不随普通 DEEP 自动开启。
5. **消费方存在确定的旧分析器兼容问题。** 当前 CSV 写 `sequence`/`entered_native_frame`，`Analyze-RtxptDiagnostics.py` 仍读 `submission`/`rendered`；直接给它新 CSV 会缺字段。它是旧 7.0.5 showcase 脚本，不是当前通用分析入口。
6. **没有本轮新运行数据。** 此报告不能给出“诊断占多少 FPS”“已恢复 200 FPS”或闪退已修结论，也不据此否定已记录的真实资源/区域更新热点。

## 三、7.0.0 之后的诊断变化来源

以下归属由相关路径的 `git log`、`git show` 和 `-S` 检查确认，不仅根据提交标题推断。行号均指固定终点。

|版本/提交|已确认的诊断变化|原因与性质|
|---|---|---|
|7.0.1 `de976bb`|新增 `rtxpt_memory_diagnostics.h`；Build 脚本把资源 census、pipeline memory scope、初始化 checkpoint 接入 SDK|用于分清进程/资源内存来源。探针本身额外查询/锁/格式化，是诊断，不是内存优化|
|7.0.5 `b806c65`|新增有界 CPU `rtxpt_diagnostics.h` 和 Java `RtxptDiagnostics`；最初事件宽 12、8192 滚动事件、2048 慢帧保留|把 FRAME/worker/wait/import/upload 等实际调用时间导出，不再只看 submit 总量|
|7.1.0 `ad6d265`|事件宽 16，512 active scope、1024 独立 submission、monitor generation、父子身份和工作分类|看见卡住且尚未结束的调用；区分初次/更新/等待/稳定提交|
|7.1.1 `0a78724`|事件宽 18、独立 thread CPU；新增 `RtrNativeLightingDeep.hlsl`，各 phase 使用不同 CB 地址|细分 CPU 工作与 wall；DEEP 拆分用于观察，但改变调度。不同 CB 修正的是实际 in-flight 别名问题，不能说所有诊断从未影响结果|
|7.1.4 `cb4f314`|`NativeLightingFrameFull`/独立 request fixture 范围；GPU collect 只在确有 pending 时工作等调整|扩大可观察范围，不意味着 full 等于纯 GPU 执行|
|7.1.5 `729f0e9`|事件宽 25，稳定资源身份/不可变 revision/reason/bytes/attempt/level/ordinal；更多资源阶段|把计划、CPU 调用和 GPU build 关联；不是让 API 理解 MC 的光照语义|
|7.1.6 `38158f8`|扩展 runtime/device/scene/lighting 初始化、heap/prebuild/placed bind/pool 阶段枚举|定位资源准备和初始化，记录实际调用边界|
|rc.10 `3a780ba`|事件宽 27、root/native-frame scope ID、两组 65536 事件 capture 和四组慢帧树；锁等待/持锁范围；growth/staging overlays|避免慢帧树只有尾部、混用同序号不同尝试；观察 recorder 自身扰动。overlay 进入了上游源码|
|7.3.0 `65810fa`|CPU v7 nextEvent/nextSubmission/afterTrigger 增量 poll；GPU packed 数值/ordinal 环；旧 snapshot 保留|修复每次重复制、重解码整段历史的诊断开销，没有以降低采样率替代未读事件|
|7.3.1 `81be83d`|增加 memory capacity/live/retired/idle 记录|用于分账；数量/容量不是工作集或 GPU 驻留|
|7.3.2 `e4c7553`|`CensusEnabled()` 独立开关；新增 Attributes reason|把昂贵逐资源 census 与普通 memory phase 摘要分离|
|7.3.3 `0b0b0e4`|增加 MappedBatch reason 等与批量上传相关的诊断标签|随业务路径提供原因标识，不能把标签新增算成算法收益|

**排除项**：基线已经有 `rtxpt_gpu_profile.h` 的 D3D12 timestamp/readback/fence 导出；Build 脚本已经往 `GpuProfiler.cpp` 注入 HostToken/生命周期；`OpticalTransportTrace`、`OpticalWorkTrace`、`RtrLateOpticalTrace` 和光学 branch seed control 亦已存在。它们与“当前是否允许改本体”有关，但不是 7.0.0 之后才引入。`RtrSceneTransportTrace.hlsli` 在本次两端间无文件内容差异。

## 四、端到端采集和消费链

|层|固定源码入口|实际记录/执行|边界及责任|
|---|---|---|---|
|MC 帧与场景|`FrameTimingsMixin:22–27`；`RenderCosts:194–210,225–289`；各 RenderCost Mixin|summary 默认每16帧、DEEP每帧；CPU inclusive/self、帧 thread CPU、场景变化、API owner 工作/等待|MC 捕获/合成/限速/玩家设置/场景语义由 MC 负责。self 只扣已测子段，未展开部分仍留在父段|
|HUD|`StatusHud:38–57,88`；`RenderCosts:400–413`|writer 排序的前三个 CPU self 均值；RT GPU 累计均值|HUD 是消费方显示，不是实时全链路所有 CPU/GPU 排名；累计 GPU 均值不能贴作当前帧 shader 时间|
|MC 异步队列|`RenderCosts:34,88–94,135–144,292–393`|预分配256行环，native snapshot 最多4条；空→非空唤醒；分类丢失/高水位；writer 文件输出|生产者没有同步文件写入；队列满明确 drop，不能称所有帧全覆盖；owner/渲染线程的证据分开|
|独立 flight|`RenderCosts:314–334`；`NativeFlightRecorder:26–44`；`ProtocolFlightRecorder`|每100ms独立 CPU/protocol 观察，不等普通CSV队列；active/incomplete、missed与poll耗时|active scope 不是已完成时长，不能混入完成分位数；独立 reader 有独立 cursor，重复采集链本身仍有成本|
|JFR|`CostRecording:20–56,59–105`|DEEP启动，64MiB/10min滚动；20ms执行/native采样、100/s allocation抽样；可选native memory|分配抽样权重是累计分配估计，不是驻留；采样/状态遍历有扰动，不能算免费或当优化|
|API Java/JNI|`RtxptRenderer:519–611,614–703,932–944`；`RtxptDiagnostics:319–347`；JNI:2040–2107|提交验证/转换/资源/灯光/frame/收尾；CPU多reader增量poll；GPU owner线程packed poll|API 自有计量允许保留；CPU monitor可跨线程，GPU/renderer getter仍是owner契约；不得把所有getter移到后台直接调用|
|native CPU|`rtxpt_diagnostics.h:27–68,249–327,330–415`|wall、同线程 child/self、thread CPU、工作数、资源/attempt/root/nativeFrame身份；滚动/慢组/active计数|只有测到的子段才能扣除；并行worker不扣到另线程self；线程CPU与wall不是同一量|
|native GPU|`rtxpt_gpu_profile.h:70–91,132–250`；JNI:783–822,1029–1070|graphics/compute分队列，8slot×512zone，fence完成后Map；4096数值scope环和丢失计数|只poll，不等待未完成query；同队列span可含空泡/抢占。跨队列时间没有统一时钟校准，不能直接相减或把scope求和当帧长|
|业务计数|`rtxpt_native_lighting.h:60–75,625–688`；`NativeDiagnosticWriter:75–87`|ray/source/spatial/AS/上传/arena等计数，work readback关联sequence/revision|计数描述工作量；它不是阶段时间，也不是任务管理器内存。原子计数与回读是DEEP额外工作|
|CSV/报告|`NativeDiagnosticWriter:53–105`；`RotatingCsv`；`RenderCosts:395–414`|事件自身身份不被poll的host_sequence替代；输出完成/未完成、覆盖/缺口、分位数和重叠声明|格式与分析是消费职责；可留API通用格式，也可MC专用格式，不要求统一搬家|

## 五、计时含义：哪些能相加，哪些不能

### 5.1 CPU 工作、等待和父子

`Scope` 在入/出时分别读 steady wall 和 thread CPU；`event[7]` 为 wall self，`event[17]` 为已知 thread CPU self。同线程父子通过 parentScopeId 扣除；worker 的 batch 链用于关联，**不把并行线程时长从 caller self 再扣一次**（header:193–197,330–375）。这部分设计有明确实码，不应因存在自研 recorder 就判错。

但 wall self 仍可含未展开的锁/驱动/调度等待；`wall-threadCPU` 只能作为未在该线程执行的时间线索，不能自动命名成某个精确等待原因。显式 `TaskWait`/`PoolWait`、MC `API_JOIN`/`GPU_WAIT` 和 park/spin 证据应分别读取。`DiagnosticMutexWait/Hold` 是重叠归因记录，不是额外阶段，不能再加到父范围。

Java `SubmitStage` 回填的是 wall duration，thread CPU 填 unknown，不为这些回填子段增加 `cpuChildren`（header:407–414）。`BeginSubmit` 会按 elapsed 把 wall 起点向前补齐，但 thread CPU 从 Scope 真正建立时起算（379–385）。因此，尤其初始化时，SUBMIT 的 thread CPU 不是全部 Java前置工作与native工作的完整CPU总账；不能把其CPU self称为所有已列Java子段都已精确扣除。

### 5.2 完整 GPU scope 的准确口径

`beginGpuSample()` 在 `beforeRender` 末尾提交一个只有开始 query/scope 的 timer list；`endGpuSample()` 在 `afterRender` 发布/共享输出之后才重新 open、写结束 query、提交（JNI:797–822,1029–1070）。所以：

- `NativeLightingFrameFull` 覆盖两个 GPU timestamp 之间的队列经过时间，包含其间到达同队列的命令；GPU追上CPU时还会把CPU录制/提交间隙量进去。不是GPU利用率，也不是纯执行单元busy。
- 它包含 frame内的AS/scene/dispatch及输出发布相应队列工作，但**Java先执行的资源memory导入、灯光patch、sparse更新等在 `renderFrame()` 之前**（RtxptRenderer:614–679）；不能说它覆盖整个submit的资源准备/提交。
- `NativeLightingRequestFull` 只有显式 `RTR_RTXPT_BENCHMARK_TIMING=1` fixture 的 `beginBenchmarkGpuRequest()` 才开始；不能把这个测试专用区间当MC每帧默认都有。
- `NativeLightingDispatch` 等内部单list的子scope更接近相应命令段，但仍是elapsed span；驱动内部、shader内的source遍历/遮挡不能由外侧单个submit或scope自动展开。
- `getTimerQueryTime()` 与raw timestamp export是两套测量途径；原版NVRHI timer契约在 `nvrhi.h:3662–3675,3848–3852`，原版RTXPT自身也允许同队列zone跨 close/execute/open。跨list本身不是bug；**把口径说成纯GPU工作才是错误解读**。

MC `RenderCosts:400–413` 已明确写出inclusive重叠、CPU含wait、GPU不与CPU相加、生产RR未展开、decomposition改调度、累计GPU非当前帧；这里是已有正确说明，不能伪称代码完全没有披露。

## 六、诊断会不会改输出或默认算法

|项目|已确认行为|判断|
|---|---|---|
|普通CPU Scope/packed poll|包住现有调用，或读取有界事件；不替换渲染公式|API自有实现允许保留；锁/时钟/复制有真实成本，不能从静态代码推单项FPS损失|
|DEEP work统计|只在DEEP且请求开启生效；shader wave汇总/原子写，额外48B copy/query和poll|测量的是加了计数的执行，不等于OFF成本；SUMMARY不启用ray原子|
|DEEP decomposition|三段dispatch、120B/像素receiver存储、不同CB；`deepPipeline`用默认通用宏，生产路径按group/analytic/max/channel等选变体|确定改变调度、内存流量及所用变体；共用库函数不等于已经证明逐bit输出/性能等价|
|MC decomposition门控|`TerrainRenderer:117–121`：DEEP + reconstruction NONE + `mcvulkanrt.nativeLightingDeepDispatch=true`|默认不开，不应将所有DEEP运行都指认为拆分shader；F9也不能因此偷偷关RR|
|phase CB|每phase单独地址（native lighting:647–657）|历史真实修复；旧同CB写后phase值会影响in-flight执行，不能把旧拆分结果当可靠基线|
|光学trace/seed/replay|排除基线已存在；trace/work默认0，非零seed必须显式trace；`RtrLateOpticalTrace`改async prefix/读回时序，replay cache默认1|属于基线继承、旧beauty路线，非本轮后续新增；“调试”名称不保证不改算法。不能据此归因当前direct-only退化|
|DEEP像素上下文|普通main调用`RtrSetSourcePixel`，deep没有；但deep默认`RTR_MAX_COMPOSITION=0`/group32/work1，`RTR_SOURCE_HISTORY`编译关闭|已检查宏门控，**不能把该差异直接报成现存像素缓存错误**。若将来给deep加history变体，必须一并补上下文并验证|

API endpoint 的 active nativeLighting 路径直接调用 API自己的 `nativeLighting.Dispatch()`，并不等于全beauty `AdvancedPathTracer::Render`。报告只核实诊断边界，不替代并行的shader/上游算法审计。

## 七、进入本体的诊断点，以及不侵入的替代方式

|位置与固定证据|后7.0.0归属|是否进入上游源码|处理边界|
|---|---|---|---|
|Build:459–490，`Rtxpt/SampleCommon/GpuProfiler.cpp` HostToken、Begin/End、Init/Shutdown/AfterPresent注入|基线已有，排除新增|是，RTXPT本体|按当前不改本体要求需由主线定迁移；API自有query可保留，不能因排除历史范围就当符合新边界|
|Build:282–291，`Rtxpt/SampleCommon/SampleBaseApp.cpp` include和init.device/init.scene checkpoint|`de976bb`新增|是，RTXPT本体|把API可见的初始化/帧边界记录放在API wrapper或原版callbacks；取不到的内部细阶段明确未展开|
|growth patch:98–121，`Rtxpt/OpacityMicroMap/OmmBaker.cpp` refresh/resize scopes|`3a780ba`新增|是，RTXPT本体|不能为观察继续改该文件；可通过原版Profiler/外部采样看内部，API仅记录外侧调用|
|Build:194–278，NVRHI资源create/release、pipeline memory Scope、Donut Streamline资源census|`de976bb`及后续安全门控|是，Donut/NVRHI依赖本体，单独列|不与RTXPT renderer源码混称；若主线也要求依赖原样，应移到API自己的创建/释放封装或外部工具。不能保留注入再称全原版|
|growth patch:1–94，Donut Scene CPU rows/material/mesh；NVRHI committed/postCreate|`3a780ba`新增|是，依赖本体|用于说明真实CPU扩容/资源创建，无静态证据表明它替换算法；仍然是为诊断改了上游，不能靠“只是Scope”隐去|
|staging patch:1–92，NVRHI upload allocate/map/acquire/copy/barrier/record|`3a780ba`新增|是，依赖本体|包住实际原调用；粒度有用但采集侵入。不能拿其存在就断言是崩溃根因|
|ShaderDebug/PathTracer trace注入、Sample debug关闭时序|基线已有，非本轮新增|是，RTXPT本体|官方ShaderDebug可供API自有shader按公开绑定方式使用，不等于允许patch原版PathTracer；新边界下由主线恢复原样|
|`rtxpt_diagnostics.h`、GPU recorder、JNI、Java monitor、MC writer/HUD/JFR|API/消费方自有|否，文件自有部分|允许保留、优化和重构；其中业务算法是否进入本体要看调用点，不能仅凭文件名判断|

### 原版真正提供什么

- RTXPT `GpuProfiler.h:18–35,37–61` 提供 Begin/End、Scope、BeginFrameZone、AfterPresent、FrameNumber；它们仍发NVRHI marker。原版 `GpuProfiler.cpp:85–101,550–638` 管理分队列timestamp/resolve/fence并发给Tracy。
- **没有在该公开头发现CSV sink、结果快照或observer callback。** 不能虚构“挂一个官方导出回调”就获得全部内部zone。内部既有marker/Tracy可直接供原版工具观察；API若需要数值导出，可在公开调用边界用自己的query，但不宣称已覆盖全部内部。
- Donut原版 `DeviceManager.h:419–426` 和 `.cpp:717–726` 有 before/afterRender、before/afterPresent等callbacks。API可在外层组合这些现有callback并保留原callback，不需要为了整段计时patch RTXPT。
- NVRHI原版 `nvrhi.h:3662–3690,3848–3852` 和 `utils.h:129–144` 有timer/poll/marker/ScopedMarker；这是API薄计量可复用的公开能力。
- 原版自己已有 `bvh::BlasPool::GetStats()`，见Sample.cpp:1437；已有对象边界可访问时可复用，不能为读取又改本体暴露MC专用接口。它不是完整进程内存统计，也不是现成JVM导出。
- 原版 `ShaderDebug.h:25–34` 说明给调用方render pass加入buffer/layout/binding；它是shader调试输出入口，不是通用精确shader阶段计时。
- `Docs/intro-sample.md:16,59–65` 自称学习路径、清晰优先，不是生产集成性能指南。本文只把接口和实现当确有支持的证据；没有发现官方文档推荐本项目这套CSV/JFR协议、receiver decomposition或宏观架构，不把DIY标为官方推荐。

## 八、OFF、丢样和诊断自身成本

### 固定终点已经有的控制

- MC在完整帧边界应用开关，关闭JFR/GL并让writer排空已入队数据；`finish()`最多join5秒，仍活着时不复用环（RenderCosts:189–223,305–334）。OFF不是禁止必要收尾。
- API `Configure(0)` 一次性把active scope标为Truncated、结束旧epoch；旧析构不再读clock/记录。`RtrDiagnostics:200–226` 有完整实现。`EndSubmit` 仍可给已截断的最终样本补failed/cancelled标志，不采新时长（388–405）。
- GPU `Configure` OFF只drain已active/pending的scope，不新开query；Collect检查fence完成后才Map，shutdown才允许等待（profile:70–91,189–250,252–270）。work readback同样先poll已在途，OFF不再创建新copy/query（native lighting:60–75）。
- 正常CPU环8192、active512、submission1024；GPU8slot×512zone、completed4096；每类覆盖/dropped/pending/ordinal/missed有字段。慢树最多四组，每组65536，丢子树及覆盖显式标记。不能因结构有计数就宣称实测丢样为零。

### 历史已经确认并修复的开销

`65810fa` 的 `docs/quality/incremental-diagnostic-transport.md` 记录同进程冻结8192 CPU/4096 GPU历史对照，未重跑旧整包：GPU旧CSV读取分配6,068,328 B/read，完整packed为1,000,696，idle poll为1,200；均值7.420766ms→0.638284ms/0.005153ms。这是读取微测，不是MC帧率、驻留或当前总收益。

MC `validation/manual-crash-diagnostics.md` 记录JFR诊断调用栈累计分配抽样24,964,639,352B/32.19%，且明确不是常驻24.96GB；旧JNI实际重放8192/1024、旧GPU锁内CSV再split是历史代码根因。固定终点的CPU poll只复制未读ordinal，GPU环存数值且packed poll只给未读scope，MC行缓冲也已复用，不能继续把历史实现当尚未修。

`e4c7553` 的census拆分经diff确认：`Created/Released`一开始检查 `CensusEnabled()`；未显式开 `RTR_RTXPT_MEMORY_RESOURCE_CENSUS=1` 时，不走逐资源AllocationInfo/GetHeapProperties/map/抓栈。普通memory phase若显式启用仍会读进程/预算、统计容量；它不是完全零开销。

### 仍需诚实标注的静态风险

- SUMMARY/DEEP的native Scope仍有全局mutex、clock、GetThreadTimes和live槽扫描；慢帧trigger会在锁内保留capture。终点有分片snapshot和mutex wait/hold记录，说明已减少读锁长持有，但不是证明任意规模都低成本。
- API GPU采样增加timestamp/resolve/fence/readback，外层full timer还增加单独command提交；DEEP work增加原子与copy/query。没有同条件OFF/SUMMARY/DEEP运行就不能归出单项FPS。
- `RtrAsyncOutput`是2048×512B有界队列，文件写在worker；producer仍取mutex和格式化，满队列drop；“异步”不表示零锁/零CPU。
- MC普通writer和独立flight分别持有monitor，按不同采样率消费同一native事件流是有意的双证据链；增量协议消掉旧历史重解码，不意味着两位reader合计成本为零。
- JFR state每秒仍会遍历MC terrain统计；仅DEEP门控。它是诊断工作，不得当正式帧的业务量或优化收益。

## 九、消费方明确问题与文档缺口

|状态|问题|固定证据与影响|
|---|---|---|
|已验证问题|旧分析器与当前CSV列不兼容|`tools/Analyze-RtxptDiagnostics.py:44,46`读`rendered`、`submission`；`NativeDiagnosticWriter:44`写`sequence`、`entered_native_frame`。同终点直接输入不兼容，先缺字段，不能静默映射|
|已验证问题|旧分析器仅识别`Frame` GPU范围|同脚本:76–89只用`name == Frame`为GPU分母；native direct路径还使用`NativeLightingFrameFull`/`NativeLightingDispatch`。即使补字段，也不能不检查范围名就当当前通用排名器|
|已验证问题|诊断文档保留容量已过时|`docs/rtxpt-diagnostics.md:21`仍说最新慢submission保留2048；终点header:42–61为两capture/四slow group各65536。它不是实际代码仍只留2048，也不能据旧文档验证完整性|
|静态使用风险|格式轮转、崩溃尾行与未完成样本|消费者必须验证列数/数字/flags/身份。只可显式排除并披露文件最后截断记录，不能吞中段坏行；active/truncated/failed/deferred要按用途分开|
|证据不足|诊断已关闭所有路径的本轮运行证明|有源码门控和历史native/MC通过记录，但本轮未运行，不把旧自测等价于重接后的新运行验证|

`RenderCosts:395–413` 的当前通用报告已经披露sample stride、drop、scope violation、inclusive overlap、wait、最近2048窗的P50/P95/P99与全段max/stall。HUD只显示其中少量均值；不能把HUD的一行简写视为全部深诊断已展开。

## 十、给主线的可执行迁移边界

1. **保留API自有通用诊断。** 事件schema、独立reader、稳定资源身份、revision/attempt/root/frame、增量JNI、数量与容量统计、有界异步输出和可关闭开关均可继续DIY。MC专有捕获/窗口设置/光照语义保留MC，位置不是唯一判据。
2. **全部自有修复外置，停用写入RTXPT本体的构建步骤。** 当前新增的SampleBaseApp checkpoint、OmmBaker scopes以及继承的Profiler/PathTracer trace注入分别列账；主线恢复原版时不能只恢复文件后又让Build脚本重新打回。Build:771–783把自有header复制进`Rtxpt/Shaders/PathTracer`、1319起把自有lighting文件复制进SDK处理目录的模式同样不符合最终边界，即使不改原文件也必须移到独立桥接工程/编译目标。视觉、兼容、资源修复遵循同一规则。Donut/NVRHI改动按依赖边界另列，不混称RTXPT算法，也不藏在“API-only”名称下。
3. **整段计时挂原版callbacks，内部细段用原版Profiler。** API自有query可测调用和队列边界；没有官方数值导出接口的内部区域标“未展开”。需要更细时用原版Tracy/marker/外部采样，不为补齐表格改核心调度或伪造分段。
4. **把测量口径写入字段/报告。** full range明确队列经过时间，command段与CPU独占/包含/等待分列；资源准备不被FRAME范围覆盖时单列。跨队列、跨线程、不同时间峰值都不能相加冒充一个总量。
5. **decomposition只作为另一个候选实验。** 生产fused与decomposed分开标记；它既增加存储/调度，也可能走不同变体，不能用于代签生产输出/FPS等价。
6. **修消费器时按schema与身份匹配。** 旧showcase脚本保留历史用途或显式升级，不让它假装适配当前日志；继续保留drop/pending/incomplete/truncated和崩溃尾行披露。

这些结论只确定诊断链和源码边界。它们不要求全面清除API自定义功能，不覆盖并行进行的原版重接/资源架构/亮度与闪退修复，也不启动任何客户端。

## 复核方式

使用 `git show COMMIT:path`、`git grep PATTERN COMMIT -- paths`、`git log BASE..END -S PATTERN -- paths` 以及固定两端diff。API、MC、RTXPT、Donut、NVRHI身份见第一节。报告中的行号来自各固定对象，而不是当前工作树；历史测试数字只转述固定提交中的证据文档，并已标明其量纲与适用范围。

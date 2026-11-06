# 7.1.4 实测后 API 修复交接

日期：2026-11-04。本文是本轮实测后新建的独立交接，N01～N09 为下一修复批次的完整范围。实现方直接按本文开发和交付，不需要拼接旧版本需求。旧文件仅保留历史身份，不用旧结论覆盖本轮结果。后续版本号由 API 实现方决定。

## 1. 接手结论

**API 还需要修改。现在主要剩下生产 GPU 光照预算，以及移动时 AS、上传、资源维护的同步长尾。7.1.4 的局部修复有效，不能整体回退；也还没有证据把剩余问题全部归因于驱动。**

稳定 GPU 与移动 CPU 是两条独立约束：只修其中一条，仍无法实现完整地形约 180 FPS。已有记录定位到了实际 API 阶段；个别阶段内究竟是分配、驱动调用、锁、队列还是调度抢占，目前没有对应 native 栈，须在本批实现与测量中查清，不能先写成已证实。旧 49 秒 GL draw 本轮未复现，不作为已确认 API 缺陷下单。

## 2. 目录、基线和已完成工作

|用途|绝对路径|权限与用途|
|---|---|---|
|API 工程|`<local-root>\code\APIs\RTRendererAPI`|由 API 实现方修改；MC 消费方只读|
|API 生产 Java|`<local-root>\code\APIs\RTRendererAPI\renderer-rtxpt\src\main\java\top\ceroxe\rt\renderer\rtxpt`|`RtxptRenderer.java`、`RtxptNative.java`、诊断和公开后端接线|
|API native／shader|`<local-root>\code\APIs\RTRendererAPI\renderer-rtxpt\src\main\cpp`|`rtxpt_jni.cpp`、`rtxpt_retained_scene.inl`、`rtxpt_resource_reclaimer.h`、`rtxpt_native_lighting.h`、`RtrNativeLighting*.hlsl*`|
|API 公共契约|`<local-root>\code\APIs\RTRendererAPI\renderer-api\src\main\java\top\ceroxe\rt\renderer\api`|保持宿主无关，不引入 MC 类型|
|API 测试|`<local-root>\code\APIs\RTRendererAPI\renderer-rtxpt\src\test\java\top\ceroxe\rt\renderer\rtxpt`|NativeLighting 的 native／stress／matrix／reconstruction／compact／patch 测试；native 协议自检在上述 cpp 目录|
|API 夹具与脚本|`<local-root>\code\APIs\RTRendererAPI\examples\native-lighting-opengl`；`<local-root>\code\APIs\RTRendererAPI\tools`|通用 GL 互操作夹具和 Test-NativeLighting*／Invoke-NativeLightingCost.ps1|
|MC 工程与测试|`<local-root>\code\MCVulkanRT`；其下 `src\main`、`src\test`、`src\gametest`|消费方维护；旧 `src\rtxpt` 停建|
|MC 反编译源码|`<local-root>\scratch\mcvulkanrt-mc-26.2-RT-TEST-cfr`|检查拦截和实际渲染顺序|
|本轮隐藏测试目录|`<local-root>\code\MCVulkanRT\run-client\clientGameTest`|本轮运行和录制所在；不是玩家目录|
|玩家对照目录|`D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST`|不覆盖配置、存档或部署制品|

审查基线：7.1.4，提交 `cb4f314c2d164fec0a954296ef1a40f4d989791a`。MC 使用 Maven Local 的 api/core/nvidia/rtxpt 四模块。发布源码、四模块、内嵌 runtime／DLL／关键 shader 独立身份检查共 16 项通过。最终 DLL SHA-256 为 `53fe20a6218e2ec669a51e7bbb2c1d87a1d381ea3bb30fed13d63c34f5cb8321`；runtime ZIP 为 `ffe1c86efc1c6bfa1b1176af1b2411dc2386f72d49560b126e42e68267927a16`。

已完成：MC 主源码和 gametest 编译、70 项 CPU 测试、最终 DLL 离屏 12 个 fresh 输出、真实 GI RR／raw、局部 refit、coverage 首次必要分类后连续动画零 AS、纹理 patch、跨线程协议 snapshot、OFF；隐藏完整地形静止／移动／山脊、尺寸往返完成。彩灯首场等待失败，修正后独立补验通过，不改写为首次整场全绿。最终 `build verifyRendererRuntime` 成功。

必须保留的有效修复：动态 coverage 与几何失效分开；稳定身份和局部角点更新；兼容网格 clone/refit；准入不再在 admitted submit 重复执行同一检查；已完成对象后台析构；设备异常 fence 检查；双信号原子输出。下一批不重做这些功能，而是补齐性能、边界和证据。

发布方的 290.63 FPS 来自旧候选夹具；其 DLL 为 `738a38a367be4175c7eb894a82f6510004764f46fcb19317dbedda7fcd54e5ee`，不是本轮最终 DLL。该候选更新帧完整 GPU P50/P95 为 5.010016/5.606112ms。不能拿平均吞吐、复用帧或候选包成绩替代最终包更新帧和 MC 实测。

## 3. 固定路线和责任边界

宿主清晰底图＋半宽半高 RT 光照＋紧凑 sparse 源＋确定性一跳 GI＋GPU 合成。2560×1600 宿主，1280×800 两个独立 HDR 信号；gain 独立，GI 真实 DLSS RR；GI samples=2、距离=6、强度=0.35。介质、FG/MFG 关闭。保留当前颜色、透明、动画、姿态、coverage、受光／投影角色和反射／阴影所需场景。

API 负责通用事务、资源、AS、源遍历、光照／RR、输出协议和生命周期。MC 负责复用原生模型与姿态、纯 albedo、lightmap／天空映射、区段稳定身份、截取、GL 合成和自身诊断。不能要求 API 解释方块、接管 MC 世界，不能要求宿主强制全分辨率 G-buffer 或改走完整 beauty／现有 RTXPT-Vulkan 组合器。

验收显式 `RTR_RTXPT_DISABLE_SIGNAL_REUSE=1`，测每帧真实 dispatch。普通产品的未变输入复用可独立保留和测量，但必须证明失效语义正确、单列命中率，不能冒充真实更新帧预算。禁止靠旧画面、缺场景、降样本、关 RR、冻结动画或隐去未接受请求达标。

## 4. 本轮事实与根因链

录制：`<local-root>\code\MCVulkanRT\run-client\clientGameTest\diagnostics\render-cost\20261104-205853`。逐帧窗口：同工程 `run-client\clientGameTest\benchmark\api-714`。离线分析与输入哈希：`validation\rtxpt-714-audit-evidence\terrain-analysis.json`，分析器 `analyze_recording.py`。以下 session／sequence 只在该录制内有意义。

条件：驱动 621.01；测试前 GPU 峰值 0%；隐藏窗口；260 无上限、VSync=false、throttle=NONE；DEEP、逐射线统计开启、信号复用禁用。没有完整 OFF/SUMMARY 对照，因此下表是本配置实测，不外推普通模式已达标。

|正式窗口|RT FPS|帧间隔 P50/P95/P99 ms|最大 ms|补充|
|---|---:|---|---:|---|
|谷地静止|104.69|8.266/15.604/16.772|22.536|720 mesh、549936 三角形；原版 792.30 FPS|
|移动 236 格|72.57|10.885/38.822/60.891|129.088|968→2075 mesh；>50ms 21 帧；原版 700.09 FPS|
|山脊|120.22|7.829/13.657/14.891|22.738|1595 mesh、1074500 三角形；原版 775.28 FPS|

### 4.1 稳定场景 GPU

谷地 session 1 去掉前 6 个 sequence 后：完整光照 GPU P50/P95=7.206400/9.270560ms；fused dispatch=3.588736/6.120096ms；真实 GI RR=2.867168/3.144000ms。三个 scope 的分位数不可相加。当前完整光照本身超过 180 FPS 的 5.56ms 整帧预算；至于诊断开销占多少、源遍历／阴影／BVH／RR 中更细的瓶颈，尚未完成同内容对照。

### 4.2 移动更新

session 2 UPDATE 共 556 次，墙钟 P50/P95/P99=2.9819/35.5332/55.3106ms，最大 98.817ms；同 session STEADY P95=1.756ms。sequence 304 的 ACCELERATION=71.1017ms、UPLOAD=9.3712ms、RESOURCE_INDEX=4.7968ms、IMPORT=3.2052ms、RESOURCE_RETIREMENT=1.756ms。这些是同步调用阶段墙钟，不等同 AS GPU build 时间。

整个移动 session 的 UPLOAD 最大 41.7954ms；RESOURCE_RETIREMENT 最大 34.8667ms，后者在 sequence 970；该 sequence 另有 RESOURCE_INDEX=10.6784ms。不能把不同 sequence 的最大值拼成同一帧。

BLAS 累计从 968 到 2621、TLAS 从 1 到 261；后台 release 完成 561，末次 pending=0。移动确有大量真实网格流入、替换、离开；MC 已按区段位置保留 renderer ID，未变内容不重传。**这些累计计数不能证明重复构建，更不能把整批流入直接当作 1～4 mesh 的普通局部更新。** 需逐事务关联变更量与实际构建集合。

源码边界已核对：`RtxptRenderer.trySubmit` → `RtxptNative.resourcesCanUpdate` → `PollResourceRetirement`／`PollRetired`；`rtxpt_jni.cpp:1612` 附近仍在准入调用内执行维护。`rtxpt_retained_scene.inl:147` 附近每次最多处理 2 代、每代最多 recycle 4 mesh；`RecycleMesh` 仍含 instance buffer／descriptor reset、内存需求查询及池操作。`RtrResourceReclaimer::Enqueue` 有互斥锁、容器／shared_ptr 分配，昂贵对象 reset 已在后台线程且不持队列锁。**有界数量不保证单次驱动、分配或锁等待耗时有界。上述调用是需要展开的候选点，不是已经证明各自导致 34.9ms。**

### 4.3 本批排除和保留的调查

- 旧驱动 616.92 下约 49 秒 GL draw，本轮 621.01 未复现；五个 >2 秒独立在途帧样本均落在新 session 的 `RtxptNative.create` 冷启动。协议保留记录无 error 事件。没有证据将旧 GL 停顿下单成 API 死锁，也不能仅凭未复现证明驱动唯一根因。
- 彩灯失败来自验收条件：Fabric 默认等待完整方形 FULL chunks，而 MC 实际跟踪范围排除角落；独立彩灯视距 5 又不满足复用 helper 的固定 300 区块门槛。MC 已修正为实际范围＋队列稳定并单独补验，loadedChunks=157、missing=0，全部彩灯断言通过。不是要求 API 修灯。
- Windows 线程 CPU 有 0、15.625ms 粒度和 -1 不可用值；不能用 scope CPU=0 证明纯等待。当前缺对应 native 栈／上下文切换证据。
- MC 成本队列丢 4925 行，scope 违规 0；JFR DataLoss=0。protocol 注册后保留段 ordinal 无缺口，但有 token 在观察者注册前已覆盖旧事件。ring overwritten 不等于观察者漏读，不宣称整场全量无损。

## 5. 一次完成的修改范围

### N01（P0）：真实资源变化到 AS／上传的完整更新链

按事务先生成唯一变化计划，区分保留、pose、同拓扑变形、拓扑／flags 变化、真实流入／删除、coverage／材质／属性变化。以稳定 ID＋generation 关联实际依赖，执行前记录本批资源和字节预算。保留 7.1.4 的兼容 clone/refit 和 coverage 分类修复。

展开 ACCELERATION 中 CPU 分配、驱动创建／clone／build command、scratch、提交、必要等待与真正 GPU build；展开 UPLOAD 中 staging 获取、map／copy、资源／descriptor 创建、barrier、command list 和 queue 交接。分别量化未变资源、变更 mesh／三角形、build/refit 原因、CPU/GPU copy 字节、池命中／扩容、在途 reader、每项 native 调用。先用这些信息确定本轮长尾究竟来自什么，再修实际原因。

复用有界 AS／scratch／staging／command／descriptor；不能热路径反复分配又集中释放。局部更新只触及真实依赖，真正流入也要有预算、可复用资源和明确 backpressure。可异步准备和原子发布，但申请、接受、执行、输出的时序必须可见；不能接受请求后偷偷跳过必要变化或以排队无限变老换低调用时间。

验收：按小局部与真实流入分组统计完整请求时延。逐 ID 核对 build/refit／保留集合及理由；无关 BLAS 身份不变；纯 pose／颜色／baseline 无 BLAS build，分类后的 coverage-only 无 AS。最慢更新须有完整同 sequence 因果链，不再停在 ACCELERATION／UPLOAD 总名称。

### N02（P0）：准入和同步退休长尾

把不阻塞的容量／完成值观察、安全入池、元数据剥离、driver release 分清。逐项核查 `PollResourceRetirement`、`RecycleMesh`、`PollRetired`、`Enqueue`；确认局部 reset／erase／失败路径有没有在调用线程触发剩余引用的最后析构、驱动查询、锁争用或分配。昂贵工作移出准入临界路径或改成提前准备／安全复用；不能仅靠每次 2 代／4 mesh 宣称已解决。

准入有明确次数和工作预算；维护无重复；容量满及时返回带真实原因的 defer；不得等待 GPU／队列 drain 或后台队列锁长持有。已完成对象到达峰值、回收线程慢和慢消费者下仍有界，记录待回收对象／字节／年龄、锁等待、入池和析构成本。保留 graphics／compute 所有真实 reader 的完成约束，不能提前复用。

验收：重放集中退休和 sequence 970 类型压力；准入、submit 前后、后台线程全部入账。普通局部更新不再有同步退休造成的 >50ms 卡顿；后台不无限积压，停止输入后回到稳定水平。不能只报末次 pending=0。

### N03（P0）：生产 fused＋GI RR 完整 GPU 预算

对固定内容、相机、源、真实 dispatch 和 RR 做 OFF／SUMMARY／DEEP 对照；先区分诊断原子计数开销、源候选／阴影／GI 遍历、coverage 命中、RR／guides、resolve／编码／共享输出成本。生产 fused 内尚未展开的部分明确保留未知；辅助 raw 分解或专项 kernel 的结果只作定位，不能替代生产路径实测。

按实际工作量优化空间候选、数据布局、重复读取和无效分支，保持 sparse 源形状、颜色／衰减、确定性一跳 GI、材质和遮挡语义。RR 的 guide 构造、输入状态与重复转换也一起检查。不得减少场景／射线质量或拿复用帧充数，不预先指定已经撤回的双队列或 packed-order 为解法。

验收：完整 GPU 临界路径含 dispatch＋guides＋真实 RR＋resolve／encode＋输出交接，以同帧总区间统计。沿用 ≤4ms 的目标，为宿主绘制／合成留预算；同时给 P50/P95/P99／最大值，P95 超目标须明确未达。MC 180 FPS 由消费方最终确认，通用夹具不能代签。

### N04（P1）：索引、元数据和 payload 增量

RESOURCE_INDEX 已见 10.6784ms，但尚不能据此断言某个全表算法是唯一根因。细分内容修改、索引迁移、容量扩容、映射重建、CPU/GPU 上传；给访问数量、分配、字节和原因。保持直接身份索引、角点 arena 和已正确的局部 patch，固定局部变化不能随无关 mesh 数重复全表转换或 payload 打包。

稳定 ID 的删除／复用、共享纹理、多 geometry 和 generation 更替保持准确；像素 patch、材质-only、角色／baseline／RGB／alpha 分别按实际变化维护。copy-on-write 及扩容迁移保留旧 reader 安全，CPU 上传和 GPU copy 分列，池有上限。

验收：719／977／4096 mesh 固定大小更新，访问、转换、打包和新分配随真实变更增长，无 N² 回退；必要全局重排单列真实原因。无关纹理 payload、角点 clear 和几何上传为 0。

### N05（P0）：慢调用在返回前也能定位

给 N01／N02 的候选调用建立有界飞行记录：session token、request／attempt／sequence／revision、资源 ID／generation、变化原因、输入数量／字节、阶段进入／离开、线程、队列／fence、池与回收状态。native 调用没返回时独立观察者仍能看到正在执行的子阶段；不能依赖卡住的 render thread 自己写 finally。必要时提供符号和原生栈采集入口，关联线程调度、锁、driver／allocator，而不是用粗粒度 thread CPU=0 推理。

ring 建立时就提供 token 和首个有效 ordinal，观察者注册／切换／覆盖／丢失／未完成样本分别计数。snapshot 不作 driver 调用，不等主提交锁，不在热路径同步写文件或创建无界对象；协议故障保留首因。

验收：可控地卡住一次指定子阶段，在调用返回前取得最后阶段和资源身份；正常／覆盖／观察者晚注册的计数可解释。真实慢帧能指向具体子调用与证据，不能只再交一个 submit 总耗时。

### N06（P1）：诊断模式的真实开销和 OFF

本轮全场为 DEEP，不能把 7.2ms 直接当作普通模式，也不能反过来凭猜测说全是诊断。使用同样内容与真实更新序列，对 OFF／SUMMARY／DEEP 测吞吐、GPU、调用时延、分配和工作量。OFF 性能由外部工具或独立 benchmark 计时，不能为了测 OFF 又打开产品逐射线统计。

OFF 关闭后停止新计时、事件、CSV／JFR、GPU queries、workStatistics、诊断快照／专用字符串／场景统计，已发样本有界收尾；SUMMARY 不得悄悄执行 DEEP 射线原子。GPU scope 和协议 sample 所属模式必须可追踪。

验收：静止、动画、小局部、流入四类都提供模式对照和统计是否实际启用；运行时切换无需重建 renderer，OFF 无持续诊断增长，开销和数据丢失有明确结果。

### N07（P1）：冷启动和生命周期与稳态分开

五个 >2 秒样本在 `RtxptNative.create`，不是旧 GL draw。展开设备／runtime／PSO／shader／RR 初始化、缓存命中和首次资源准备，确定真正冷／暖启动成本，发布生产所需预编译变体。准备状态可观察，取消／关闭保持明确的资源寿命。不能把移动每次普通更新重命名为启动，也不能缓存失效设备或错误尺寸。

验收：冷启动、暖重开、resize、关闭重开分别给墙钟、CPU、峰值内存与最长阶段；热路径 strict 预编译通过，不触发 beauty 初始化或缺失 shader 的临时编译。不得将初始化排除后宣称用户从启动起从未卡顿。

### N08（P0，保持并回归）：协议、设备异常和组合正确性

本轮未确认新的 API 协议错误，本项是本次重构必须守住的边界。ready／done、slot／generation／lease、两 HDR plane、adapter LUID、Win32 handle 所有权和资源状态原子一致。检查 graphics／compute 的所有读者，保留多槽和实际 consumer GPU completion；resize、未导入输出、慢消费、取消和关闭安全。

`UINT64_MAX`／device removed／Signal 失败不得推进成功完成、释放在途资源或伪装新帧；锁存首故障并可取得设备原因／可用 DRED，snapshot 仍能读取。重试同一不可变 request 不重复接受／发布，不半提交事务。

验收：可控 fault self-test＋真实 GL/D3D12 互操作、连续新 frame identity、RR／raw、覆盖／材质／纹理／geometry／pose／属性／源组合；旧功能不得回退。不要求人为触发系统 TDR。

### N09（P0）：完整矩阵与最终发布身份

N01～N08 按下表一次计划、完整交付。未跑或失败必须逐格标明，不能小场景通过就复制到所有规模，不把旧候选包的成绩改标最终 DLL。提供可由公共 API 复现的宿主无关夹具，不要求 API 工程访问玩家存档或拥有 MC 逻辑。

## 6. 完整验收标准与矩阵

测试机记录 GPU／驱动／分辨率／帧率与节流／RR／质量／信号复用／模式和每次制品身份。性能测试前取 GPU 初始占用；>10% 或没有基线时只报告相对阶段与热点，不用绝对 FPS 判达标。显式禁用 signal reuse 测真实 dispatch，另列复用的产品收益和失效正确性。

|场景|719／977／4096 mesh 各档和实际复杂度|必查结果|
|---|---|---|
|稳定生产|完整源、固定相机、真 RR，OFF／SUMMARY／DEEP|完整 GPU、CPU、模式开销、新输出|
|动画与 coverage|20Hz，1～9 张 RGB／alpha／cutoff／opacity／顶点 alpha／mip，多共享用户|首次必要分类单列，之后无 coverage 引起的 AS，当前可见性正确|
|普通局部|1～4 mesh，pose／变形／拓扑，1～9 小纹理，属性／角色／源变化|实际依赖、refit／build 原因、无全量 payload|
|真实持续流入|按本轮移动的增删／替换速率构造通用 trace，单列每次量级|更新长尾、AS／上传预算、接受／完成率与队列年龄|
|共享与混合|动画＋geometry＋实例进出＋属性＋源／环境／相机|原子 generation／revision、无旧资源复活、真实 RR|
|集中退休／慢消费|多槽、上传／AS／descriptor 池满、后台回收慢、已完成代集中到达|快速 defer／恢复、同步维护和后台耗时、无隐藏积压|
|输出与生命周期|1920×1080↔2560×1600、奇数尺寸、未消费／晚归还、关闭重开|双信号、fence、设备与内存寿命、冷暖成本|
|故障与观察|非法输入、异常完成值／提交失败、在途卡住、ring 覆盖／晚注册|明确失败、无假完成／半发布、返回前可定位|
|持续运行与模式切换|OFF↔SUMMARY↔DEEP，多轮更新和重开|关闭实际停止、池／VRAM／direct／native 有界、丢失说明|

性能标准：

1. 整体仍以完整地形约 180 FPS、5.56ms 整帧为目标；API 完整生产 GPU 临界路径目标≤4ms，留出实测宿主空间。完整列 P50/P95/P99／最大及 >4／5.56／16.7／33／50／100ms／1s 次数；完整路径和 P95 未达就写未达，不能只挑 fused 或命中复用帧。
2. 沿用参考机同类预算：稳定 API 完整调用 CPU 墙钟 P50≤1ms、P95≤2ms；普通局部动态更新 P50≤2ms、P95≤4ms、P99≤8ms。口径含事务 apply／属性准备／全部 admission／trySubmit 到接受返回；每次尝试和同 request 累计延期分别统计。
3. 真正较大流入单列，不套用 1～4 mesh 的分组冒签通过；完整报告每秒变化量、CPU/GPU 工作、接受／完成／输出吞吐、长尾与队列最大年龄。普通更新不得出现由重复准备、AS 放大、回收、全设备 drain 导致的 >50ms 卡顿。
4. 全部帧和请求留在窗口分母里：defer、waiting、fallback、超时、丢帧、未完成都列出。首次初始化、大批流入、resize／reset／设备故障单列，不能无限排除慢帧。不同帧最大值、独立分位数和嵌套／跨 queue scope 不乱加。
5. 池与后台都算资源成本，记录 CPU／native／direct／VRAM／descriptor／AS／staging／退休字节和峰值、年龄。全部构建、测试、客户端和辅助进程总计≤10GiB，Windows Job 限制、Gradle --no-daemon，重任务不并行。
6. 自动 MC 回归保持隐藏窗口、不显示／置前／抢焦点；后台 2560×1600 与真实前台全屏验收分别报告。功能失败、设备错误、重复长停顿或预算超限及时留证停止，修复变化后再复验，不反复运行相同失败二进制。

## 7. 实现顺序和交付物

先把 N05 的子调用与请求关联补足，复现最慢 AS／上传／退休；同时用 N06 判明生产与诊断成本。依据结果统一调整 N01／N02／N04 的变化计划、池和寿命，完成 N03 的生产 GPU 优化；N07 冷启动单列，N08 全程回归。最后执行完整矩阵并固定发布身份。这个顺序是同一批完整交付，不拆成先给一部分功能的两个需求批次。

交付必须包括：

- 一份 N01～N09 结果表：最终修改、源码位置、实际数据、通过／失败／未执行，源码编译、CPU 测试、native 图形、GL 互操作、通用性能、MC 实测分开。未展开的底层原因仍标未知，不把阶段名称写成根因。
- 公共 API 通用夹具、固定输入／变化 trace、脚本、参数、符号和采集说明；逐帧原始数据及汇总分析器，含首次调用与未完成样本，不只给截图／平均 FPS。
- 最终 commit、四模块同版 Maven JAR／sources、runtime／DLL／shader／PSO 哈希；实际性能矩阵使用的包必须就是最终交付包。测完又重建 DLL 后须重新核对和执行受影响验证。
- 新增／变化公开接口、线程规则、借用／复制／释放时机、预算和 defer 原因、输出／故障状态机、兼容说明。没有必要不改公共接口。

## 8. MC 侧已经处理和后续分工

MC 已接入 7.1.4，补独立协议观察者、在途栈／GL draw 参数、资源维护 CSV 和 test-only watchdog；修复验收区块等待与固定 300 门槛；已完成本轮地形、移动、尺寸和修正后彩灯补验。没有必要为了此次交接再启动同一完整测试。

API 下一包交付后，消费方核对最终制品身份、接口和修复边界，再按相同 seed／视距／路径做功能、OFF/SUMMARY 对照与完整地形性能；若发现 MC 捕获、增量同步或 GL 顺序的实际错误，由 MC 修，不塞进 API。旧 49 秒 GL 的进一步归属只有复现或新证据时再查；当前不把它当作阻止 N01～N09 开发的理由。

## 9. 可直接复核的证据

- 审核与全部失败／修正记录：`<local-root>\code\MCVulkanRT\validation\rtxpt-714-audit.md`。
- 发布身份：同目录 `rtxpt-714-audit-evidence\file-identity.json`；分析：`terrain-analysis.json`；脚本：`analyze_recording.py`。
- 实测原始 GPU／CPU／提交／维护／协议及独立慢帧栈：本轮录制目录；逐帧 FPS 窗口在上面的 `benchmark\api-714`。
- 本轮执行日志：`<local-root>\code\MCVulkanRT\build\api-714-audit\{compile,native,terrain,color,package}.log`。保留的首场与彩灯失败／通过日志位于 `validation\rtxpt-714-audit-evidence`。

**交接状态：已确认 API 仍有修改任务；本文为新的完整执行入口。7.1.4 可用且已有定向功能通过，高帧率和完整根因闭环尚未完成。**

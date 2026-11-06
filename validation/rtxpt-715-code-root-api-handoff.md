# 7.1.5 代码根因确认后的完整 API 交接：P01～P09

2026-11-05。本文件是当前修复批次唯一执行入口，完整替代早先的 `rtxpt-715-followup-api-handoff.md`。按用户要求新建文件，旧文档保留原样作为历史；P01～P09仍是同一批完整目标，没有拆批补需求。本次已经补到代码与发布PDB原生栈，下面直接给根因、责任、修改和验收，不把“AS慢／上传慢”作为根因结论。

代码证据报告：[rtxpt-715-code-root-cause.md](rtxpt-715-code-root-cause.md)。本文件自包含所有执行要求，报告用于审阅原始因果细节。

## 1. 目标、目录和分工

完整目标仍是 MC 原生清晰底图＋半宽半高RT光照＋紧凑sparse源＋确定性一跳GI＋GPU合成，真实GI RR，gain独立；2560×1600宿主对应1280×800双HDR，GI2／距离6／强度0.35，介质及FG/MFG关闭。不能拿缓存旧帧、减少必要场景贡献或漏掉变化换收益。API完整生产GPU目标P95≤4ms，为宿主180FPS／5.56ms整帧留预算；MC最终帧率由消费方实测。

|位置|用途／权限|
|---|---|
|`<local-root>\code\APIs\RTRendererAPI`|API实现方工程；本次MC会话只读，未改源码或Maven Local|
|`<local-root>\code\MCVulkanRT`|MC捕获、增量同步、互操作合成及验收工程|
|MC工程 `validation\rtxpt-715-audit.md`|本轮审核、功能失败与修复、构建和制品|
|MC工程 `validation\rtxpt-715-clean-performance.md`|用户清空GPU后重测的三模式完整性能及7.1.4收益表|
|MC工程 `validation\rtxpt-715-audit-evidence`|制品身份、原始输入哈希、busy／clean分别保存的分析器和JSON|
|MC工程 `run-client\clientGameTest\benchmark`|各模式逐帧正式窗口与场景描述|
|`<local-root>\scratch\mcvulkanrt-mc-26.2-RT-TEST-cfr`|MC实际渲染顺序和内部桥接参考，仅MC侧使用|

API保持宿主无关，负责资源、更新执行、RT光照、RR、输出协议和诊断；不接管MC的模型、姿态、染色、纹理动画、天气、玩家世界解释。MC继续截取原生已计算结果、维护稳定资源身份／真实增量，负责GL消费及合成。明确推崇合适的“歪门邪道”：允许MC的Mixin、注入、字节码拦截与版本固定桥接，以正确性、性能和接入成本决定，不因做法不常规否定方案。

## 2. 当前身份与已知证据

7.1.5 API commit `729f0e9a352c8fe2ec9cda330028b5c398ce6e6c`；最终DLL SHA256 `190f107aec92100823589730b323372d02fe812dafecb3a262651e753eb89409`；runtime ZIP `d96b618a782c29530aad947aff9f6936ae2a215ba4f0eb8de77be03eb4a126f8`。四模块、源码、native与shader身份见 `file-identity.json`，61项检查通过；MC接入72项CPU、12个离屏fresh输出及游戏功能结果单列于审核。

发布方此前最终DLL性能窗为0，历史36窗和三规模组合保留旧身份，最近历史完整GPU P95=5.400128ms不属于最终DLL。消费方现已按用户要求重新采集最终DLL的MC三模式地形窗口；这不会自动补齐通用固定规模36格矩阵。

最终性能使用用户清空GPU后的完整重测：DEEP初始2%，SUMMARY／OFF均0%。同配置历史7.1.4与7.1.5 DEEP分别为：谷地104.69→110.76FPS（+5.80%），236格移动72.57→89.88（+23.86%），山脊120.22→122.07（+1.54%）。移动P95帧38.8217→25.8266ms，>50ms帧21→4。历史对照未做同期ABBA；受干扰旧采样独立保存，不计算纯净收益。

**已证实的根因与责任：**

|根因|代码与实证|本批负责方|
|---|---|---|
|渲染线程逐资源创建独立committed GPU allocation|`rtxpt_memory_resources.inl:50/53` 创建vertex/index；`rtxpt_retained_scene.inl:656` 创建BLAS；NVRHI `d3d12-raytracing.cpp:911` 内部又createBuffer，`d3d12-buffer.cpp:151` 调CreateCommittedResource3|API分配与执行策略|
|池兼容过窄，回收有永久丢弃|buffer两个精确byteSize匹配；BLAS共用严格CompatibleBlas；每池64项／64MiB且无不适用项淘汰；每退休代仅前8mesh入池后整代交后台，其余不继续回收|API池和寿命策略|
|缺normal引发角点展开；无normal map仍生成tangent|MC `MeshConverter.java:73` 无normals；API `RtxptScene.java:284–311` 展开角点；native `rtxpt_memory_resources.inl:148–160` 无条件生成缺失切线，实际IMPORT栈命中snorm打包|MC补捕获属性；API按实际材质依赖生成属性|
|结构变化仍全量核对metadata|`rtxpt_native_lighting.h:389–449` metadataDirty后全instance／geometry扫描、字符串与hash；原生RESOURCE_INDEX栈命中434行|API|
|光照实际工作已超过GPU预算|真实RR production shader `RtrNativeLightingReconstruct.hlsl:25–50` 每像素trace，`RtrNativeLighting.hlsl:507–520` GI2及源／阴影，`rtxpt_native_rr.h:137` slEvaluateFeature；同帧dispatch约52%～55%、RR约36%～44%|API；shader内部与RR网络内部仍需具体profile，不能捏造唯一微观瓶颈|
|MC诊断队列丢行|`RenderCosts.java:37,224–252,306`：256项、producer不unpark、consumer空闲park100ms，共用writer承担flight／CSV／报告|MC，不能要求API再修一次monitor|

最慢干净请求：SUMMARY session2 seq1153 rev542，MC reset=false，新增18mesh／18instance／3texture，无删除；API submit211.058ms，18次BLAS_ALLOCATE合计167.92ms。seq1226 rev580新增11mesh／11instance，submit约136.58ms，三次小buffer分配60.2708／39.7504／17.4760ms。它们是真实流入，不能要求把不同拓扑硬做refit，也不能把UPLOAD父scope122.6173ms说成拷贝带宽不足。整个移动session扣首submit后（含warmup）1645次build中1639次新分配，只有6次BLAS池命中，命中约0.36%。

**原生验证已完成：** 有效motionProbe PID20276／TID38020，5955个样本；PDB GUID bytes `42b75afe1d929142be32e164448828b6`、age227与DLL一致。seq349 rev148的30.4416ms BLAS allocation，以及seq1132 rev626的36.8994／31.4446ms buffer allocation，都在各自scope内取得2个PC样本，栈为 `createAccelStruct/createBuffer → CreateCommittedResource3 → NtGdiDdDDICreateAllocation`，±2ms内无GC。另有1个样本在GetResourceAllocationInfo2，所以要区分创建与查询；不能把整个BLAS_ALLOCATE统一猜成prebuild慢。

原生采样是诊断扰动：暂停P50/P95=0.6666/1.8086ms、最大32.247ms，不能用于收益。211ms历史调用没有当时PC；新运行证明相同分配路径复现，不能伪称取得那次历史PC。NVIDIA私有符号显示最近导出名，不能按NVAPI/NVENCODEAPI名称猜功能；内核内页提交／驻留／锁／清零没有相应证据。修API可控的同步committed分配，不需要等猜出驱动私有实现。

旧同步退休最大34.8667ms→新DEEP0.3048／SUMMARY0.3412ms，已收敛；AS旧71.1017ms→新DEEP13.0919ms，但SUMMARY171.938ms，分配长尾未解决。稳定谷地光照GPU P50/P95=6.345056/8.016384ms；移动7.273856/9.943840ms；山脊6.776768/7.898048ms，4ms与180FPS尚未达到。NativeLightingFrameFull不含更早所有资源提交，SUMMARY无分层GPU，不能把缺测当0。

MC彩灯退出计数和test-only Phaser竞争已修并补验，不能交API重修。旧约49秒GL停顿自7.1.4起未复现，不算7.1.5独有修复。本轮DEEP MC队列丢8361行，但FrameProbe独立，API monitor注册后missed=0；MC全链路报告不能声称全场无损。

证据目录（以MC工程为根）：

- `validation/rtxpt-715-audit-evidence/code-root-cause.json`：干净请求完整事件、原生scope→栈、GC邻近检查和输入SHA256；分析器 `analyze_code_root.py`。
- `run-client/clientGameTest/diagnostics/render-cost/20261105-154407`：干净SUMMARY；`20261105-154052`：干净DEEP。
- `run-client/clientGameTest/diagnostics/render-cost/715-root-cause`：诊断probe原始CSV和external-root.jfr；`build/api-715-root-cause/native-stacks.jsonl`、`jfr-compact.csv`：PC与JFR摘要。分析器显式按TID／时间过滤首轮遗留段。
- `validation/rtxpt-715-clean-performance.md`、`clean-hotspot-comparison.json`、`clean-{deep,summary}-analysis.json`：完整三模式收益、热点及输入身份。

## 3. 本批完整修改要求

### P01（P0）：修复真实流入中的同步分配根因

首先修改已证实路径，不重新把它写成“待定位AS慢”：内存mesh的vertex／index及BLAS storage不要在渲染线程逐个触发独立committed heap。实现有容量／字节上限的heap／arena／placed resource或等效存储复用，buffer按容量分桶／best-fit，并有不适用尺寸淘汰。真实首次流入也要覆盖，可后台预备，超预算时明确defer并原子发布，不能只优化池命中的同尺寸夹具。

把BLAS存储容量复用判定与clone/refit兼容判定拆开。`CompatibleBlas` 当前还用于refit，禁止直接放宽计数造成错误更新；新的存储方案按D3D12 prebuild大小、对齐、flags、descriptor范围和reader寿命验证。记录有效payload与allocation capacity，缓存可复用的allocation-info，分别计时prebuild、CreateCommitted/PlacedResource、allocation-info查询、descriptor、scratch／staging分配与上传。不要把GetResourceAllocationInfo2的一个样本解释成所有长尾均由查询导致。

每退休代回收8项改为可续跑cursor或后台有界归还，不在 `recycled=true` 后永久放弃第9项及以后。保持每帧CPU预算，集中退休不可把释放又搬回渲染线程；每代8／9／18／62／70／大于64mesh、池满、不兼容尺寸交替和慢reader均验收。池满要有可解释的拒绝／淘汰及年龄，不保留64个长期不能匹配的项后持续新建。不能仅把8改成另一个魔法数。

保留不可变request及稳定ID＋generation的完整变化计划，从apply／属性准备到全部准入、执行、GPU和输出；区分保留、pose、同拓扑变形、拓扑／flags、coverage／材质、真实流入与删除。纯pose／颜色／baseline无BLAS，分类后coverage-only无AS。真实不同拓扑不强求refit，不能以少建必要场景资源或缓存旧帧冒充优化。

同request给输入／接受／完成数量、mesh／三角形／纹理／字节、池命中与未命中原因、create调用数及耗时、所有defer等待与队列年龄。回放本轮18mesh和11mesh特征，以及62／70mesh持续流入；给最终同配置P50/P95/P99/最大与>50ms计数。验证不再由小资源逐个独立heap创建放大为60ms单项／211ms事务；不得从分母删除慢调用或改名为初始化。

### P02（P0）：生产dispatch＋真实GI RR完整GPU预算

在最终制品、固定内容、相机、源和真实dispatch下，测完整请求临界路径：资源上传／AS、guides、fused、真实RR、resolve／encode、共享输出和交接。全区间与子阶段分别保留，不加嵌套scope、跨queue区间或独立分位数。

明确修改／验证 `RtrNativeLightingReconstruct.hlsl` 的receiver／guides，`RtrNativeLighting.hlsl` 的源遍历／阴影／GI，以及 `rtxpt_native_rr.h` 的真实RR／resolve。根据实际候选访问、阴影／GI／coverage工作、数据读取、guide与RR状态转换优化。保留源形状／颜色／衰减、确定性一跳GI、材质、当前遮挡和相机；生产RR不能由raw诊断kernel或复用帧代替。现有winner history是本帧重新验证的候选种子，必须保留完整保守遍历及移动／删除／遮挡变化等价性。不要原样重试已撤回的双队列候选，亦不预定某个打包布局就是答案。

验收完整生产GPU P95≤4ms，给P50／P95／P99／最大与超预算次数；未达明确写未达。候选／阴影尚未独立测到的部分标未展开。消费方180FPS要由MC实际场景确认。

### P03（P1）：三模式真实开销和完整计时边界

同输入trace分别运行OFF／SUMMARY／DEEP；区分统计原子成本、seed路径变化及实际工作量变化，不能把模式差异全部归因于计数。OFF用独立opt-in benchmark计时，不为测OFF重开产品诊断；现有完整请求benchmark接口能解决的先复用，不为换名重复新增接口。

完整CPU口径含apply、属性准备、全部admission／trySubmit及同request累计defer等待，另列单次attempt与执行。完整GPU计时从首个相关资源工作开始，不能拿更晚的光照区间冒充。接受／完成／输出吞吐、失败／defer／等待／fallback／未完成均留分母。

OFF停止新计时、事件、CSV／JFR、诊断GPU query、工作统计、专用快照／字符串／遍历，已发样本有界收尾；SUMMARY无逐射线原子。记录实际effective、issuing mode和sample身份；运行时切换无需重建renderer，固定输入下开销、分配和丢失明确量化。

### P04（P1）：消除已确认的metadata全表与无用属性准备

`UploadAttributes` 结构变化仍扫描全部instance／geometry并构造名称，局部上传不等于局部CPU。让scene变化计划提供插入／删除／dense slot迁移清单；按受影响范围同步，稳定geometry key复用字符串和hash。必要全局扩容／重排单列，不能简单删掉核对而留下旧映射。

当前MC未用normal map，但native importer对缺tangent一律全mesh生成；按受影响geometry的真实材质依赖生成／缓存缺失属性，无normal texture时避免无用tangent构造、数组、打包和上传，仍正确支持通用API的法线贴图与后续材质变更。缺法线兜底必须保持正确；MC补已有法线的工作由MC自己完成，不能让API接管宿主专有捕获。

在719／977／4096mesh固定大小更新下记录访问数、字符串／容器／数组分配、转换、CPU/GPU字节。普通局部复杂度随变化量，不随无关mesh重复全量工作；不能凭单次4ms称N²。稳定ID删除／复用、共享纹理、多geometry、generation、角色／baseline／RGB／alpha、纹理patch、normal-map开关和非共面／硬边正确；无关payload和clear为0。copy-on-write及扩容保活旧reader，所有池有数量／字节上限。

### P05（P1）：保留已成功的在途证据，测量修复后的剩余原因

v5首次提交前monitor、active scopes、ordinal／missed已接通，原生PC已证实committed allocation路径；不要再把新加同义monitor当本批完成。提供匹配最终DLL的PDB、可复现trace和采集入口，关联request／attempt／sequence／revision／thread／resource／generation／reason／bytes，driver调用、线程调度、锁／fence等剩余原因有证据才下结论。

snapshot不调用driver、不等主提交锁；独立观察者在调用返回前能看到子阶段。热路径无同步文件写入／无界分配；滚动覆盖、晚注册、missed、未完成及文件轮转分别记数。保留可控子阶段阻塞测试；采样暂停开销与生产性能分开，Windows低精度thread CPU=0不能推纯等待。

MC的256项队列及100ms休眠丢行由MC修复，API只负责自己的事件与快照吞吐，不承担MC writer实现。

### P06（P1，保持并压力验证）：退休、双reader寿命与总资源预算

保持32固定槽后台释放、准入移出的descriptor reset／AS查询／最后析构，以及实例删除后detached资源保活。检查共享mesh与graphics／compute的全部真实reader，不能提前入池。准入只做有预算的完成观察、元数据转移与快速defer，后台慢／池满时不能等待全设备drain。

pressure的pending／peak／rejected／引用字节／最老年龄与真实pool、native／direct／物理VRAM、descriptor／AS／staging分别计量；不能拿引用字节当VRAM或末次pending=0证明全程无积压。集中退休、慢消费、后台慢和容量满下，前台耗时有界，停止输入后队列及内存回稳；当前退休收敛的结果不得回退。

### P07（P1）：冷启动、首帧Java准备与重开

将首次Java delta／命名／转换、设备／runtime／PSO／预编译shader／RR初始化、首批资源和interop分别计时，记录冷／暖缓存命中、CPU及内存。准备状态可观察，适合的初始化移到准备过程；不能把普通更新重命名为冷启动或排除首帧后宣称从未卡顿。

冷进程、暖重开、resize、关闭重开、取消各给墙钟P50／P95／最大和最长子阶段。严格预编译，无beauty初始化或缺变体临时编译；缓存不得跨失效设备、质量、尺寸复用。MC测试框架Phaser修复不属于API初始化任务。

### P08（P0，保持并回归）：组合正确性与故障协议

保留双HDR／raw／真实RR、geometry／pose／动画coverage／材质／纹理／属性／源／环境／相机组合正确性。ready／done、slot／generation／lease、LUID、Win32 handle所有权、资源状态和consumer GPU completion原子一致；未导入／未消费／晚归还、resize、取消、关闭安全。

`UINT64_MAX`、device removed、Signal／submit失败不能推进假完成、释放在途资源或半发布；锁存首故障并可读设备原因／可用DRED。相同不可变request重试不得重复接受。fault self-test结合真实GL／D3D12互操作，不要求人为触发系统TDR。

### P09（P0）：最终发布身份与完整矩阵一次交付

最终commit、四模块JAR／sources、runtime／DLL／shader／PSO／PDB和manifest逐字节固定；最终性能窗口必须来自最终DLL。历史候选成绩保留原身份，未跑／失败逐格标出，不能通过复用模式把缺测写成通过。测完又改DLL，执行受影响验证并重核身份。

提供公共API可运行、宿主无关的夹具和固定变化trace，不依赖MC工程或玩家存档。下列全部要求属于同一修复批次，不拆成先给部分能力再补同一目标。

### MC侧独立责任，不能转嫁给API

M01：在原生quad／模型捕获处复用normal；BLOCK缺该属性时为不可变网格计算并缓存，平面quad保留共享索引，非共面／硬边按三角形语义拆点，保留绕序／UV／alpha／lightmap。生产 `MeshConverter` overload也补正确计时，避免只给非生产overload加scope。顶点数和字节可量化，FPS收益需修后实测，不提前承诺。

M02：`RenderCosts` producer在空→非空时唤醒writer，有界合并GPU结果，分离flight与大量CSV／报告服务预算，记录每类丢失与高水位。不能无限队列或渲染线程写盘。高帧率原版与RT均验证，OFF完全停止；这不属于API复用池问题。

M03：MC `TerrainRenderer.presentCurrent:192` 在render thread调用同步trySubmit，API分配长调用直接阻塞整帧。保留当前帧相机／revision／clock校验；可以配合API后台预备／defer重排MC增量准备，但不可呈现旧光照当本帧。MC集成与生命周期已修的问题继续由MC回归。

## 4. 完整验收矩阵与标准

核心36窗：719／977／4096mesh × 稳定／20Hz动画coverage／普通局部／真实持续流入 × OFF／SUMMARY／DEEP。每格给实际mesh／三角形／纹理／源复杂度、更新速率与字节，不以一个规模复制另外两个。

|补充场景|完整验收|
|---|---|
|动画及局部|1～9纹理RGB／alpha／cutoff／opacity／顶点alpha／mip，1～4mesh pose／变形／拓扑，多个共享用户；首次必要分类单列，随后coverage无AS|
|混合及持续流入|geometry＋实例进出＋属性＋源／天气／相机，按MC真实流入速率构造通用trace；实际依赖、revision与输出一致|
|集中退休及容量满|多槽、慢消费、已完成代集中到达、回收慢、池满；快速defer、恢复、最大年龄和总内存可解释|
|输出及生命周期|1920×1080↔2560×1600、奇数尺寸、未导入／晚归还、关闭重开；两信号、fence、资源寿命和冷暖成本|
|故障及观察|非法输入、异常完成值／Signal失败、可控在途慢调用、ring覆盖／晚注册；无假完成，返回前可定位|
|持续运行及切换|OFF↔SUMMARY↔DEEP，多轮更新与重开；诊断实际停止，池／VRAM／direct／native有界，丢失及未完成有说明|

性能标准一次列全：

1. 完整API GPU P95≤4ms；MC目标约180FPS，5.56ms整帧。分别给P50／P95／P99／最大及>4／5.56／16.7／33／50／100ms／1s次数，不只报fused或复用命中。
2. 完整稳定API请求CPU墙钟P50≤1ms、P95≤2ms；普通局部P50≤2ms、P95≤4ms、P99≤8ms。含全部apply／属性／准入和同request等待，单次submit较低不能代签。
3. 大批流入单列每秒输入／接受／完成／输出吞吐、延迟和队列年龄；处理能力匹配目标输入速率，队列不无限变老，停输入后回稳。普通局部不能因重复准备、AS放大、回收或全设备drain产生>50ms卡顿。
4. 所有失败、defer、等待、fallback、丢帧／未完成留分母；初始化、真实流入、resize及故障单列，不无限排除慢样本。GPU初始>10%或未知只看占比／热点，不算绝对收益。
5. 逐层记录CPU独占／包含、工作／等待、GPU、呈现等待、工作量与资源；嵌套和跨线程／queue不能乱加。观察开销、丢失和未展开底层原因明确写出。
6. 构建、测试、客户端和辅助进程树合计≤10GiB，Windows Job限制，Gradle `--no-daemon`，重任务串行。MC自动测试隐藏、不显示／置前／抢焦点；真实前台全屏另由用户安排。

## 5. 实施与交付

按已证实代码先修P01的committed allocation／池回收和P04的metadata／无用tangent，P02针对真实GPU工作做固定输入profile并修改；完整请求边界与三模式差异同时验证，P06／P08全程回归，P07冷暖单列，最后完成P09最终身份矩阵。不要因退休已收敛继续围绕旧35ms假设反复重做，也不要把已有monitor再换名当新修复。

交付P01～P09结果表、修改源码位置、接口／线程／寿命／defer规则、公共夹具／trace／符号与采集步骤、逐帧／逐request原始记录和分析器、最终身份。源码编译、CPU、native图形、interop、通用性能和MC实测分别写通过／失败／未执行。

MC接收下一包后只核对新变化和最终身份，再完成受影响的功能与同配置完整性能；MC捕获、增量同步、GL顺序或测试框架问题仍由MC修。本批交接是完整目标，不将阶段定位写成所有根因已经闭环。

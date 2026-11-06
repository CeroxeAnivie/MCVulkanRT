# 7.1.5 实测后的完整 API 交接：P01～P09

2026-11-05。本文件是下一修复批次唯一执行入口。用户要求每次交接另建新文件；不向旧7.1.4交接追加，不恢复旧文件，不拆成两批再补同一目标。旧N01～N09、F01～F10只用于追溯。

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

用户最初保留其他GPU任务，后明确GPU已空闲、要求中断旧任务并重测全部性能。新旧采样分开保存，最终性能以clean报告为准，不继续用受干扰FPS算收益。clean DEEP谷地／移动首次结果110.76／89.88FPS，历史7.1.4相同DEEP为104.69／72.57；移动P95帧间隔38.822→25.827ms、>50ms帧21→4。完整三模式、山脊、GPU和API更新分位数见clean报告及JSON，不能只挑这两窗代签全目标。

以下受干扰数据只用于保留已出现的调用证据：

- 7.1.4移动同步退休最大34.8667ms；7.1.5受干扰DEEP／SUMMARY最大0.3814／0.7180ms。退休在该路径已收敛，不再按旧35ms当作本轮主热点。
- 同步UPDATE仍有长尾：受干扰DEEP P95／P99=35.1439／50.1963ms，SUMMARY=38.7159／58.0433ms，各6次>50ms；UPLOAD单scope最大29.3570／45.0826ms。
- DEEP session2 sequence557 revision357：submit80.5066ms，62次buffer分配、62次BLAS分配；SUMMARY session2 sequence595 revision365：submit100.2165ms，70次buffer分配、70次BLAS分配。它们是大批流入／替换证据，不能冒称普通1～4mesh局部更新，也不能只凭计数断言重复构建。父子scope不能相加。
- v5首次提交前CPU monitor、独立active子调用记录已经接通；本轮注册后missed=0。新记录已比原先submit总耗时更细，但driver／allocator内部栈和调度因果仍未全部展开。Windows线程CPU=0或15.625ms粒度不能证明纯等待。
- DEEP同帧光照区间中dispatch与真实RR仍占主要部分；SUMMARY无native分层GPU样本，不能用缺测=0推收益。`NativeLightingFrameFull`不涵盖更早全部资源提交。
- 首场彩灯退出世界计数失败由MC tick生命周期修复，补验归零；OFF首次超时栈指向test-only Phaser／semaphore恢复竞争，已修后完整通过。这两项不交给API重修。
- 旧约49秒GL draw从7.1.4起就未复现，不算7.1.5独有修复，不在缺新证据时推为API死锁。

## 3. 本批完整修改要求

### P01（P0）：真实流入、分配、上传与AS的完整更新链

从不可变request的apply／属性准备开始，到所有准入、接受、GPU执行及输出建立完整变化计划。按稳定ID＋generation分清保留、pose、同拓扑变形、拓扑／flags变化、coverage／材质／属性、真实流入／删除。记录每批实际mesh／三角形／纹理和字节；1～4mesh局部与62～70项流入分别统计，保留7.1.4已正确的refit和coverage分类。

对 `rtxpt_retained_scene.inl`、`rtxpt_jni.cpp` 的 RESOURCE_STAGING／IMPORT／UPLOAD／ACCELERATION 展开buffer／BLAS／scratch／staging／descriptor／command分配、池命中与扩容、map／copy、驱动create／clone／build、队列提交和必要等待。IMPORT指内存场景准备，不能按磁盘I/O猜测。逐事务关联真实输入与实际构建、资源ID、字节和reader，确认重复工作及分配长尾的实际原因后统一修复。

复用有界池和提前准备；允许异步准备、原子发布和明确backpressure，但接受／完成／输出时序、队列年龄和失败可见，不能通过偷偷跳过变化或无限排队降低调用耗时。纯pose／颜色／baseline无BLAS build，分类后的coverage-only无AS；无关资源身份不变。最慢request交付同sequence完整因果，不能再次停在父scope名称。

### P02（P0）：生产dispatch＋真实GI RR完整GPU预算

在最终制品、固定内容、相机、源和真实dispatch下，测完整请求临界路径：资源上传／AS、guides、fused、真实RR、resolve／encode、共享输出和交接。全区间与子阶段分别保留，不加嵌套scope、跨queue区间或独立分位数。

根据实际候选访问、阴影／GI／coverage工作、数据读取、guide与RR状态转换优化。保留源形状／颜色／衰减、确定性一跳GI、材质、当前遮挡和相机；生产RR不能由raw诊断kernel或复用帧代替。现有winner history是本帧重新验证的候选种子，必须保留完整保守遍历及移动／删除／遮挡变化等价性。不要原样重试已撤回的双队列候选，亦不预定某个打包布局就是答案。

验收完整生产GPU P95≤4ms，给P50／P95／P99／最大与超预算次数；未达明确写未达。候选／阴影尚未独立测到的部分标未展开。消费方180FPS要由MC实际场景确认。

### P03（P1）：三模式真实开销和完整计时边界

同输入trace分别运行OFF／SUMMARY／DEEP；区分统计原子成本、seed路径变化及实际工作量变化，不能把模式差异全部归因于计数。OFF用独立opt-in benchmark计时，不为测OFF重开产品诊断；现有完整请求benchmark接口能解决的先复用，不为换名重复新增接口。

完整CPU口径含apply、属性准备、全部admission／trySubmit及同request累计defer等待，另列单次attempt与执行。完整GPU计时从首个相关资源工作开始，不能拿更晚的光照区间冒充。接受／完成／输出吞吐、失败／defer／等待／fallback／未完成均留分母。

OFF停止新计时、事件、CSV／JFR、诊断GPU query、工作统计、专用快照／字符串／遍历，已发样本有界收尾；SUMMARY无逐射线原子。记录实际effective、issuing mode和sample身份；运行时切换无需重建renderer，固定输入下开销、分配和丢失明确量化。

### P04（P1）：索引、metadata与payload的增量复杂度

在719／977／4096mesh固定大小更新下，分别记录访问数、转换／打包、分配、CPU上传与GPU copy字节。局部改动不能随无关mesh重复全表工作或出现N²；必要全局扩容／重排给出真实原因与成本。优化RESOURCE_INDEX／IMPORT中实际确认的重复准备，不用单次极值直接指认算法。

保留稳定ID删除／复用、共享纹理、多geometry、generation、角色／baseline／RGB／alpha和纹理patch正确性；无关payload、角点clear和几何上传应为0。copy-on-write与扩容迁移必须保活旧reader，所有池有容量及字节上限。

### P05（P1）：保留已接通的在途证据，补剩余根因

v5独立monitor、active scope、注册ordinal与missed已经可用，保持该能力。为P01实际慢调用补有符号native栈／可采集入口、线程调度、锁／队列／fence、分配／GC和driver调用证据，关联request／attempt／sequence／revision／资源／generation／reason／bytes。返回前独立观察者仍能看见最后子调用，不依赖卡住线程写finally。

snapshot不调用driver、不等主提交锁；热路径不做同步文件I/O或无界分配。滚动覆盖、晚注册、观察者漏读、未完成和文件轮转分别计数；协议保留首因。可控卡住指定子阶段验证返回前定位，真实慢帧证据不足的底层原因继续标未知。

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

先用已有v5关联补齐实际最慢request和完整边界；结合三模式工作差异定位P01／P02／P04，统一修改真实热点，P06／P08全程回归，P07冷暖单列，最后完成P09最终身份矩阵。不要因退休已收敛继续围绕旧35ms假设反复重做，也不要把已有monitor再换名当新修复。

交付P01～P09结果表、修改源码位置、接口／线程／寿命／defer规则、公共夹具／trace／符号与采集步骤、逐帧／逐request原始记录和分析器、最终身份。源码编译、CPU、native图形、interop、通用性能和MC实测分别写通过／失败／未执行。

MC接收下一包后只核对新变化和最终身份，再完成受影响的功能与同配置完整性能；MC捕获、增量同步、GL顺序或测试框架问题仍由MC修。本批交接是完整目标，不将阶段定位写成所有根因已经闭环。

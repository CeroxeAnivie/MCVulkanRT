# RTRendererAPI 7.1.4 审查与接入记录

2026-11-04。用户已确认审查合适后继续接入和验证。API 源码及 Maven Local 只读；旧 7.1.3 证据和 F01～F10 原始需求保留。

## 制品和实现审查

- 发布提交：cb4f314c2d164fec0a954296ef1a40f4d989791a，源码工作区干净。
- 最终方案：falloff-branch，串行 fused 双 HDR 信号和真实 GI RR；packed-order 和双队列实验已撤回。
- 关键变化包括动态 coverage 与几何 AS 分离、局部 clone/refit、纹理引用和 generation patch、准入去重及后台退休释放、设备异常 fence 检查、独立协议观察器。
- 发布方明确更新帧完整 GPU P50=5.010016ms，尚未达到 4ms；719/977/4096 全增长矩阵和完整 OFF/DEEP 对照未全部执行。
- 性能候选 DLL 与最后恢复构建 DLL 不同，四个关键光照 shader 与测量候选一致。旧候选性能不改标为最终 DLL 的新跑分。
- 接入前独立核对四模块、发布源码、内嵌 runtime/DLL/shader；随后分开记录 MC 编译、CPU 测试、离屏原生光照、隐藏完整地形和最终打包结果。

本轮已接入和执行验收；功能、性能、未执行项分别记录，不把定位完成写成性能通过。

### 独立身份核对

`rtxpt-714-audit-evidence/check_identity.py` 的 16 项检查通过，结果在同目录 `file-identity.json`。四模块发布 JAR 长度和 SHA-256 匹配发布 manifest；sources.jar 全部 Java 条目与当前 API 源码一致（api 272、core 448、nvidia 23、rtxpt 26），内嵌 runtime、DLL、四个关键 shader 和 SDK header 匹配，撤回的实验不在最终 runtime 中。API 工作区干净，未写入 API 源码或 Maven Local。

最终 DLL SHA-256：`53fe20a6218e2ec669a51e7bbb2c1d87a1d381ea3bb30fed13d63c34f5cb8321`。旧性能候选为 `738a38a367be4175c7eb894a82f6510004764f46fcb19317dbedda7fcd54e5ee`，两者不同；runtime ZIP 为 `ffe1c86efc1c6bfa1b1176af1b2411dc2386f72d49560b126e42e68267927a16`。

### F01～F10 对照

此表区分读到的实现、发布方证据和本项目实测，不把定向检查写成完整矩阵通过。API 内部未展开的 fused 源遍历／阴影时间仍未展开。

|项|实现核对和当前证据|边界／结论|
|---|---|---|
|F01 coverage|`rtxpt_retained_scene.inl` 分离 coverage 与 native geometry invalidation；当前像素候选求交，动态候选标记保留；本轮 smoke 检查首次分类及第二轮透明往返|本轮小场景通过；不替代所有 mip／共享用户的大场景矩阵|
|F02 局部几何|兼容网格 clone/refit，新旧 generation 分离；TLAS 依据地址／变换／候选 flags dirty；本轮同拓扑替换实际 refit 增加且 BLAS build 不增加|兼容局部路径通过；4096 mesh 等增长边界未全验|
|F03 payload|常驻未变纹理引用、generation／parent-generation patch、PacketPool；源包及 runtime 发布身份一致|实现存在；整个固定局部更新增长矩阵未补齐|
|F04 准入和退休|trySubmit 包含准入 scope；admitted 入口不重复 resourcesCanUpdate；每轮退休最多 2 代、每代最多回收 4 mesh；graphics／compute 都完成后交容量 32 的后台 reclaimer|后台析构成立；MC 移动 session 的同步 RESOURCE_RETIREMENT 仍见 34.8667ms 最大墙钟，不能写成完整长尾达标|
|F05 属性／metadata|稳定数量走 dirty instance／baseline／color 局部上传；结构变化才重建映射；本轮角点保留／无全局属性 clear 检查通过|局部增量保留；不宣称所有扩容／删除组合都重跑|
|F06 fused＋RR|最终为串行 fused 双信号＋真实 GI RR；packed-order／并行队列实验撤回；本轮实际 RR 和两张 HDR plane 通过|候选更新帧 GPU P50/P95=5.010016/5.606112ms；最终包 MC 稳定完整光照 P50/P95=7.206400/9.270560ms，DEEP；4ms 和 MC 180 FPS 均未达|
|F07 协议／故障|`RtrCompletedFence` 的 UINT64_MAX 读取设备原因、锁存首故障并抛错，不推进完成；protocol ring 256 条、snapshot 锁内无 driver 调用、旧 session token 失效；本轮跨线程 snapshot 和 OFF 通过|未制造 TDR；异常完成／首故障／后台释放依赖发布方可控 self-test 的原身份|
|F08 诊断|沿用 v4 包含／独占墙钟及实际线程 CPU；新增维护 CSV、独立协议 CSV、慢帧 Java 栈及 direct draw 参数；2 项 writer 自检通过，70 项 CPU 测试通过|MC OFF/DEEP 全场景开销对照未全跑；只记录真实范围，不虚构 shadow 子阶段|
|F09 组合正确性|本轮公共入口覆盖 sparse 源、实例／材质／mesh／纹理变更、连续 RR、12 个 fresh sequence／revision／clock／attribute identity、raw 和 OFF|离屏通过；完整地形／移动／山脊／尺寸通过；修正 gametest 等待条件后彩灯／实体单独补验通过|
|F10 联合验收／交付|四模块与源码身份已核对；本项目编译／CPU／离屏、隐藏完整地形、修正后彩灯分别记录；最终 build verifyRendererRuntime 成功|719/977/4096 全矩阵和完整 OFF/DEEP 仍不完整；不能宣称 F01～F10 全通过|

### 未变输入的信号复用

`rtxpt_native_lighting.h::Dispatch` 新分支在内置 evaluator、相机／场景／源／属性不变时复用原始光照信号，但每帧仍重新执行 RR、编码和新输出身份；变化时失效。比较不含 clock words 76～79；内置 shader 仅声明 clock、没有读取，extension 路径也不进入复用。这与直接拿旧成品帧不同，但复用帧没有执行新的光线 dispatch，不能将其成本当作真实更新帧。

本轮显式设置进程环境 `RTR_RTXPT_DISABLE_SIGNAL_REUSE=1`，不靠该分支证明生产光照的每帧预算。发布 290.63 FPS 是原候选夹具全体帧吞吐，不能代替其更新帧 5.01ms，也不能代签 MC 180 FPS。超过 7ms 的 16 帧占全部帧 0.1834%，占 600 个更新帧 2.6667%，全部属于更新帧。

## 本次采集计划（运行前固定）

1. 最终 7.1.4 制品；strict 预编译 shader。禁用未变输入信号复用，避免把复用帧和真实光照 dispatch 混为一谈。保持双 HDR、半宽半高和真实 RR，不使用 FG/MFG。
2. 先取 GPU 初始占用；高于 10% 或未知时不按绝对 FPS 判断达标。所有测试使用 10 GiB Windows Job；Gradle 无常驻 daemon。
3. 离屏 smoke：2560×1600 逻辑宿主、1280×800 光照、RR/raw、局部 mesh refit、纹理 patch、coverage 往返零 AS、独立线程协议 snapshot、统一 OFF 冻结。
4. 一次隐藏完整游戏：彩色灯／实体，完整地形静止／移动／山脊，1920×1080↔2560×1600 尺寸往返；记录原版 260 无上限、VSync、有效 throttle。真实前台全屏留给用户安排。
5. CPU／GPU／资源维护计数沿现有有界异步文件输出。成本线程独立读取协议 ring；2 秒在途帧保存当时 Java 栈及稳定 direct draw 的 pipeline／program／顶点及索引 buffer／参数，不做 GL 查询。协议环记录覆盖次数。采集总开关 OFF 后停止新采集。
6. gametest 实时窗口及 phase 回合等待由独立 test-only watchdog 约束，超时 10 秒后保存线程栈并终止该测试客户端。功能失败、设备异常或预算超限先留证收尾，不在相同失败二进制上重复整场验收。
7. 分别报告编译、CPU 测试、离屏图形、游戏功能、性能及最终打包；不以旧候选 DLL 的数据冒充最终制品的新实测。

### 首次 smoke 的断言口径修正

首次新增测试把初始不透明材质转为动态 coverage 时的 TLAS 也要求为零，实测 BLAS build/refit 不增加，但 TLAS 从 5 变 6，因此断言失败，原日志及 XML 保留于本目录 evidence。核对 F01 原文允许静态表示转动态候选的一次必要分类转换；源码链为材质 coverage 更新 → HostCoverageCandidates → PrepareNativeCandidateFlags → HostRayFlags 首次变化 → nativeTlasDirty。此后候选标记保留，不会随透明／不透明来回关闭。测试改为记录这一次转换，再执行第二轮 alpha 往返，要求转换后的 build/refit/TLAS 全部零增长。未修改 API，也不通过删掉持续动画检查掩盖问题。

## 本项目实际执行结果

- 编译：主源码和 gametest 编译通过。CPU 测试 70 项，失败／错误均为 0，包含新增独立协议记录器去重、token 切换、卡住帧返回前留证和重复错误有界检查。
- 离屏：最终发布 7.1.4，2560×1600 逻辑宿主／1280×800 两张 RGBA16F；真实 GI RR、raw、12 个 fresh 输出、三色 sparse 源、局部 refit、coverage 分类后连续动画零 AS、纹理 patch、无全局属性清空／动态 device drain、独立 protocol 与 OFF 通过。
- 游戏完整地形：`run-client/clientGameTest/diagnostics/render-cost/20261104-205853`。隐藏窗口从创建起不可见，GPU 基线峰值 0%，驱动 621.01，原版 260 无上限、VSync=false、throttle=NONE。静止、移动、山脊及 1920×1080↔2560×1600 往返完成，输出始终双 HDR／半宽半高／真实 RR，介质和 FG/MFG 关闭。
- 彩灯：首场因测试等待谓词失败而退出，不能改标整场全绿。修正后只补验彩灯，最终 `color-passed.log` 为 BUILD SUCCESSFUL；掉落光源显色／移动／删除、装备、火焰／闪电／粒子、信标和月光断言完成。添加魂火把时 85,262 像素变亮、80,126 像素蓝色占优；删除后对应差异回到 0。
- 内存：完整地形进程树峰值 8.102 GB，最终彩灯补验 5.929 GB；均在 Windows Job 总预算内。客户端已退出，没有部署启动器或修改玩家存档／配置。真实前台全屏和主观画质验收未执行。

### 游戏性能（DEEP，禁用信号复用）

|正式窗口|FPS|帧间隔 P50／P95／P99 ms|最大 ms|>50ms|
|---|---:|---|---:|---:|
|谷地原版|792.30|1.073／1.865／2.432|8.797|0|
|谷地 RT，720 mesh／549936 三角形|104.69|8.266／15.604／16.772|22.536|0|
|移动原版，236 格|700.09|1.257／2.277／3.629|21.537|0|
|移动 RT，968→2075 mesh，236 格|72.57|10.885／38.822／60.891|129.088|21|
|山脊原版|775.28|1.144／1.862／2.370|6.380|0|
|山脊 RT，1595 mesh／1074500 三角形|120.22|7.829／13.657／14.891|22.738|0|

此为本次最终 API DLL 上的 MC 实测，原始逐帧数据在 `run-client/clientGameTest/benchmark/api-714`，摘要及输入哈希见 `rtxpt-714-audit-evidence/terrain-analysis.json`。该轮为 DEEP，逐射线统计开启；没有完整 OFF/SUMMARY 对照，不能外推普通模式达标。7.1.3 与本轮同时发生驱动和 API 版本变化，不能把差异全部归给某一个改动。180 FPS 目标未达到。

## 本次根因链与未闭环点

1. **旧 49 秒 GL 长调用本轮未复现。** 五个超过 2 秒的独立在途帧样本都落在新 native session 的 `RtxptNative.create` 冷启动，非旧 GUI draw 长调用；冷启动单列。当前协议录制无 error 事件，不能由“没复现”反推旧故障唯一原因。JFR 仍有普通 GL draw 栈采样，那是采样位置，不等于 shader 执行时间或新驱动故障。
2. **稳定场景先被 GPU 预算卡住。** 谷地 session 1（去前 6 个 sequence 的 GPU scope）完整光照 P50/P95=7.206400/9.270560ms；fused dispatch=3.588736/6.120096ms，真实 GI RR=2.867168/3.144000ms。各 scope 分位数不能相加。完整光照自身已高于整帧 5.56ms，更高于 4ms 光照目标，宿主再快也不能据此得到 180 FPS。
3. **移动还有资源更新长尾。** session 2 的 UPDATE 提交 556 个样本，P50/P95/P99=2.9819/35.5332/55.3106ms，最大 98.817ms；STEADY P95=1.756ms。最慢 sequence 304 中 ACCELERATION 墙钟 71.1017ms、UPLOAD 9.3712ms、RESOURCE_INDEX 4.7968ms，非 Java 属性查找数十秒。该 session 新流入和替换很多真实地形网格，实际 BLAS 968→2621、TLAS 1→261、后台 release 完成 561，末次 pending=0；不能仅凭这些数量宣称全是重复构建。MC 区段替换保持稳定 renderer ID，未变内容不重传；没有为了压数字丢场景。
4. **退休的旧大链条已改善，但不能说完全消失。** 同步 RESOURCE_RETIREMENT 最大 34.8667ms，UPLOAD 最大 41.7954ms。每轮工作数量有界并不保证每次 driver／allocator 调用耗时有界。精确到 driver 分配、队列等待等更底层原因还需要对应 native 栈，当前录制只证明这些实际阶段，不能编造更细原因。线程 CPU 为 0 的短／等待 scope 也不能当作绝对零工作；Windows 线程 CPU 采样粒度和 -1 不可用值分开保留。
5. **彩灯失败是两处验收条件问题，均已修正并补验。** Fabric 默认 `waitForChunksRender()` → `waitForChunksRender(int)` 传 true，先要求完整方形全部 FULL；原版 `ChunkTrackingView` 排除视距角落，等待不可能满足。改为原版跟踪范围完整性后，第一次独立补验又碰到我复用 helper 的固定 300 区块门槛，而独立彩灯视距为 5。移除该门槛，用实际缺失区块数＋渲染队列稳定，再保留 Fabric 的光照队列／section dispatcher 检查。最终日志：loadedChunks=157、renderDistance=5、missingViewChunks=0，随后全部彩灯断言通过。原始失败、第一次修正失败和最终通过日志分别保留。

诊断边界：本轮 MC 成本队列丢 4,925 行，scope 违规 0；JFR DataLoss 0。协议注册后保留段 ordinal 无缺口，但部分 token 首次注册前的事件已被原生 ring 覆盖，不宣称从 session 创建起完整无损。原生 ring 累计 overwritten 与观察者漏读是两件事，均保留原值。

结论：7.1.4 的关键修复可以接入，基础功能已通过本项目定向验收；**高帧率、更新长尾和完整 F01～F10 矩阵仍未通过**。移动 UPDATE 混有真实流入，不能全部归为 1～4 mesh 普通局部更新。API 源码保持只读。

## 新批次交接与最终打包

用户要求不使用旧文档，因此以本轮证据新建独立完整入口 `rtxpt-714-followup-api-handoff.md`，N01～N09 一次列全目录、根因边界、修改范围、责任与验收；旧需求及证据保持历史原样。没有重复启动已完成的完整地形验收。

最终 `build verifyRendererRuntime` 成功，退出 0，耗时 57.467 秒，Windows Job 进程树峰值 1.654 GB；四个 7.1.4 模块哈希与独立审核一致。主包为 `build/libs/mcvulkanrt-1.0.0.jar`，源码包为同目录 `mcvulkanrt-1.0.0-sources.jar`。最终包流式身份核对结果见 `rtxpt-714-audit-evidence/package-identity.json`。未部署到启动器，未覆盖玩家配置和存档。

最终主包 SHA-256：`eecd9f653a465b094d7d2872755c8cc8cfd0a2e5dbf02c546d1e19e18fa6bd67`，845495083 字节；源码包：`86bb1d43913f9dae587d3d1fc6ff7d6c196fa8dcc748045029b36d038a868861`。四个内嵌模块只比 Maven 原件增加 Fabric Loom 的 `fabric.mod.json`，因此整 JAR 哈希不同；已流式比对全部原有条目内容一致，新增元数据版本均为 7.1.4，并确认声明与 renderer.version 一致。70 项 CPU 测试零失败、零错误、零跳过。身份检查进程树峰值 0.037 GB，退出 0。

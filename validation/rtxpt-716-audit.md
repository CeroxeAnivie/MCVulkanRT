# 7.1.6 消费方审查与主线接入

2026-11-05。API 工程 `<local-root>\code\APIs\RTRendererAPI` 和 Maven Local 全程只读。本文件是本轮新审核记录；旧报告、旧交接不追加。完整 API 要求仍使用 `rtxpt-715-code-root-api-handoff.md` 的 P01～P09，没有另起重复需求批次。

## 当前结果

制品与源码身份核验、主源码／gametest 编译、78 项 CPU 测试和 12 个 fresh 离屏输出已通过。主线已切 7.1.6，完整游戏验收尚在进行，不能把这些局部通过写成最终全通过。首场游戏验收的 GPU 初始占用 100%，首帧 admission 超时；已定位并修正 MC 的等待计时，按用户要求等待其他 GPU 任务结束后复验。当前没有纯净收益结论，也尚未完成最终打包。

## 发布身份和证据边界

- API 源码提交 `38158f88cd6130dcff5de428a787886135aee16f`；审查时 HEAD `df789471f1e2ad841bfb660be04e02634eb25556`，后者仅新增交付凭据，生产源码不变，工作树干净。
- DLL SHA256 `ce9c1c65fd4abf3e851a4f73d206dfc70bcbfce4f4fcbc07e00ff2a4ed281868`；runtime ZIP `71dc9079ff49356ee0842901802dc0f565c1403230592fb7b5a6832a5de1dbc0`；PDB GUID bytes `42b75afe1d929142be32e164448828b6`、age 237。
- 消费方独立执行 1763 项身份检查：21 个发布文件、115 份发布生产源码、四模块 sources.jar 与当前 Java 源码、runtime ZIP 及其 1620 个条目。公共 renderer-api 的 537 个 class 与 7.1.5 逐字节一致。见 `rtxpt-716-audit-evidence/file-identity.json` 和可重跑的 `check_identity.py`。
- 对照制品保留为 `rtxpt-716-audit-evidence/mcvulkanrt-715-mc-fixed-baseline.jar`，SHA256 `5261fcd5352c9914101b574f852c03c5ced0d7cf3ed4ea473fa9f460f375b466`。它包含上一轮 MC normal／tangent 和诊断修复；不使用更早未修 MC 的 7.1.5 冒充对照。
- 发布方最终 DLL 有 8 份当前功能凭据，另有 23 份历史功能凭据；最终性能只覆盖 3 个不同格，缺 33 格。完整 36 格、CPU／GPU 预算以及冷暖／尺寸变化／取消分布尚未全部完成。GPU debug validation 本机不可用，不能记为验证层通过。
- runtime 的 `NRD.dll` 同时变化。因此后续整包对比只称 7.1.6 整包收益，不能全部归给资源架构代码；历史候选的等价图或性能也不改签为最终 DLL。

## 代码审查：旧热点究竟改在哪里

|旧根因|7.1.6 实现及判断|仍需确认的边界|
|---|---|---|
|渲染线程为 vertex／index／BLAS 分别分配 committed heap|`rtxpt_resource_arena.h` 后台创建共享 heap，16MiB 页、64KiB 单位、2GiB 总上限；`rtxpt_memory_resources.inl:88` 在修改 resident scene 前整批预约，virtual resource 绑定 placed storage。小 mesh 按最多32项／1MiB事务页合并。根因路径确实改了|virtual 对象创建、prebuild、placed bind、descriptor 和上传仍有实际成本；defer 等待仍属于完整请求，不能从分母删除|
|双 buffer 精确尺寸匹配、池满长期保留不适用项|buffer 改 best-fit 容量匹配，allocation-info 有界缓存；buffer／BLAS 对象缓存各64项／64MiB，有界淘汰交后台释放。BLAS 对象 refit 兼容仍严格检查，底层存储由 arena 独立复用|要验证真实不同尺寸流入及长期回稳，不能用同尺寸池命中代替|
|每退休代只处理前8个 mesh|`rtxpt_retained_scene.inl:390` 保留 `recycleCursor`，每次有界续跑，第9项之后不再永久漏过|每帧处理仍有预算，积压、reader 和后台队列都要看，不能仅凭末次 pending=0 下结论|
|metadataDirty 导致 instance／geometry 名称及映射全表扫描|`rtxpt_scene_delta.h`／`rtxpt-metadata-delta.patch` 记录插入、删除和真实 dense slot 迁移；`rtxpt_native_lighting.h:396` 按 journal 更新属性|首次建表、实际全局重排仍需处理相应范围；不宣称整个 SDK 再无全表工作|
|无 normal map 仍补算缺 tangent|native importer 按真实材质依赖决定；`RtxptDelta.java` 在后续启用 normal map 时补受影响 mesh variants|保留缺 normal 正确兜底和 normal map 切换；MC 已截取的最终 normal／tangent 继续复用|
|独立 BLAS build 被不必要状态依赖串行化|`rtxpt_retained_scene.inl:676` 先组织独立 job 和依赖，统一 clone→refit 屏障后执行；保留必要 scratch 和资源状态屏障|独立 BLAS 批量调度不等于 shader／真实 RR 达到4ms|

Java 的 `PreparedResources` 仅复用同一不可变 request、同一 scene 的准备结果；新 request／scene、commit 或关闭会清除。资源准备不足返回 `SCENE_UPDATE_BACKLOG`，不接受帧、不半发布。MC `TerrainRenderer.presentCurrent` 原本就重试同一 request，并核对 sequence／revision／attributes／clock，因此协议可衔接。两个 reader 的完成事件和 storage lease 仍随 retirement／cache 保活。

P01／P04 的主要代码改动具备接入基础，P02 的生产 GPU P95≤4ms 明确未达；P03／P05／P06／P07／P08 不能用接口存在替代完整测量；P09 身份可核对，最终性能矩阵仍缺。没有因为发布方标记“非性能部分完成”就把整批性能目标签为完成。

## 本轮 MC 改动和首场失败

`gradle.properties` 切换四模块至 7.1.6，许可清单同步版本。沿用 MC 原生底图、半宽半高双 HDR、稀疏源、确定性一跳 GI 和 GPU 合成；GI2／距离6／强度0.35，真实 RR，介质和 FG 关闭，不创建 Vulkan RT 世界。

`TerrainRenderer.collectDiagnostics` 接入 `resourceArenaStatistics()`，随原有有界异步快照写 `rtxpt-arena.csv`，记录 heap／lease／free／largest-free、预约／defer／容量拒绝、池命中和淘汰。只在诊断开启时按原采样频率查询，渲染线程不写文件；这些容量不是物理 VRAM。OFF 仍走统一停采和有界收尾。

首场失败日志 `build/api-716-audit/deep-acceptance-20261105.log`，录制 `run-client/clientGameTest/diagnostics/render-cost/20261105-202051`。`DEVICE_INITIALIZE` 3.5244797s，首次 `SUBMIT` 3.6606659s；MC 却在首次 trySubmit 前启动2s deadline。7.1.6 首次资源准备返回 defer 后，调用方立即判超时，没有给后台准备完成后的重试机会。arena 快照已有6页、96MiB空闲、0 leased、1次 defer、0容量拒绝，不能把这次失败写成 arena 已耗尽。

MC 修复为：从首次真实 defer 返回后启动 admission 的2s有界等待，接受之后单独启动输出完成的2s等待。没有调大 timeout，没有把普通更新从计时里删掉；`ADMISSION` scope 仍包含首次同步初始化及全部重试。原始失败保留于 `rtxpt-716-audit-evidence/first-admission-failure.json`。目前只确认计时缺陷已修代码，是否还有异常等待由空闲复验决定。

## 验收条件

所有构建／测试／客户端经过 Windows Job，进程树限10GB，Gradle `--no-daemon`，严格预编译与禁 signal reuse。隐藏游戏目标2560×1600、光照1280×800，260无上限、VSync关闭，记录实际 throttle；不显示、不置前、不切用户真实全屏，不部署启动器、不覆盖玩家配置或存档。真实前台全屏、通用36格和长期压力分别标注。

已执行：`tools/Invoke-716Checks.ps1` 的 compile、native，以及首场失败的 deep。等待 GPU 空闲后继续完整冷启动／地形／236格移动／山脊／尺寸往返／彩灯／运行时OFF，另测 SUMMARY／OFF，最后 build／verifyRendererRuntime 与最终包身份。性能仅在初始 GPU 全部采样≤10%时计算与最终 MC 修复版7.1.5的历史收益；否则仅报告受干扰热点，不算纯净 FPS 收益。

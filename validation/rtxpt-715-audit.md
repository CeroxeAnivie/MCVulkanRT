# RTRendererAPI 7.1.5 审查、主线接入与实际游戏验收

2026-11-05。7.1.5已接入主线，API工程与Maven Local全程只读。旧7.1.3／7.1.4审核、证据和交接未改写。新批次唯一入口为 [7.1.5完整交接P01～P09](rtxpt-715-followup-api-handoff.md)。

## 1. 最终结果和采样条件

主源码／gametest编译、72项CPU测试（0失败／错误／跳过）、离屏12个fresh输出通过；隐藏完整地形、236格移动、山脊及1920×1080↔2560×1600尺寸通过。首场彩灯退出计数失败、OFF首次测试框架会合超时，均保留失败证据，修复MC侧实际原因后补验通过。

最初用户保留其他GPU任务，受干扰DEEP／SUMMARY／OFF各完整窗口已经采集。后来用户明确GPU已空闲，要求立即中断旧任务、全部性能重测；查询时旧打包已完成，没有遗留构建。随即重新串行采集DEEP／SUMMARY／OFF完整性能，未重复彩灯和离屏功能。**收益与旧热点最终判断以新建的 [干净重测收益表](rtxpt-715-clean-performance.md) 为准**；busy分析保留，不混入收益。

固定路线：MC清晰底图、1280×800双HDR（宿主2560×1600）、紧凑sparse源、确定性一跳GI2／6格／0.35、真实GI RR、gain独立、GPU合成；介质与FG/MFG关闭，不创建Vulkan RT世界，不走旧beauty。严格预编译，`RTR_RTXPT_DISABLE_SIGNAL_REUSE=1`，每帧校验sequence／revision／attribute generation／clock。原版260无上限、VSync=false、正式场景throttle=NONE。驱动621.01。全程隐藏窗口，不切用户前台或真实全屏。

全部重任务串行、Windows Job总预算10GiB、Gradle `--no-daemon --offline`；本轮未发生JVM崩溃。推崇合适的“歪门邪道”，复用MC已计算的模型、姿态、动画、染色和场景结果，保持所需语义，不缓存旧画面冒充优化。

## 2. 审查与发布身份

|项目|身份|
|---|---|
|API commit|`729f0e9a352c8fe2ec9cda330028b5c398ce6e6c`，审查时工作区干净|
|7.1.4 commit|`cb4f314c2d164fec0a954296ef1a40f4d989791a`|
|DLL SHA256|`190f107aec92100823589730b323372d02fe812dafecb3a262651e753eb89409`|
|runtime ZIP SHA256|`d96b618a782c29530aad947aff9f6936ae2a215ba4f0eb8de77be03eb4a126f8`|
|发布manifest SHA256|`d668f35d1ad48330fe9313250158c5829ceb4d9464c18b8c934b18534cc7af0b`|

四个同版JAR／sources、runtime、DLL、shader和关键源码的61项身份检查见 `rtxpt-715-audit-evidence/file-identity.json`。发布方最终DLL性能窗原为0；历史36窗和三规模组合保留旧身份。最近历史完整GPU P95=5.400128ms不是最终DLL成绩，未达4ms；本项目MC新窗口也不自动补齐通用36格矩阵。

审核入口：API的 `docs/consumer-agent-handoff.md`、`docs/quality/resource-latency.md`、`docs/release-resource-latency.md`、`docs/quality/optimization-closeout.md` 及release JSON。此前API会话禁止重跑的记录只作背景，本用户已明确另行要求MC接入验收及清空GPU后的重测。

重点核对：32固定槽后台释放，准入移出descriptor reset／AS查询／最后析构；删除实例后保活detached node／mesh／BLAS／bindless到graphics和compute所有reader完成；RR八资源evaluate-local标签仍由command list保活。winner历史仅作候选种子，本帧重新验证receiver／source／遮挡并继续保守遍历；DEEP统计下不走该seed优化，模式差异不能全算计数原子开销。

## 3. MC修改与实际失败

- 四模块统一7.1.5。native CSV接v5 resource／generation／reason／bytes／attempt／mode／ordinal，unsigned资源ID；新增pressure、独立CPU active／completed飞行记录，首次submit前注册monitor。协议记录补注册ordinal与missed。OFF清注册且不继续取诊断快照。
- 两项新CPU测试验证调用未返回也留证、unsigned身份与失效monitor错误有界；离屏增加初始化前独立monitor。当前报告说明已从v4改v5，旧录制说明不改写。
- 彩灯首场在退出世界源计数归零处失败。先查MC disconnect和Fabric close顺序，确认断开回调之后仍可有旧世界末次capture；END_CLIENT_TICK按当前client.level同步方块／动态光world identity。保留断言，补验 `LIGHT_WORLD_TEARDOWN_OK`：level=null，block／item／particle源全0。
- 彩灯补验亮像素17862、蓝色占优15682，移除后均0；实体／装备／粒子／信标／月光断言通过。已视觉检查蓝光落点及移除截图。
- OFF首场watchdog halt124：render／test等Phaser，server等task semaphore，无卡住的API native调用。先恢复phases，保持testThread=null，等game threads到barrier后再恢复测试线程；不额外放行permit。补全watchdog线程栈／Phaser／permit状态，完整OFF补验通过。
- 初次DEEP整场退出1（彩灯收尾），不能写成整场全绿；地形／移动／山脊／尺寸及彩灯功能的通过记录仍有效。OFF首次失败也不从记录删除。

## 4. 执行清单

|运行|结果|Job峰值GiB／墙钟秒|
|---|---|---|
|compile|主源码、gametest、72 CPU、runtime核对通过|1.996／45.829|
|native|RR／raw、12 fresh输出、refit、纹理patch、分类后coverage零AS、双monitor、OFF冻结通过|3.005／27.426|
|busy deep首场|地形／移动／山脊／尺寸通过，彩灯收尾失败，退出1|7.976／230.983|
|color补验|全部功能及退出计数通过|5.918／95.791|
|busy summary|完整三场景通过|7.943／230.115|
|busy off首次|无正式RT窗口；测试框架会合超时|6.552／127.130|
|busy off补验|修复后完整三场景通过|8.163／238.884|
|package|build及verifyRendererRuntime通过|1.786／104.826|
|clean三模式重测|完整逐帧结果、基线和收益见独立新报告|同一10GiB Job串行执行|

游戏隐藏尺寸 `RT_RESIZE_OK` 记录1920×1080和2560×1600；不等于真实前台全屏切换。正式RT窗口fallback／unexpected／reused均0；窗口waiting=0不等于每个request无defer，不冒称完整请求CPU口径。

## 5. 热点结论、边界和未完成项

旧714的覆盖分类／兼容refit本已修复，715保持有效。同步退休在本次移动路径已收敛；AS／上传／UPDATE仍需看新报告的分位数及极值，不能把降低的单scope最大值写成所有根因已闭环。最慢受干扰request有62～70个buffer／BLAS分配，属于真实批量流入，不能冒签普通1～4mesh局部更新。

真实RR与dispatch仍占光照GPU大头。`NativeLightingFrameFull`是光照区间，不涵盖更早所有资源提交；SUMMARY分层GPU缺测不记作0。OFF游戏不创建产品诊断录制；离屏运行时OFF切换验证准备／分配／资源统计与协议冻结。三模式FPS差异同时包含seed／统计执行差异，且独立进程动态实体／网格不同，不都归因于计数成本。

busy DEEP／SUMMARY丢MC成本行0；clean DEEP因原版对照帧率提高记录MC成本队列丢8361行，scope违规0，不能宣称全场诊断无损。正式FrameProbe逐帧性能窗口独立保存，native监视器missed、ring滚动和文件保留范围另见clean JSON，不能用ring overwritten代替观察者漏读。MC writer吞吐问题由MC侧处理，不塞进API专有需求。

旧约49秒GL draw从714起已未复现。本轮独立>2秒样本落在新session首帧Java准备或native create；冷启动仍产生秒级完整帧，不能排除后宣称启动不卡。OFF框架会合及彩灯退出均为MC问题，不归API死锁。

尚未全部完成：最终DLL的719／977／4096固定规模×稳定／动画／普通局部／真实流入×三模式36窗，完整请求生产CPU／GPU预算，长期池／物理VRAM压力，全部游戏运行时模式切换及真实前台全屏。180FPS和4ms目标不因定向功能通过而达标。下一批完整范围见新P01～P09，旧交接不追加。

## 6. 证据和交付

- 所有路径相对 `<local-root>\code\MCVulkanRT`；API只读目录为 `<local-root>\code\APIs\RTRendererAPI`。
- busy原始DEEP／color／SUMMARY录制：`run-client/clientGameTest/diagnostics/render-cost/20261105-{145137,145910,150127}`；clean路径由 `clean-{deep,summary}-analysis.json` 的recording字段记录。
- busy窗口 `run-client/clientGameTest/benchmark/api-715-{deep,summary,off}`；clean窗口另存 `api-715-{deep-performance,summary,off}-clean-20261105`。
- 执行日志 `build/api-715-audit/*.log`；首场OFF失败另存 `rtxpt-715-audit-evidence/off-first-failed.log`、`off-first-watchdog.txt`。分析器和输入SHA256在同证据目录。
- 最终 `build/libs/mcvulkanrt-1.0.0.jar` 和sources；`package-identity.json`记录最终哈希、72项CPU结果和四个内嵌同版JAR逐条目核对。Loom允许增加fabric metadata，不冒称整包字节等于原Maven JAR。

不自动部署到启动器，不覆盖玩家配置／存档，不自动监控新版本。

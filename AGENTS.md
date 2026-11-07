# 本机开发与验收约定

- 2026-11-07 最新修复循环：用户要求除非再次明确提出，否则全部测试隐藏窗口；不再自行打开人工窗口。按根因与 V3/V4 源码对比修复、同条件测试、报告完整收益/退化表后继续定位。保留全部离屏阴影、透明与实体语义，不以旧帧复用或降低质量换帧率；RTXPT/Donut/NVRHI 官方原文件不改，10 GiB 总预算不提高。本轮可见验收已结束于内存失败，不能标通过。用户同时要求宿主不访问外网；本机防火墙添加规则被 Windows 拒绝访问，尚未生效，不得声称已经禁网。

- 2026-11-07 最新人工验收：用户授权把当前全部工作上传 GitHub，并只启动一次可见、窗口化的普通地形创造模式客户端，允许指令，完全由用户人工操作，不接管键鼠。API 8.0.0 已以源码 161619d005667aa26584ba4bc006c5f00a6d9635、发布回执 efba904ace2c15e7eb400a42b88cd39de44e7e24 上传 GitHub 并覆盖 Maven Local；正式 renderer-rtxpt JAR SHA256 为 5a9c379e7b41ee6a1b87e265c6de75a8f636688c020d3e7c033dc181c39195b9。API 预编译和发布身份检查已通过，覆盖下文旧的 DXC 回退状态；MC 画面与整体 FPS 尚待本次人工验收，不据 API 检查声称恢复。保留当前分支，不新建 worktree。

- 2026-11-07 最新交付硬规则：API 与 MC 最终成品禁止运行时后编译，包括首次启动、材质变化和配置变化触发的 shader/native 编译；不能用本机预热缓存代替可分发预编译制品。当前正式 8.0.0 已实证会回退 DXC，尚未满足本规则。API 如需修改，保持版本 8.0.0，先全量提交并推 GitHub，再覆盖发布 Maven Local；主线必须核对新制品并重新验证。禁止新增 RTXPT 内部补丁的既有规则仍有效。证据和待解决边界见 validation/precompiled-runtime-contract.md；无有效 8.0.0 MC FPS 或视觉矩阵通过结论。

- 2026-11-07 视觉恢复验收澄清：用户不要求逐像素或全部渲染数值逐位一致；要求人眼看起来保持旧效果、光照／材质／光路正确且高性能。旧噪声、明显模糊、闪烁、漏光、亮度和UI回归须实际消除；不能用提SPP、降分辨率／质量或生成帧倍数冒充恢复。API输入／资源／生命周期契约仍准确验证；不影响观感与正确性的上游正常精度差异如实记录，不单独阻断交付。完整画面与同条件整体性能验证继续必需。

- 2026-11-07 最新唯一内部补丁例外：用户明确允许修复原版编译进度弹窗。仅允许 `SampleCommon.cpp::ProgressBarStart` 在 `HelpersIsNonInteractive()` 为真时不创建进度窗口；交互模式保留原行为。该补丁须独立留档、精确校验官方基底及改动范围，并在构建来源中明确记录；官方源码导出保持只读。此例外仅覆盖下文针对这一处的零补丁禁令，不允许修改 RTXPT 的渲染／光照／采样／降噪算法、其它原文件或默认策略，不允许新增其它内部补丁。尚未验证不得标为弹窗已修复。

- 2026-11-07 8.0.0继续执行：用户要求无兼容包袱、无冗余／绕弯，允许完整删除我们自己的旧Vulkan渲染路线。API只留renderer-api与renderer-rtxpt两模块；renderer-core、renderer-nvidia及旧演示不再构建或打包。诊断止于RTXPT调用边界，仅通过上游现有真实诊断接口延伸，不注入探针或访问私有状态。纯上游出图不是交付终点，全部受影响功能与整链性能仍须验证。

- 2026-11-07 当前执行授权：用户允许破坏性 API 调整，目标版本 **8.0.0**。继续把自有视觉、诊断及正确有用的性能修复外置到 API 桥接层；NVIDIA RTXPT 和其原生默认实现保持原样，构建阶段也不得重新注入。迁移后必须验证受影响功能和完整负载，不能把纯度校验、编译通过或局部数据写成画面／FPS已恢复。此前等待专项审查及7.3.5版本计划已被本条覆盖；审查已完成。API owner独占API生产源码，主工程待新契约及正式Local交付后接线，不切分支、不建worktree。

- 2026-11-07 最终补充：我们自己的全部“第三方”修复／增强一律独立在桥接层，禁止进入 NVIDIA RTXPT 本体；视觉、诊断、兼容、资源策略均无例外。禁止构建时 patch／文本替换／修改原 shader 或默认实现，也不把自有文件复制进上游源树再改其编译清单。独立 API DIY 可保留在外部，通过已证实支持的接入点工作；上游无入口时列明限制，不偷偷注入。

- 2026-11-07 用户最新澄清（覆盖下文过宽的职责禁令）：允许 API 侧提供独立 DIY 能力，包括自定义光照、亮度映射和诊断；不能只因实现位于 API 就判违规或要求迁到消费方。禁止把这些定制注入 NVIDIA RTXPT 本体；上游源码、核心 shader 与原生默认算法保持原版，通过其支持的外部接入／扩展方式使用。核心尽量上游、存在等价实现不得重复的要求仍有效，但与“是否污染上游本体”分开判断。
- 7.0.0 之后的视觉与诊断历史专项继续完成，明确区分 API 自有外部实现、向上游树复制自有文件、修改官方原文件及配置公开参数；不再把它们笼统归为同一种改动。用户要求先等专项查完；不按此前“API 不可有亮度策略”的过宽判断删除或迁移功能。

- 2026-11-07 最新架构铁规则：核心算法尽量交给上游 RTXPT／Donut／NVRHI／RTXMU；存在等价实现时必须直接调用，禁止重叠。接入方式必须遵循所锁定上游版本的官方文档／示例推荐行为，以具体来源为依据，不自行把某种接法称为官方推荐。必要时精确回退上游源码定制，不能为了保留自有方案而改变上游算法、默认策略或推荐生命周期。
- 责任边界：画风、宿主亮度映射、特殊衰减、光源组合、增益及合成等宿主策略由消费方承担；API 只做通用能力暴露、必要数据适配、资源与同步契约、错误传播，不能把消费方算法藏在 API 或构建补丁中。消费方扩展也必须走上游支持的接入／扩展方式；缺少等价能力或支持入口时，先如实列出差异与代价，不用自实现冒充原生，不擅自改变已要求的画面语义。
- 当前 direct-only 实际执行自有 RtrNativeLighting.hlsl，不能称原版 RTXPT 光照；既有 NEE／BSDF／MIS、灯光及资源补丁须区分实际执行范围、原版行为与必要缺口。先按新规则核对并收敛，再恢复候选构建／发布；不能把文档更新当成代码已迁移。回退只撤本批明确目标改动，不整仓 reset，不丢既有未提交工作，不切主工程分支、不新建 worktree。尚未验证的候选不得发布。

- 2026-11-07 剩余buffer分配已发现上游等价：RTXMU的Suballocator<AllocatorType,Block>本身提供通用字节分配/固定对齐/空闲区间复用/释放及锁，不限AS。原“RTXMU只管AS因此自管generic arena无重叠”的理由不成立，必须更正。API owner正在用Suballocator<Context,NvrhiHeapBlock>替换RtrResourceArena的bitmap/free-run/page搜索，Block只适配NVRHI heap/预算，Lease只保留未被上游涵盖的事务/独立offset租约及双队列安全；不留旧算法或双开关。JNI87fff0b…的小夹具结果为收口前中间候选，不是最终7.3.5，最终受影响检查/637步new必须基于替换后代码。六项定向末项关闭重开已PASS，进程安全退出后先固定class跑old637，之后新构建/新负载仍串行。

- 2026-11-07 去重范围与强度补充：用户明确仅检查已经接入RTXPT的链路，未接RTXPT的独立renderer-core/Vulkan不在本轮范围；“上游有任何等价实现必须调用上游，禁止重叠”是硬门槛，不是优先项，也不能用自写可能更快的猜测保留双份。剩余自有层须给具体上游缺口和最小职责，查到等价实现就替换并删除旧实现。7.3.5已删除上传arena/worker/lease/pack与4MiB/adaptive管理、BLAS placed/spare/eviction/cache，NVRHI原生RTXMU集成已通过构建，预算拒绝后恢复/上传重试/8轮上传字节读回等定向项通过。24步小夹具暖态mean1.619326→1.743287ms(+7.66%)、P954.5009→4.7781ms(+6.16%)退化，不能以创建27→22宣称性能改善；完整637步、正式发布及主线FPS尚未完成。三表见validation/managed-renderer-architecture.md。

- 2026-11-07 API分支新授权：用户要求“api等会全量合并到主分支，确保不丢工作，然后删除其他分支”。此条仅对API最终整理覆盖旧禁止切分支要求，主工程仍不切分支/不建worktree。API owner先在codex/resource-root-followup完成7.3.5生产/定向/通用旧新负载并全量提交，明确交还写入与重任务；主代理再合并main、全量推GitHub并确认保全后删除已全部包含的本地/远端其他分支，随后owner才发布新Maven Local和最终身份。已经代理fetch核对：API origin/HEAD为origin/main；各开发分支和main没有当前分支之外的提交，只有origin/dependabot/github_actions/gradle/actions/setup-gradle-6.4.1独有a9b9924（一条CI更新），最终合并时一并保留，禁止强删未保存工作。7.3.4仍不作为可用交付、不覆盖。

- 2026-11-07 新增性能验收要求：API去重托管改造后增加通用流式场景负载模拟，不引入MC/Minecraft/MCVulkanRT专名、类依赖或专用逻辑到API新增测试/数据/日志/报告。主线已从真实709格窗口导出build/renderer-audit/managed-creative-flight/generic-streaming-load-profile.json，内容为通用字段/数量：637帧/637事务，resident meshes1387..2910，mesh upserts平均8.546/P9533/max78，总5444；光源59次周期观测4882..18207；终点3662meshes/3318040tri/6636080verts。聚合removals不是mesh删除数，周期源观测不是逐帧增量，不能编造细分。API以通用生成几何/合法资源身份模拟相同数量级和流式操作，对照完整apply到fresh输出、各阶段mean/P95/P99与GPU/分配/预算，冷启动与稳态分开；模拟不代签实际180 FPS，正式GitHub→Local后仍做主线同709格隐藏实测。

- 2026-11-07 最新架构硬约束：用户要求“能给他托管的，要尽可能托管，绝对禁止自己写他存在的实现扩大维护面，我要薄且薄且高性能”。上游已有的上传、资源、AS构建/更新/回收优先使用RTXPT/Donut/NVRHI/RTXMU现成实现，删除被替代的自管池/包装，不再新增重复实现；仅保留上游确实缺失的语义/契约/预算适配，并用代码证明边界。已确认NVRHI自带NVRHI_WITH_RTXMU集成，禁止另造外置IAccelStruct包装。7.3.4源码0b0b0e43378ac095a5b68fca1eabcc1ed823f060已推GitHub、Local已发布但未做最终Local身份，收到新要求后停止，不接主线、不覆盖该版本；原API owner在当前分支改7.3.5，先移除新增稀疏自有arena上传及4MiB裁池破坏复用策略，再核现成RTXMU集成。主线仍7.3.3，无新MC启动；移动180 FPS目标与同709格隐藏验证继续有效，不以托管程度或微基准代签实际FPS。

- 2026-11-07 当前追加授权：用户要求“快修啊，修到数据有效为止”，覆盖下方不启动第三轮的停止点。继续修正创造快飞并隐藏重跑，直到取得真实足量位移、RT当前帧完整和成功退出的数据；不得删除64格断言或用旁观者冒充创造模式。正常地形/创造/指令/16视距/2560×1600，DEEP，无CU、不抢焦点、不切分支/新worktree；不启NMT/VMMap/census。每次保留独立RunTag、初始GPU基线与失败证据，完成后给三组表。

- 2026-11-07 当前目标进一步明确：用户要求“赶紧修复到移动180fps，循环定位问题修复最大头”。以相同真实709格normal/creative/16/2560×1600隐藏路线迭代，先修最大头再MC实测，不以仅修异常/局部微基准/静止FPS作为完成。不得降低视距、分辨率、飞行速度或场景完整性换帧率。API owner已定位seq6357 SPARSE_UPLOAD22.5969ms，零碎NVRHI writeBuffer反复走STAGING_ACQUIRE（9.126/2.9016/1.8844ms），绕过现有持久映射uploadArena；正做整批规划租借+GPU fence回收。SPARSE_REGIONS临时unordered_set逐cell堆分配，正改resident epoch+复用journal。另修receiver attributes 2次幂容量放大/扩容双块并存，补失败内存域快照。候选必须先GitHub全量→Local，然后主代理同路线验证；180FPS未达继续找下一大头。NativeLightingFrameFull跨独立begin/end命令列表，可含CPU发命令间隙，不等于纯GPU忙时。

- 2026-11-07 当前实际进度：managed-creative-flight已退出exit1，初始GPU1%。创造夹具真实飞行300tick/709格/转向72°、运动点均flying=true/onGround=false/collision=false，静止249.38FPS，快飞39.96FPS，移动无RT回退/旧帧复用。08:37:28终点1057chunks/3662mesh已收敛，但native/RT截图往返重开renderer后Native receiver attributes arena的CreateCommittedResource返回0x8007000e，整轮仍未通过。Job提交峰9.712GB（十进制，不是任务管理器内存）；限制脚本当前树预算9.5×1e9字节。原API代理已恢复，独占源码，查通用属性容量/重开压力及SPARSE_REGIONS/SPARSE_UPLOAD更新大头；主代理不并发重活。精确637帧API_JOIN均14.87/P95 40.56ms，Java submit均13.7514/P95 37.5719ms，实际GPU光照dispatch均0.92ms，不能拿局部微基准证明整体。完整三表和失败证据见validation/managed-flight-acceptance.md。用户继续授权修到有效，不在本失败点停止。

- 2026-11-07 最新停止点：7.3.3唯一修后隐藏重跑managed-normal-flight-fixed已退出；初始GPU0%，静止212.92 FPS有效，移动窗口201.69 FPS只移动5格，未达64格，验收失败，不能宣称快飞达标。无RT回退/旧帧复用，非JVM/native崩溃。代码根因及三组表见validation/managed-flight-acceptance.md。创造夹具改为服务端在等待地形前启飞/同步速度、空中就绪检查、原版输入控高，取消创造路线逐tick setPos并防止自动双击停飞；尚未运行此夹具修复。分析器新增移动距离/完成状态有效性，7项定向检查通过。正式7.3.3主包和四模块验证通过。只完成本次重跑，不自动启动第三次客户端；停在下一次启动前。API正式Local75/75，源码3c613625222322dcb05346fa6e551931d77a3738已先推GitHub，原CONTINUOUS语义不变，9项首帧guard回归通过。

- 2026-11-07 历史追加授权（已执行，结果及停止点见顶部）：首轮managed-normal-flight失败后用户要求“修复他再跑”。首轮08:05:42初始GPU2%，MC在首帧lightingPolicy因Continuous lighting requires SCENE_ANALYTIC without ReSTIR or radiance cache异常回退，未进入静止/快飞采样，无有效FPS；外层68.061s/Job提交峰5.178GB/exit1，非JVM/native崩溃。API原owner已恢复，修首帧CONTINUOUS/bootstrap契约并按兼容补丁7.3.3先GitHub后Local；父代理待正式交付后只重跑一轮相同隐藏验收，不CU、不改光照模式绕过guard。创造快飞显式启用真实flying并记录，分析器按movementOnly识别stationary窗口；普通路线不变。

- 2026-11-07 历史首轮启动授权（已执行，不可重复启动）：用户要求“给我隐藏窗口验收一次列表”，覆盖上一条人工启动前停止点。本轮仅一条隐藏MC启动链，7.3.2正常依赖、normal地形/创造/允许指令/视距16、2560×1600、DEEP、静止+300tick快速飞行；使用独立测试世界，不CU、不显示/置前/抢焦点，不重复旧矩阵，不启NMT/VMMap/resource census。RunTag managed-normal-flight；初始GPU由正式工具记录，忙时FPS只作观测。若客户端失败不自动重开；结束给三组表并停止。

- 2026-11-07 最新已执行停止点：用户要求“这次是我人眼验收前停下”。API宏观修复7.3.2源码/工具/文档e4c755398fda349d6789e83d0f826f10f048dc3f已先推GitHub，随后四模块Maven Local发布，package55/55、Local77/77身份通过；独立回执c32ab99009bab743d9476ae0bdd8ae176bcff1a7已推，API工作区干净。主线已接7.3.2，compileJava/compileGametestJava/jar/verifyRendererRuntime通过（88.630s、Job提交峰1.651GB）；包内四模块2129项payload与正式Local一致，仅Loom增加fabric.mod.json。最终JAR SHA256为8440ceb6602feaa56df38c05d2150d4c6b76846c7eebf86230109800a47aaf6f。稳定身份8项CPU已过；45k源/3300mesh整链均值13.456881→7.520794ms、P95 34.4202→11.6608ms，含FRAME/translation退化和GPU未完成边界见validation/managed-renderer-architecture.md。现已停止，禁止自动启动任何MC客户端（含隐藏），不用CU、不接管键鼠；等用户明确安排下一次人工启动，没有修后MC FPS/画面/客户端稳定性结论，不代签180/200FPS恢复。

- 2026-11-07 用户最新纠正以整体FPS为目标，授权API必要时大改宏观架构，并要求优先把已有能力交给RTXPT；暂停把7.3.2小修发布/开窗作为完成。最终局部候选mixed三段均值合计8.968997→8.864159ms，仅−1.17%，不能支持200FPS恢复。原API代理转端到端提交链/框架动态AS更新与稳定资源身份架构，原亮度代理仅只读检查MC上游身份/几何无效更新。主线保留已正式发布7.3.1直到新制品实际就绪；人工新亮窗授权尚未消耗，修好后仍按正常地形/创造/指令/窗口化且不用CU交用户验收。禁止切分支/new worktree。

- 2026-11-07 用户最新明确要求快速修复后立即人工验收：覆盖上轮退出后的停止点，授权原API子代理在当前分支修复三项（拓扑全局核对、BLAS资源周转、详细内存诊断热路径），必要定向检查后GitHub源码→Maven Local，主线接入并启动一次可见正常地形/创造/允许指令/窗口化客户端。不开新worktree、不切分支、不用CU、不接管键鼠；此次不启用额外NMT detail/VMMap/原生内存census或DEEP采样，保留HUD与summary日志。此次新亮窗授权尚未消耗；开窗后等用户自行验收。

- 2026-11-07 本轮人工运行已正常退出：manual-retained-update-memory / API7.3.1 / PID15256 / 会话21588 exit0，02:17:03 保存完成，BUILD SUCCESSFUL。唯一启动授权已消耗；不再启动客户端、不用CU、不切分支/新worktree。排除内存快照区间后433帧人工移动24.05945FPS，API_JOIN均值31.4349/P95 59.3989ms，GPU dispatch均值1.23226ms；代码根因及边界见validation/manual-performance-regression.md。7.3.1新增拓扑全局ReconcileFrontier已测regions退化，历史BLAS目标周转与本轮内存诊断叠加仍是热点，尚未修后验证，不自动构建/发布。

- 2026-11-07 单次人工窗口已启动，授权已消耗：manual-retained-update-memory / API7.3.1，客户端PID15256，初始GPU0%，窗口1600×1000，正常既有隔离世界、创造/指令、视距16、VSync关闭/260。主线verifyRendererRuntime四模块正式哈希通过，已启NMT detail、JFR、API memory lifecycle、进程树working set/commit与隐藏VMMap观察器；系统VirtualAllocation ETW启动被0x80070005拒绝，未取得ETW，不伪称成功。外层会话21588运行中，等待用户自行关闭后分析；禁止再次启动、禁止崩后重试，不CU、不控制键鼠。正式API源码81be83d92387aa65c5a035e8daaf4039ddd01a7a及回执ffab1b7886befe29a687e437009920b156864656已先后推GitHub，Local70项身份通过，JNI16b82de59926172a15b99b3550234c2e5d531e0eed5e247ecb19aa248a727560/PDB age266。

- 2026-11-07 最新覆盖停止点：用户确认GPU空闲，授权本轮只启动一次人工客户端，用户关闭后汇总根因、步骤延迟和表格。使用正式新修复制品，正常地形、创造、允许指令、窗口化，原隔离人工存档；不CU、不控制键鼠。启用NMT detail/JFR/GC/direct、API容量生命周期、进程树提交与working set，以及D:/VMMap分阶段隐藏快照；ETW只在确认无其他WPR采集时开启。一次启动后即消耗授权，闪退也不自动重试；关闭后分析，不再开第二窗。原“启动前停下”被此条明确覆盖。

- 2026-11-07 下次启动专项要求：用户明确要求以最高可用技术手段追查内存，可使用D:/VMMap。启动前准备匹配受测JNI/PDB、JVM NMT分类与调用点、JFR/GC/direct、API CPU/device-local/mapped upload/retired/pool生命周期和进程树提交/working set时间轴；按基线、增长/接近预算、释放后三阶段抓隐藏VMMap，必要时补本任务独立的VirtualAllocation ETW调用栈，不覆盖其他采集。区分任务管理器内存、提交、地址预留及GPU专用显存，不以累计量或不同时间峰值相加冒充驻留。采集扰动单列，不能当FPS收益；预算仍保持10GiB。此要求针对下一次获准启动，本轮仍停在启动前。

- 2026-11-07 当前执行与停止点：用户要求继续修复区域更新长尾及闪退相关根因，并在下一次启动人工验收前停下。原API子代理已恢复，继续当前目录/当前分支独占修改API，禁止新worktree或切分支。允许完成本批代码、必要定向检查、既定GitHub源码→Maven Local交付及主线编译/运行依赖核验；随后停止，不自动启动任何MC客户端（包括隐藏验收），不使用CU，等用户明确安排下一次人工验收。修后FPS、任务管理器内存与闪退稳定性未测不得代签通过。

- 2026-11-07 崩后分析与交付：manual-rebuild-resources五分片JFR恢复，原CSV未改，仅显式排除4个文件各1条末尾半行；JFR还有81个帧身份未落frames.csv，不能称全覆盖。保守人工移动2102帧46.7446FPS/帧间隔平均21.3928/P95 44.4529ms；API_JOIN15.2991/P95 34.4539ms、UPDATE12.3867/P95 26.4281ms；暂停272.64FPS不能代替正常静止。API诊断重复复制8192事件/1024 submission、GPU锁内最多4096条CSV再Java拆分已改为通用增量poll，旧snapshot保留语义。全JFR诊断栈累计分配权重24.965GB/32.19%，不是驻留；packet峰6.03MB，不能再套512MiB包解释本轮。API 7.3.0已按GitHub源码65810faff901330c455ff9f9a2550023dc2d7413→四模块Maven Local顺序发布，69项身份核验通过，最终记录6eacb196c184e10d47510c1ed1c33e2b223e9d17，原API子代理已停止。主线已接7.3.0及CPU/GPU poll、CSV缓冲复用；compileJava/compileGametestJava/verifyRendererRuntime与9项定向测试零失败，wall102.869s/Job峰1.820GB。详细表与边界见validation/manual-crash-diagnostics.md。区域更新长尾尚未修；G1提交失败已确定，native额外提交仍未分账闭合，不宣称闪退稳定性已解决。未重开客户端，无修后MC FPS/内存收益；无新亮窗、无CU、无分支/worktree切换。

- 2026-11-07 人工窗口已自行崩溃退出：manual-rebuild-resources、API7.2.3、初始GPU0%，正常地形/创造/指令/视距16，用户自行操作，无CU。客户端PID35608于本机00:48:29发生G1 virtual space提交2MiB失败，fatal位于GC Thread#1；Job提交峰9,519,140,864B，崩前private8,600,768,512B/working set5,221,859,328B。父wrapper另报Stack overflow，不覆盖客户端明确fatal。五份原始JFR repository已冻结并成功恢复diagnostics/recovered-cost.jfr；原CSV保留，分析只能显式排除并披露文件末截断记录，不能吞中段坏行。会话89488已经结束，不再轮询。一次亮窗授权已消耗，不自动开第二次；本轮失败，不能代签稳定性或性能通过。继续分析CPU/GPU/GC/资源驻留根因。渐变过强仅记录于validation/lighting-gradient-observation.md，不擅自修图或启动专项。

- API7.2.3正式交付：先全量GitHub源码d9e867d657670b2dbd4165f2e5491436d63652fb，再四模块Maven Local及38项身份通过，最终记录HEAD d514cbf219f2474c20e176d28a3498eb929d339a；受测JNI65124a82cb6f39dc7a1799b09292e08d3ac6bc2509ba0e8d7c489cb3049bd393。上传包改64KiB大包对齐、显式Arena生命周期，完整reset包在同步JNI资源导入成功后、稀疏初始化前释放，pending重试/借用期保持所有权；移除reset无用dirty预留及临时双树。API定向检查通过不代表MC性能已通过；暂存页新建和区域更新长尾仍未消除。报告<local-root>/code/APIs/RTRendererAPI/docs/quality/rebuild-resource-memory.md。

- 2026-11-07 最新7.2.2接入点：API已先全量GitHub、再四模块Maven Local，38项身份通过，最终GitHub HEAD 55dba3d4624bce2c199d70634d6e7817680c05d6；543个公开API class未变。主线四JAR及verifyRendererRuntime通过。mainline-hotpath-clean-flight初始GPU0%，隐藏DEEP快飞谷地322.93/移动75.60FPS，RT区段峰4323（旧2657），180目标未达。快飞后同一地形RT关闭/重新开启，在sparseLighting抛bad allocation，整轮BUILD FAILED、山脊未捕获；不是已通过验收。wrapper进程树提交峰9,504,124,928B贴9.5e9B Job限制，客户端采样峰private8.12GB/working set5.50GB，不能把末期回落值当峰值。CPU事务入口失败，不能称GPU OOM；正查重建峰值/所有权，不提高保护限制。完整三组表及均值/P95见validation/hotpath-flight-performance.md，缺项不补零。真实图集32550项oracle通过，快飞ATLAS均值2.5514→0.3147ms/P95 11.3019→0.8932ms。API仍由原子代理独占生产源码；SDK都在D盘根目录，路径已再通知两个子代理；禁止切分支/new worktree，默认隐藏、无CU。

- 2026-11-06 最新进度：API 7.2.1 已先全量推GitHub再发Maven Local，最终提交353751c81140f4ba598d9f97dfeab27f3741d94b；主线编译、11项CPU、新编码6帧native通过。用户清空GPU后复测初始0%，隐藏DEEP、2560×1600、amplified、709格快飞；谷地258.08／快飞45.59／山脊439.52FPS，正常退出未闪退。180FPS未达，性能未修完。完整三组表在validation/clean-flight-performance.md。上一轮29%GPU快飞133.86时峰值RT区段1241，本轮2657，不是等工作量收益。用户要求继续修API并遵循semver：兼容修复目标7.2.2，先当前分支全量源码/正式工具/文档推GitHub，再发Maven Local（不是Central），主线随后隐藏验证。原API子代理继续独占API生产源码。MC图集闭区间候选索引已修，主/gametest编译及6项CPU通过，尚待新API后的隐藏客户端验证。

- 2026-11-06 最新窗口要求：用户明确“如果我没特别说都是隐藏窗口验收，现在就隐藏窗口”。当前与后续默认后台隐藏，不显示、不置前、不抢焦点，不用 computer-use；覆盖此前亮窗安排。仅本轮明确再要求显示才可亮窗。脚本 manual 可见客户端必须显式 VisibleAcceptance；默认使用 deep/off 隐藏验收。人工明确亮窗时仍采用正常地形、创造、允许指令、窗口化。

- 2026-11-06 最新发布顺序补充：用户要求 API 7.2.1 发布 Maven Local 前先全量上传 GitHub。API 子代理完成本批修复与必要验证后，在当前分支提交并推送当前目录全部源码／正式工具／文档，生成制品不上传；推送成功后再发布四模块 Maven Local，主代理随即接入验证。此条覆盖下条“不自动提交或上传”对本次 API 的限制，禁止切分支、新 worktree 仍有效。

- 2026-11-06 本轮最新授权：在当前目录和当前分支直接修复，禁止新 worktree、禁止切分支。亮度与 API 性能分别由原子代理负责，主代理修闪退。API 7.2.1 修好并完成本批必要验证后，允许四模块发布 Maven Local，MC 主线立即接最新制品验证；不自动提交或上传 GitHub。正常地形人工快飞已记录 39.6865FPS／P95 64.6931ms，旧约200FPS不能作同条件收益基线；详见 `validation/resource-update-crash-root-cause.md`。原生命令池重复回收空句柄修复已落盘，源码片段故障注入10000次重试通过，尚不能替代完整客户端验证。手持／掉落／放置统一原生lightmap响应是最新目标，覆盖此前12倍系数和最终高光预算保持不变的要求。

- 2026-11-06 最新要求：修复持灯附近菱形发白后开普通客户端供用户人工验收。用户明确不需要继续自动验收、不使用 computer-use；人工验收默认改为正常地形、允许指令、创造模式、窗口化，保留窗口由用户操作，等用户说看完才结束。独立普通地形测试存档为 `run-client/manual-inspection/saves/New World`，已核对生成器 `minecraft:overworld`、创造模式及允许指令。此前“上传后停下”已被后续修复请求覆盖；上传提交后新增的持灯阴影及合成修复仍未提交。
- 当前正常依赖为 Maven Local `7.2.0-rc.10`，无需 overlay／runtime 参数。旧方向、衰减和12倍系数保留；MC最终合成已加入随底图亮度收敛的高光预算，RGB共用压缩比例保留彩光。最新同场景白天持灯前后固定区域均值一致、纹理对比保留100%、新增裁白0；夜间仍有彩光，但均值和对比度较上一合成方案下降，交由用户人工验收。报告 `validation/held-light-highlight-correction.md`。尚无有效快飞成绩，不把旧步行FPS作为当前收益。

- 用户最新要求恢复旧版光照效果：以 Git HEAD 058e168d 的 direct shader 为计算参考，恢复静态单位体素支持／中心方向／近表面遮挡终点、动态中心方向／半径终点与 DYNAMIC_ONLY 增亮公式；不新增物理响应模式。保留新版输入、H 键 HUD 和已验收内存修复，补回人物与离屏阴影捕获。下次移动性能必须快速飞行，旧生存步行成绩不能代替。API 本批入口 `validation/source-lighting-correctness-handoff.md`。

- 用户所说“内存”以后统一指任务管理器里显示的“内存”，不以提交内存替代；当前约 3 GB 已由用户明确验收通过，停止内存专项。5 GB 以内即可。移动继续以 180 FPS 为目标。构建保护上限仍遵循下文 10 GiB，不把调低硬限制触发 OOM 当作优化。
- 每轮拿到结果就立即给三组表：静止／移动 FPS、各优化项、各步骤延迟，均列旧值、新值、绝对差、百分比，退化照报；阶段平均和 P95 分开，不等其它工作收尾才整理。GPU 忙时 FPS 标为观测。验证仅覆盖新改动及实际失败，已有通过项无新理由不重复；普通文档修正不触发重复构建、发布或全量身份检查。用户明确要求主代理和子代理减少无效步骤、尽快给可运行结果。
- 当前性能证据见 `validation/direct-movement-performance.md`：rc8 首场静止谷地／移动／山脊 250.76／113.21／319.25 FPS，初始 GPU22%，只列观测；进程树提交峰值8.575GB，关闭合并对照8.253GB，同代码归因重复场7.993GB，仍未达到5GB。法线逐顶点平方级扩容已修复，89项CPU通过。rc9上传池回收和解码枚举缓存候选集成中；VMMap位于 `D:\VMMap\vmmap64.exe`，下一轮须用内存分类与慢帧调用链给出内存及FPS根因。下文rc7状态为历史。
- 2026-11-06 当前决策：主线采用 MC 原生清晰底图＋半宽半高 RTXPT 直接光／遮挡＋单张 RGBA8 紧凑增益图＋深度引导 GPU 合成；停用 GI 和 RR。保留新版实体捕获、稳定身份、增量同步、合并调度、本帧校验和可关闭诊断。经典增益公式、编码和四邻点合成已迁移；旧方块中心查询与当前通用 BOX 最近点查询尚未证明等价。移动 180 FPS 仍是目标，不能把旧 GI 路线或旧版成绩当作新路线成绩。下文相冲突的 GI／RR、双 HDR 和依赖说明均为历史。
- 当前四模块依赖已更新为 7.2.0-rc.7，API 子代理完成 Maven Local 发布及 21 项身份核验后已停止，生产源码仍由其独占修改。MC 主源码／gametest 编译、87 项 CPU 测试、runtime 四模块哈希通过；direct-only 离屏专项连续 6 个 fresh 单 RGBA8 输出、GI 射线 0／RR 帧 0／beauty 帧 0 通过。新路线隐藏 MC 验收进行中，初始 GPU 54%，只用内部热点分析，不以绝对 FPS 判定收益。未部署。
- 新文件使用功能名，不加版本号；不创建版本备份。确需备份某版本文件，先完整提交并上传 GitHub，上传须有用户授权。不要为改名或普通编辑额外创建备份。
- 当前人工验收按最新默认执行：正常地形、允许指令、创造模式、窗口化，用户自行操作；不自动接管键鼠，不用 computer-use。窗口保留到用户说看完。不部署启动器，不覆盖启动器中的玩家配置和存档。

- 2026-11-05 最新状态：API 子代理已完成通用资源链修复，7.1.7 源码 fc72bb486399a310bd5aba86f175134938f02974 已推 GitHub，四模块 Maven Local 与21项制品身份验证通过，GitHub无生成制品。用户随后明确恢复工作，要求空闲GPU下最快完成7.1.7 DEEP收益验收，覆盖此前“子代理完成后先停下”的停止点。无需新交接文档，API生产源码仍由原子代理独占修改。
- MC当前依赖7.1.7。DEEP同入口补测通过，初始GPU2%（旧7.1.6为0%）；移动95.3843→95.5065 FPS（+0.13%），谷地-2.55%、山脊-5.06%；API UPDATE P95 12.0492→9.6862ms、删除146项请求43.9258→8.6523ms。平均帧率无实质收益，SDK全场景准备、每帧GPU光照/RR和剩余mesh上传峰值仍在。报告为 validation/rtxpt-717-deep-performance.md，旧版未重跑。首轮RT-only入口不匹配不进正式收益表；同入口默认编译线程JVM崩溃后CICompilerCount=2重试通过，参数差异必须说明。尚未做本版SUMMARY/OFF、完整验收矩阵或最终打包；未部署。下文7.1.5/7.1.6状态和交接入口均为历史。

- 项目：`<local-root>\code\MCVulkanRT`。
- RTRendererAPI 源码：`<local-root>\code\APIs\RTRendererAPI`，只读。当前接线使用 Maven Local **7.1.5** 的 api/core/nvidia/rtxpt 四模块；只打开 RTXPT 原生光照执行器，不创建 Vulkan RT 世界。API接入原审核见 `validation/rtxpt-715-audit.md`；最新MC修复见 `validation/rtxpt-715-mc-side-fix.md`：78项CPU、主源码／gametest、隐藏完整地形／移动／山脊／尺寸往返／彩灯和诊断OFF、build／verifyRendererRuntime通过。最终JAR SHA256 `5261fcd5352c9914101b574f852c03c5ced0d7cf3ed4ea473fa9f460f375b466`；未部署启动器。此前离屏12个fresh通过，MC修复后未重复手写mesh离屏。历史审核／根因／交接保留原样，不恢复已删除文档，不调查旧6.0.4 API。
- 用户要求每次交接都给新文件，且必须追到代码根因。本批唯一执行入口为新文件 `validation/rtxpt-715-code-root-api-handoff.md`（P01～P09，含MC独立责任），根因报告为 `validation/rtxpt-715-code-root-cause.md`。早先 `rtxpt-715-followup-api-handoff.md`、7.1.4的N01～N09与更早F01～F10均为历史，不作为当前入口。新文档一次自包含全部目录、证据、责任、修改与验收，不拆批补需求，不向旧交接追加。
- 主路线固定为 MC 原生清晰底图＋半宽半高 RT 光照＋紧凑稀疏源＋确定性一跳 GI＋GPU 合成；默认两个 HDR 信号，GI 默认真实 RR，gain 独立。不使用现有 RTXPT/Vulkan 组合器或强制全分辨率宿主 G-buffer。旧完整 beauty 接入保留于 `src/rtxpt`，不参与构建。介质禁用；原生透明层、手部与 UI 继续由 MC 绘制。
- 用户已授权审核合适后直接接入主线、运行测试和打最终包，本轮7.1.5已执行；不自动部署到启动器、不覆盖配置或存档、不自动监控新版本。用户清空GPU后完整重测OFF／SUMMARY／DEEP谷地、236格移动、山脊，初始GPU峰值0%／0%／2%；干净DEEP为110.76／89.88／122.07FPS，较7.1.4历史同配置+5.80%／+23.86%／+1.54%，未做同期ABBA。见 `validation/rtxpt-715-clean-performance.md`。719／977／4096固定规模36窗、长期压力与真实前台全屏尚未完成；180FPS和完整GPU P95≤4ms未达。
- 当前客户端已退出。MC已用BufferBuilder入口Mixin复用原版／Indigo最终normal，section worker准备UV tangent和缺normal时的硬边拆点；地形顶点较旧展开路径减少33.33%，IMPORT P95 2.3563→0.8774ms。256项诊断队列补空→非空唤醒、独立flight与分类丢失／高水位；DEEP／SUMMARY四类丢失0，运行时OFF后writer／JFR和文件停止。新三模式初始GPU 0%／0%／3%，DEEP谷地／移动／山脊113.65／89.00／121.99FPS，OFF113.41／92.76／124.12FPS；DEEP移动与修前持平，OFF约+3.11%，未做ABBA。SUMMARY首场Graal编译器崩溃后CICompilerCount=2重试通过，参数差异必须说明。同步退休本次最大DEEP0.3583／SUMMARY0.3111ms（7.1.4为34.8667）已收敛。API逐资源committed分配、精确池、每代只回收前8mesh、metadata全表仍未改，历史SUMMARY AS171.938ms／submit211.058ms代码根因仍在。匹配PDB原生栈和GC邻近证据见 `validation/rtxpt-715-audit-evidence/code-root-cause.json`；原生采样有暂停扰动，独立于收益表。旧约48.82秒GL停顿在621.01未复现；内核内部、fused shader和RR网络内部未展开，不编造。只定向补必要证据，不重复完整已验收矩阵。
- Minecraft 26.2 反编译源码：`<local-root>\scratch\mcvulkanrt-mc-26.2-RT-TEST-cfr`。评估 Mixin、字节码拦截和渲染调用顺序时先查这里。
- 已有 RT 测试客户端／smoke 对照目录：`D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST`。读取现有配置、日志和制品时使用此目录；不要未经要求覆盖存档或启动器配置。
- 正确性、性能和接入方便程度优先。本项目明确推崇“歪门邪道”：允许并鼓励合适的 Mixin、注入、字节码拦截、版本固定的内部桥接，不能仅因方法不常规就舍弃。不能以缓存旧帧、漏掉场景语义冒充优化。
- 允许并鼓励为性能大幅调整 MC 侧架构。核心是把 MC 擅长的难点交给 MC：复用它已经算好的模型、实体姿态与动画、染色、纹理动画及天空／天气等场景结果，由本项目在实际执行路径上拦截获取、维护必要的增量状态，再高效执行 RT 光照与 GPU 合成。未来 RTXPT 承担核心 RT 执行时仍保持此分工。优先消除重复计算、重复扫描、数据转换和搬运，不另写一套 MC 场景解释器。
- 重构时明确捕获、增量同步、渲染提交、呈现和诊断的职责与资源生命周期。截取结果须保留 RT 所需的场景语义，原版已烘焙的 AO／明暗不能当作基础颜色重复参与光照；也不能直接照搬主视角裁剪而丢失反射、阴影等需要的场景贡献。
- 诊断 HUD 默认开启，提供渲染全链路耗时排名；CPU 独占／包含耗时、CPU 工作／等待、GPU 时间和呈现等待分别标明。性能检测日志必须可关闭，提供统一总开关及摘要／深度采集级别；运行时关闭须覆盖计时、事件、CSV、JFR 和诊断 GPU 查询，完成已有采集的必要收尾后不继续采集或写出。
- 深度诊断要细到可以定位热点：逐层覆盖 MC 计算与截取、复制／转换、差异判断、场景与灯光同步、API 提交、资源更新、GPU 交接、合成与呈现；关联帧序列、场景 revision、资源身份、变化原因、数量／字节数和线程，并记录分配／GC、锁／队列／fence 等等待。API 内部未提供的细分阶段明确标为未展开，不用一个 submit 总耗时假装已经找到根因。
- 诊断本身也要测开销。热路径不做同步文件写入、无界对象分配或阻塞 GPU 回读；使用有界缓冲和异步输出，记录丢失事件与未完成样本。支持逐层下钻、慢帧触发和滚动留存，报告 P50／P95／P99／最大值及卡顿次数；关闭后避免诊断专用字符串构造、场景遍历和统计快照，不能靠日志把被测路径拖慢。
- API 需求开发文档按同一修复批次一次性完整交付：先梳理全部已知问题、证据、API／MC 责任边界、修改范围、优先级与完整验收标准，再统一给出；禁止同一修复批次内分两次给需求。直接写完整目标和完整要求，不写“最低要求”“先支持一部分”或以阶段性子集代替完整需求，避免遗漏目标导致同一问题反复改两次。需求保持宿主无关的通用 API 定位，不能要求 API 接管 MC 专有逻辑。
- 文本及构建输出尽量全局使用 UTF-8。联网使用会话指定的本机代理，代理地址属于本机配置，不写入项目。
- 普通 JVM 崩溃先适当调整并重试；重复崩溃后再调查。沟通用中文、说人话，报告实际通过和未通过的检查。
- 所有构建、测试、客户端和辅助进程，本任务进程树合计内存上限为 10 GiB；使用 tools/Invoke-BoundedBuild.ps1 的 Windows Job 限制，Gradle 使用 --no-daemon，避免子进程脱离限制。
- 性能采样先记录 GPU 初始占用；高于 10% 或没有基线时，只分析各阶段相对耗时占比与热点排名，不用绝对 FPS 或帧率倍数判定性能。验收客户端使用原版 260（无上限）、VSync 关闭，并记录有效限速与节流原因；普通客户端遵循玩家设置。
- 自动验收保持后台，不显示、置前或抢焦点，不切用户前台全屏；2560×1600 通过隐藏测试窗口的渲染目标验证。后台尺寸验证与真实全屏切换验收分别标注，真实前台测试另由用户安排。

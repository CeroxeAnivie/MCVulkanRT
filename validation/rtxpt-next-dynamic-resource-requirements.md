# RTXPT 动态资源与光照属性高帧率修复：完整需求交接

日期：2026-11-04。基线：RTRendererAPI 7.1.2，审核源码提交 `86d0370274411939f3dfaa7dc7d1ff1685f2311d`。下一版本号由 API 实现方决定，消费方不提前改版本。

这是本修复批次唯一完整需求，共 **10 项任务（R01～R10）**。本批覆盖动态纹理、局部几何、光照属性、资源退休、提交一致性、诊断和综合性能验收，须整体交付。本文以需求和验收为主；详细原始证据单独保留，不将旧交接文档重新混入本批。

## 目标和责任边界

让 RTXPT 的 retained native-lighting 路径能够在真实动态大场景中高频运行：稳定帧不重做准备，局部变化只处理变化资源及其真实依赖；普通资源更新不能阻塞主渲染线程几十至几千毫秒。

API 保持宿主无关。宿主负责提交最终模型、姿态、顶点色、纹理动画结果、基础光照参数、稀疏光源、相机和环境。API 负责通用资源事务、局部 GPU 更新、AS、光照执行、GI RR、GPU 输出及对应生命周期。不得要求 API 解释方块、MC 模型、MC 世界或 MC UI。

消费方继续采用 MC 原生清晰底图＋半宽半高 RT 光照＋紧凑稀疏源＋确定性一跳 GI＋GPU 合成，默认独立 HDR gain/GI，GI 真实 DLSS RR 开启。保持不创建第二套 Vulkan RT 世界，不切换现有宿主 G-buffer 混合模式，不恢复完整 beauty 路径。不得以关掉 RR、冻结动画、少交必要场景、缓存旧帧或降低默认采样质量代替修复。

## 已确认的问题与修改范围

1. **局部几何变化触发全场景属性重建。** `RtxptDelta` 的 `mappingsChanged` 将局部 mesh 变化汇总为一个布尔值；`prepareNativeLighting` 因此清空全部属性、遍历全部 items，重新展开所有三角角点的 baseline／RGBA，重传所有实例属性。native 随后重建完整属性布局和 buffer。
2. **重提属性触发重复全场景查找。** `nativeLightingClearAttributes` 设置 `metadataDirty=true`；baseline／vertex-color JNI 在这个状态下不用已有 slots，而是每次遍历全部 mesh／geometry 并拼名字。找到目标后循环仍继续。全场景逐项重提和逐项全场景查找叠加，形成随 geometry 数量平方增长的查找工作。
3. **动态纹理仍走同步文件资源管线。** `RtxptDelta.prepare` 创建 delta 目录并导出模型／PNG／manifest，`submit` 同步调用 native `resources`，再执行 `HostImport`、`HostFinalizeTextures` 和资源处理。`ApplyResources` 对普通资源事务无条件 `waitForIdle()`，再进行拷贝、材质更新、退休等工作。局部索引优化没有消除这条热路径。
4. **诊断没有完整覆盖属性准备和资源内部等待。** 大量实际 CPU 工作留在 `SUBMIT self`；现有快照中已有的部分资源计数／累计等待也没有全部写入消费方记录。须使下一次采集能直接分解和对齐，不再只给 submit 总数。

现有录制足以确认以上 API 修改必要性，不需要消费方重复跑相同版本才能接单。资源更新总耗时已实测；其中每种等待的准确占比尚未展开，不能将整个资源阶段等同于 GPU idle 等待。

## R01（P0）：局部几何变更必须保留无关光照属性

- 将“几何内容更新”“实例增删／绑定变化”“几何分组变化”“属性内容变化”“显式 reset”分别表达和处理，不能一个 `geometryChanged` 触发全部清空。
- 为 mesh generation、geometry group、instance 维护稳定身份及依赖关系。替换一个 mesh 时，更新它对应的 baseline、RGBA 和实例绑定；未变化的 CPU 属性、转换结果及 GPU 存储继续复用。
- 普通几何内容替换和局部增删不能重新转换、经 JNI 重提或上传全部场景角点。布局扩容／压缩确需迁移时，使用 GPU 拷贝、稳定区间或等效增量方案，单独报告迁移工作，不在 Java 重造全部属性。必要全局 TLAS／上游场景表维护与全量属性重造分别计数。
- 仅显式 reset／首次发布允许全量属性发布。删除资源只移除对应条目；共享资源的全部真实用户必须保持一致。
- baseline-only、RGB-only、实例姿态、角色／可见性和 lookup 修改分别走局部路径；RGB 不触发无关 BLAS，alpha／coverage 变化更新真正依赖的几何。

验收：在 719、977、4096 mesh 多材质组夹具中逐次替换 1～4 个 mesh，并穿插增删、pose、共享 alpha 和颜色变化。未变角点的重新转换数为 0，未变实例属性重提数为 0；常规局部更新不得调用全属性 clear。动态运行不能出现每次 mesh 更新都把 `baselineCorners`、`colorCorners` 和 `attributeInstanceVisits` 增加一个完整场景的情况。

## R02（P0）：JNI 属性校验必须按身份直接查找

- 在当前已接受资源 generation 上维护 mesh／geometry 到布局及长度的直接索引。布局 dirty 不能成为每份属性重新遍历整个场景的理由。
- 批量校验使用一次事务的一致索引；增删／替换同步更新索引，不能对每个 baseline 或 RGBA 记录拼接全场景字符串并扫描。
- 无效身份、长度不符、旧 generation 和共享替换必须准确拒绝，不能删除校验来换速度。失败不能发布半份属性。
- 诊断分别记录校验记录数、索引命中／失败数、实际访问 mesh／geometry 数及索引维护时间。

验收：N 份属性校验工作随 N 和变更数据量线性增长；从 719 扩至 4096 mesh 时不得出现 N² 级别的 geometry 访问数。覆盖 metadata dirty、几何替换与同批 alpha、删除后重建、重复／未知身份，确认数值和错误语义均正确。

## R03（P0）：属性准备采用原始类型批量数据，消除全场景装箱

- baseline／颜色分组和转换不得用逐角点 `ArrayList<Float>`、`ArrayList<Integer>` 和反复扩容作为实时工作路径。
- 使用精确容量或可复用的有界 primitive／direct buffer；同一 mesh generation 的三角分组、索引重排和长度信息只在必要时构造。
- 提供或内部实现批量属性提交：身份、offset、length、generation 与连续数据一次交付，避免每个材质组两次 JNI 调用和字符串分配。公开接口保持通用；现有接口可以兼容委托。
- 明确输入 buffer 的复制／借用、异步消费结束、失败及线程所有权。不能把宿主后续修改的数据当作不可变快照。

验收：JFR／分配计数中，静态或单 mesh 更新不再产生全场景 Float／Integer 装箱；每次更新分配量随变化数据量变化。报告 Java 分配、native 临时内存、JNI 次数、转换角点数及 peak live bytes，不能只给 retained heap。

## R04（P0）：纹理更新必须走无文件的内存增量路径

- 已有 `TextureAsset` upsert 在 RTXPT 实时路径中直接消费内存像素，不经 PNG 编码、模型／manifest 写盘、文件导入或纹理解码。
- 完整支持原有纹理格式、色彩空间、采样／寻址、尺寸与 mip 语义；不能为了方便丢失 alpha、动画或颜色域。新增通用矩形／mip patch 能力，明确 offset、row pitch、边界、输入生命期、资源 generation 和事务规则；全纹理 upsert 也必须高效。
- RGB-only 变化复用 geometry／BLAS／coverage 结构；alpha 真正变化只处理对应材质／几何依赖。相同数据不上传，尺寸或格式变更允许新 allocation 并安全退休旧版本。
- 纹理动画不得逐帧重导出所有引用材质／mesh；只刷新必要 descriptor、纹理像素和真实 coverage 依赖。
- 所有受影响的现有公开纹理更新入口都进入该路径；文件导入仍可用于显式离线加载，不得隐藏在普通更新内部。

验收：63 张初始小纹理、多材质共享依赖，连续以 20 Hz 更新每批 1～9 张，并穿插 alpha／RGB／尺寸／mip 变化。实时样本文件创建、PNG 编解码、模型导入次数均为 0；颜色与阴影／遮挡变化正确，无纹理闪回、旧 alpha 或引用串代。

## R05（P0）：mesh／材质增量提交同样消除文件往返

- 常规 mesh 增删、顶点／索引更新、材质属性和实例绑定通过内存事务直达 retained native 资源，不经 glTF／bin／JSON 临时文件重新导入。
- 区分内容更新、索引／拓扑更新和仅属性更新；具备条件时 refit 或复用 BLAS，必须重建时只重建真实依赖。新增／删除／共享替换同时更新引用索引和 GPU 表。
- 局部资源事务不得重复构建无关模型、材质变体、shader pipeline 或 shader table；native-lighting 模式不得额外创建完整 beauty 执行资源。
- 若上游数据结构要求某次整体 table／TLAS 更新，保持内容正确并单独公开访问数、字节数和时间，不能将它伪装成局部属性成本。

验收：在 R01 大场景中连续修改 1～4 个 mesh、少量实例，夹杂较大区块流入批次；记录上传字节、AS 更新／重建、实际访问资源数。局部变化没有文件往返，不重新导入稳定场景，不重建无关 BLAS。

## R06（P0）：资源更新不能靠全设备 idle 保证安全

- 从普通动态资源事务中移除无条件 `waitForIdle()`；使用队列依赖、资源版本、fence／event 完成值和异步退休保证安全。
- 上传、读写切换、descriptor、AS、跨队列消费者分别建立正确依赖。原地覆盖必须证明所有旧读者已完成，否则采用新版本／区间，不能删等待后直接覆盖。
- 外部 HDR 输出 lease、producer completion、GL consumer completion 与资源退休彼此正确关联，不能更新资源后破坏尚在消费的输出。
- 上传 ring、待退休 generation、descriptor 与查询队列都必须有界。容量压力返回可解释的 defer／backpressure，不能无限分配，也不能静默复用旧光照帧。
- 显式 awaitIdle、关闭和设备重建可以保留必要等待；按原因单独记录，不混入普通更新。

验收：多个 frames in flight，同时执行动画纹理、mesh 替换、外部输出消费、resize、移除再恢复；无 use-after-free、撕裂或 descriptor 指向旧 generation。普通局部更新全设备 drain 次数为 0；容量压力可复现、可恢复，内存稳定。不能以去掉调试层报错检测作为通过。

## R07（P0）：事务、generation、输入和失败语义完整

- 资源与属性同一事务在同一帧引用一致版本；支持几何替换＋纹理 alpha＋baseline／颜色＋实例变更的组合，避免单项能用、组合失配。
- 保留 immutable snapshot 隔离、单调 revision／sequence、已接受和已完成状态，以及稳定资源 ID。明确 apply、trySubmit、延迟消费、输入 buffer 可释放时机与拒绝原因。
- 先校验再发布；未知引用、错误长度／格式、预算超限及上传失败不能留下半更新场景。拒绝后可继续提交，若必须终止 session，应明确状态和安全清理行为。
- 输入、native staging、GPU 与待退休资源纳入可查询预算；shutdown／resize／reset 按依赖释放并可取消待办，不能主线程无限等待。

验收：混合事务、共享用户、同 ID 新 generation、旧快照、失败再恢复、ring 压力、关闭取消与多次 resize 均保持引用和输出正确；无资源持续增长，报告峰值和退休滞后。

## R08（P0）：保留真实画面语义和 RR 连续性

- gain 与 diffuse GI 维持独立 HDR；GI 默认真实 DLSS RR，报告请求／实际模式、输入尺寸、有效 guides 和 reset 原因。不能把一个标记或另一路 beauty RR 当作本路径 RR。
- 相机、pose、纹理动画、局部 geometry／颜色、光源及环境变化按实际可重投影语义处理 history；必要失效必须发生，普通变化不能无理由每帧清空全部历史。
- 保留 authored vertex color、coverage、双面、遮挡／反射贡献、baseline 与角色语义。baseline 不能重新当 albedo；不能因主视角没画到而漏掉必要阴影／GI 贡献。
- 动态物体、彩色局部光源和动画纹理必须在对应新 sequence 的结果中生效，无冻结、错位、拖尾、陈旧阴影或静默跳过更新。

验收：用通用动态模型、遮挡物、RGB 光源、共享 RGB／alpha 动画纹理、相机移动、天气／环境变化及连续 resize 验证。输出新 sequence、revision、资源 generation 对齐；RR 保持启用，独立检查 reset 次数及画面质量。

## R09（P0）：诊断一次采集即可展开两条根因

- 对 Java delta 准备、属性选择／重排／装箱替代转换、JNI 批量校验、索引更新、纹理／几何 staging、descriptor、AS、命令录制、提交、文件导入（显式加载）、资源退休分别提供 scope 和工作量。
- 将等待按 GPU queue／fence、上传空间、消费者、锁、任务队列和文件 I/O 分开，明确 CPU 工作与墙钟、exclusive 与 inclusive。普通更新不该出现的 device-idle 也要有调用次数／原因和准确计时。
- 每项关联 session、sequence、revision、输入／输出资源 generation、线程、变更原因、资源数量和字节；明确累计值／本帧值、计数范围及没有展开的部分。GPU duration、queue interval 和 CPU gap 不得混为 GPU busy。
- 有界异步日志、慢帧留存、丢失／覆盖计数；SUMMARY／DEEP／OFF 可切换。OFF 停止诊断专用计时、事件、CSV／JFR、GPU query／counter 和专用遍历／字符串构造；已有采集只做有界必要收尾。
- 记录稳定帧、普通更新、拓扑更新、首次初始化、尺寸重建、等待／backpressure 各自的 P50／P95／P99／最大和 >16.7／33／50／100 ms／1 s 次数。不能用大量原生宿主帧稀释 RT 的平均耗时。
- 用相同内容和参数量化 OFF／SUMMARY／DEEP 的 CPU、GPU、分配与内存开销；性能判断使用 OFF／SUMMARY，DEEP 用于定位并单独报告。

验收：提交总耗时与子 scope 可对账；超长剩余 self 必须说明覆盖缺口，不把未测项填 0。属性 clear／全局遍历／lookup 次数、字节与等待能直接区分。OFF 计数冻结并停止新增诊断输出，无阻塞回读和同步文件写入热路径。

## R10（P0）：通用大场景联合验收与完整交付

**夹具与组合：**至少提供两档可复现通用三角场景：约 719 mesh／55 万三角形和 977 以上 mesh／73 万以上三角形，多 geometry group、63 张以上纹理、约 1.7～2.2 万稀疏源。另用 4096 mesh 检查增长关系；不能全部简化成一个三角形／一个材质组。相机静止但纹理动画持续；移动时每批 1～4 个 mesh 和少量实例变化，并穿插真实较大流入、RGB／alpha、光源、baseline／顶点色及姿态的组合。

**分辨率与质量：**宿主输出 2560×1600，native lighting 1280×800，双 HDR、samples=2、确定性一跳 GI、GI RR 开启。关闭 VSync 和非必要限速，记录有效限制、GPU 初始占用、设备／驱动、功耗状态、所有诊断等级及参数。初始 GPU >10% 或未知时，只给热点排名和相对阶段数据，不能以绝对 FPS 宣称达标。

**高帧率目标：**本项目期望旧路线级别的约 180 FPS，单帧预算约 5.56 ms。API 必须在不降低上述内容和默认质量的前提下，把 CPU 准备／资源更新和 GPU 光照／RR 纳入这个预算评估；不能只修掉秒级卡顿就宣布达到高帧率。参考 RTX 5080 Laptop GPU 的同机验收，稳定 API CPU 提交目标 P50 ≤1 ms、P95 ≤2 ms；上述普通局部动态更新目标 P50 ≤2 ms、P95 ≤4 ms、P99 ≤8 ms，无由重复准备／资源 drain 引起的 >50 ms 卡顿。首次加载、真实大批流入和扩容分别报告，不能反复换名排除日常局部更新。GPU fused lighting、源树遍历、RR、上传／交接分别给时间；若其总成本仍超高帧率预算，同批优化实际热点，不能靠关 RR 或偷减场景达标。宿主端到端 180 FPS 必须由消费方同场景验收，通用 API 的 CPU 局部达标不能代签整帧。

**增长与内存：**稳定帧与固定大小局部更新不能随无关 mesh／三角形增长重新做全场景 CPU 转换或二次方校验。报告每帧上传／转换角点、索引访问、AS、模型导出、文件读写和内存；无需变化的计数应不增长。限制整个验收进程树在 10 GiB 内，避免隐藏的常驻辅助进程。

**执行与交付：**实现方在一次预先列全的验收中覆盖 R01～R10，发现失败保存完整证据、及时结束该轮，不让消费方反复跑同一二进制定位同一问题。提供完整公开 API／线程与输入生命周期说明、适配示例、可运行通用组合夹具、原始统计、最终制品及内嵌 native 哈希。所有运行标明所用最终制品身份，不能将中间包结果改标为最终包结果。若旧入口未被修好必须明确，不接受只修新演示入口而原 `SceneTransaction`／native-lighting 路径仍退化。

## 消费方配套范围

MC 侧继续拦截 MC 最终计算结果、保留动画和必要次级场景贡献，使用真实增量和稳定 ID。收到最终 API 后接入批量／patch 等新增接口，补写资源累计等待／提交阶段和完整变更原因，修正 RT／原版及 reset／稳定／动态报告分母；优化重复稀疏源快照构造。以上不能代替 R01～R10 的 API 修复。

本次不再启动相同客户端。后续实际验收保持隐藏后台；2560×1600 渲染目标验证与真实前台全屏切换分开，前台切换由用户安排。

## 独立证据入口

- 根因分析：`validation/rtxpt-712-terrain-root-cause.md`。
- 结构化统计与输入 SHA-256：`validation/rtxpt-712-audit-evidence/terrain-root-cause.json`。
- JFR 精确窗口与栈采样：`validation/rtxpt-712-audit-evidence/terrain-jfr-analysis.txt`。
- 原始录制：`run-client/clientGameTest/diagnostics/render-cost/20261104-090232/`。

这些材料说明已确认的问题和边界，验收以本文 R01～R10 的完整行为和性能目标为准。

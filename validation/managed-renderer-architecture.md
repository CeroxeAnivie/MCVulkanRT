# 托管渲染架构修复与全代码维护面审查

## 当前实际结果与继续目标

用户已追加授权循环定位最大热点并修到移动180 FPS，覆盖历史单次运行停止点。7.3.3的managed-creative-flight已完成真实创造快飞300tick/709格；初始GPU1%，正常地形、16视距、2560×1600、DEEP。静止249.38 FPS，移动39.9638 FPS，637个移动身份帧完整，无RT回退或旧帧复用。终点地形收敛后关闭重开renderer，Native receiver attributes arena的CreateCommittedResource返回0x8007000e，整轮exit1；移动窗口可用于定位与明确标注失败的对照，不能当验收通过。前次只飞5格的201.69 FPS作废，不作为性能基线。完整三组表见validation/managed-flight-acceptance.md。

用户随后明确硬约束：上游已有的实现绝对禁止自己再写一份扩大维护面，要薄且高性能。API7.3.4源码0b0b0e43378ac095a5b68fca1eabcc1ed823f060已先推GitHub，四模块Maven Local已发布，但未完成最终Local身份；收到硬约束后停止后续操作，主线不接此候选、不覆盖该版本，仍为7.3.3。原API代理独占生产源码，转7.3.5：移除本批新增的稀疏自有arena上传路径，优先使用NVRHI原生UploadManager/writeBuffer及公开参数，修复或移除自加4MiB裁池对复用的破坏；AS优先评估NVRHI已集成的RTXMU分支，不新造外置wrapper。正式就绪后用同一隐藏路线验证，保留终点关闭重开检查；未达180 FPS继续修最大头。

## 7.3.5去重候选的已测结果

用户已明确范围仅为已接RTXPT的实际链，独立旧Vulkan后端不在本轮去重范围；上游任何等价实现必须调用并删旧实现，不以自写可能更快的猜测留双份。现已在RTXMU找到通用Suballocator模板，原“只管AS故无通用等价算法”的结论不成立。API owner正在用Suballocator<Context,NvrhiHeapBlock>替换自管bitmap/free-run/page搜索；Block只接NVRHI heap/预算，独立offset租约、事务和队列安全按实际缺口保留。该替换未完成及受影响验证未过前，不宣称全链零重叠。

源码已删除自有上传arena/worker/lease/pack、4MiB裁池/adaptive补丁、BLAS placed binding/requirements缓存/spare/eviction与lease账本；现用NVRHI UploadManager及现成RTXMU集成。构建通过的JNI为87fff0b173dba10dd54279cc88cd53c26df5d549cf479dd819cd9efe63404191，构建Job进程树提交峰6.689GB。AS预备预算拒绝后恢复、上传拒绝不提交后同command重试、8轮每轮4608次4KiB上传逐字GPU读回通过；首轮18个1MiB块，后7轮新增分配0。Java main/test编译通过，尚未发布Local或接主线。

以下为buffer子分配收口前JNI87fff0b…的24步同class小夹具，旧7.3.3/候选初始GPU0%/1%，四份fresh PFM逐字节相同；不是最终候选结果，不能外推为637步流式或MC整体收益。属性拓扑24份信号等价和BLAS稳定更新/属性/拒绝重试已通过，后续六项定向末项关闭重开亦PASS；完整637步对照与替换buffer算法后的受影响验证仍待完成。

### 静止与移动FPS

|场景|旧值|新值|绝对差|变化|
|---|---:|---:|---:|---:|
|同入口正常静止|249.38 FPS|未运行|—|—|
|同入口709格快飞|39.9638 FPS|未运行|—|—|

旧整轮终点重开失败仍保留，不能当稳定性通过；新版本没有MC FPS结论。

### 定向工作量

|项目|旧7.3.3|7.3.5候选|绝对差|变化|
|---|---:|---:|---:|---:|
|native staging创建|27|22|-5|-18.52%|
|最大native staging块|2 MiB|1 MiB|-1 MiB|-50.00%|

### 延迟（平均与P95分开）

|项目|旧ms|新ms|绝对差ms|变化|
|---|---:|---:|---:|---:|
|暖态23请求平均|1.619326|1.743287|+0.123961|+7.66%|
|暖态23请求P95|4.5009|4.7781|+0.2772|+6.16%|
|regions self平均|0.162538|0.157471|-0.005067|-3.12%|
|regions self P95|0.6392|0.5946|-0.0446|-6.98%|
|含首帧24请求平均|216.052|217.038|+0.986|+0.46%|

完整24请求含约5秒冷启动，不能与暖态混用；暖态实际退化，分配创建减少不等于性能改善。外部池删除后，旧测试要求外部池非零的断言失败证据保留，修正为native所有权语义后该项通过；这不替代完整负载与主线验证。

## RTXPT下放边界与上传池根因

当前实际GPU光照Dispatch平均0.92ms/P95 2.11ms；宿主API_JOIN平均14.8688ms/P95 40.5650ms，Java submit平均13.7514ms/P95 37.5719ms。先处理提交前的资源准备与上传，不把跨独立begin/end command的NativeLightingFrameFull计时当GPU纯计算时间。完整移动窗口的宿主FRAME平均24.9737ms，即使简单扣掉全部API_JOIN也还有约10.10ms；阶段存在并行和重叠，这不是性能预测，但说明单修上传不能预先宣称180 FPS。

- 应继续交RTXPT/Donut/NVRHI负责已有的光追执行、AS构建/更新、资源句柄、复制命令、队列和GPU fence；MC继续提供实际捕获的几何、动画、材质与增量语义。当前确定性光源、MC原生底图响应和紧凑增益合成仍有必要适配，不能换成完整beauty效果冒充等价托管。
- 上游NVRHI UploadManager本来持久映射上传chunk，并以submittedVersion/队列完成instance判定复用。项目自加tools/patches/rtxpt-upload-retention.patch在submitChunks之后把池裁到4MiB，超额块交fence退休后销毁；rtxpt-adaptive-upload.patch又让新recording从默认64KiB起。实现位于API的rtxpt_upload_retention.h，历史提交3a780ba/e14289c。它建立了此前压内存修复导致重复冷分配的代码路径；尚未做该overlay独立A/B，不能把39.96 FPS全部归给它。
- 真实慢树seq6357的SPARSE_UPLOAD为22.5969ms，直属STAGING_ACQUIRE有9.1260/2.9016/1.8844ms。当前7.3.4候选把同批稀疏数据一次规划并租借项目已有的持久映射arena，copyBuffer和fence仍走上游。这是复用自有arena的候选，不是RTXPT原生上传池托管；后续应优先评估NVRHI公开uploadChunkSize和已有chunk回收，减少自维护，同时保持有界内存。
- receiver属性旧冷启动向上2次幂分配，终点159265920B需求被申请成268435456B；候选改为64KiB页对齐159318016B，并仅在失败时补Job/进程/系统提交及DXGI预算快照。旧0x8007000e缺完整分域快照，不能断言物理显存已耗尽，也不提高Job预算掩盖失败。

### 7.3.4专项反馈（待正式交付与MC验证）

原API代理报告24次更新、steady无新源时lease归零、8批×3信号属性拓扑通过；4份PFM与7.3.3逐字节相同。初始GPU0%，Job进程树提交峰2.398GB。以下是包含首帧冷启动的API微夹具，非MC，也不是当前709格场景；不把它外推为整体FPS。

|项目|7.3.3旧值|7.3.4候选|绝对差|变化|
|---|---:|---:|---:|---:|
|MC静止FPS|249.38|待正式制品后测|—|—|
|MC709格快飞FPS|39.9638|待正式制品后测|—|—|
|稀疏租借入口总数|1720|136|-1584|-92.09%|
|GPU分配事件|27|31|+4|+14.81%|
|专项request平均ms|224.2276|212.7203|-11.5073|-5.13%|
|专项request P95 ms|8.5987|9.3994|+0.8007|+9.31%|
|SPARSE_REGIONS self平均ms|0.15691|0.17109|+0.01418|+9.04%|
|SPARSE_REGIONS self P95 ms|0.6019|0.5181|-0.0838|-13.92%|

136包含112次普通租借和24次整批请求；不能只报112。分配事件增加，不能声称已减少驱动创建总数。候选JNI SHA256为89e2ea6c87d2f2c4b08e65a98829e72862cff182bee50f2cf344affe3dce08ca，未以最终Local交付身份接入主线。此候选因用户最新薄适配硬约束而被后续7.3.5路线替代，上表保留失败与退化证据，不当作当前完成结果。

## 代码级整体问题

1. 自定义memory分支把每次兼容mesh更新做成新target、clone/refit、旧AS退休和再回收，形成大量对象/驱动与池周转。新实现保持兼容AS身份，交NVRHI图形/计算队列ticket与GPU wait排序；旧GPU读者完成后原地refit/必要周期rebuild，不CPU wait。仍要保护旧vertex/index快照与输出lease。旧generation不得把当前活AS送spare或释放其Storage。
2. 旧mesh分类只看几何数量、索引和材质，把同拓扑更新全部标Deformation；normal/UV等变化也refit。新实现按当前位置数据逐字节memcmp与HostIndices确切比较，属性变化保留AS且跳过refit。保留当前唯一positions副本，旧副本commit后释放；不用浮点容差或hash碰撞判等。
3. 任意灯树拓扑变化全局ReconcileFrontier，与局部更新不匹配；已改受影响路径的两阶段owner/frontier更新，oldRootEpochs入队去重，保留混合旋转/删插漏源回归。独立混合夹具该小修三段合计仅−1.17%，未当作整体修复交付。
4. MC FeatureScene按捕获列表slot识别实体部件，顺序不稳定会比较不同模型。改为实体对象+model/pass/part及重复序号稳定key；fallback独立保留精确当前顶点。动画仅更新transform，未知owner沿原fallback。
5. 显式内存census在逐资源创建上叠加驱动查询/锁/map/string/stack。现在普通验收明确关闭，只有NativeMemoryProfile显式开启，并保留日志resourceCensus标识。下述新旧整链测试MEMORY_DIAGNOSTICS和MEMORY_RESOURCE_CENSUS均为0，不靠关闭单边census取得收益。

## MC原始证据与主线检查

本轮151877 mesh upsert，JFR地形meshUploads4297；JFR/CSV相差1事务。差额147580仅估计归属；即把缺失事务按最大523全算地形，feature仍至少147057/96.83%。这不是逐ID证明每次更新都无效。433帧移动窗口43170次mesh upsert，约99.70/帧；大量小ModelPart符合身份稳定性修复目标。

compileJava、compileGametestJava与FeatureIdentityTest(3项)+FeatureSceneIdentityTest(5项)均通过，0失败/0错误/0跳过。Job峰1.804GB，wall9.857s。使用正式7.3.1编译，未启动MC。真实Mixin/runtime及修后FPS未测。

## 三组结果表

### 1. 实际MC FPS

|场景|旧值|新值|绝对差|变化|
|---|---:|---:|---:|---:|
|正常静止（非暂停）|无匹配窗口|未启动|—|—|
|人工移动（排除内存抓取区间）|24.05945 FPS|未启动|—|—|

### 2. 架构工作量

以下为相同JNI夹具内采集scope计数，不能当MC帧率或驻留内存。

|项目|旧值|新值|绝对差|变化|
|---|---:|---:|---:|---:|
|128形变 clone|4352.000000 次|0.000000 次|-4352.000000 次|-100.00%|
|128形变 prebuild/allocate|3256.000000 次|0.000000 次|-3256.000000 次|-100.00%|
|128形变 refit（必要工作）|4352.000000 次|4352.000000 次|+0.000000 次|+0.00%|
|128属性 clone|4352.000000 次|0.000000 次|-4352.000000 次|-100.00%|
|128属性 prebuild/allocate|3192.000000 次|0.000000 次|-3192.000000 次|-100.00%|
|128属性 refit|4352.000000 次|0.000000 次|-4352.000000 次|-100.00%|
|128属性 build|256.000000 次|0.000000 次|-256.000000 次|-100.00%|

### 3. 实际API整链延迟

以下128 mesh数据为本批中间native候选的独立实验，不代签最终7.3.2 Java+JNI版本收益。真JNI，GPU初始0%，DEEP，同Java/同shader、4预热+32样本，有序new→old单配对而非ABBA；保留本实验自己的native、Java及默认编译线程参数。owner边界为apply→trySubmit准入/必要等待→当前fresh输出lease，不等待producer GPU完成；不是单函数微基准，也不是MC FPS。不与后续最终规模对照叠加百分比。

|阶段|旧值|新值|绝对差|变化|
|---|---:|---:|---:|---:|
|128形变 owner均值|21.953334 ms|4.567306 ms|-17.386028 ms|-79.20%|
|128形变 owner P95|34.800700 ms|6.923200 ms|-27.877500 ms|-80.11%|
|128属性 owner均值|21.131478 ms|3.463363 ms|-17.668115 ms|-83.61%|
|128属性 owner P95|34.526400 ms|4.532500 ms|-29.993900 ms|-86.87%|
|128形变 RESOURCES CPU包含均值|4.197519 ms|2.617825 ms|-1.579694 ms|-37.63%|
|128形变 FRAME CPU包含 P95|1.431300 ms|1.191700 ms|-0.239600 ms|-16.74%|
|128属性 FRAME CPU包含 P95|1.219100 ms|1.249300 ms|+0.030200 ms|+2.48%|

上述RESOURCES与FRAME来自RtrDiagnostics::Scope的steady_clock，是CPU包含墙钟，不能当线程CPU工作时间或GPU计时。FRAME scope不等于整请求，不能把它当完整GPU资源→输出范围，也不能把包含/重叠阶段相加。属性用例FRAME P95退化+2.48%如实保留。最终3张PFM与7.3.1逐字节一致；outputDeferral/retryIdentity/activePoolExcluded/incompatibleReplacement通过，删除后129旧AS正确归池，再复用128项。最后增强JNI Job2.092GB/wall6.720s。

### 真实常驻规模组合对照

45000常驻source、3300常驻mesh，每窗128个mesh形变和150个source增量；4预热+16样本，新→旧单配对，不是ABBA。两边初始GPU均0%、DEEP、MEMORY_DIAGNOSTICS=0、MEMORY_RESOURCE_CENSUS=0、JVMCI关闭、CICompilerCount=2。新旧分别使用本版本Java+JNI，避免旧native不支持新内存bootstrap；因此是版本整体对照，不把差值归给某一个函数。owner边界含准入重试，到本次sequence/revision新lease可取得为止，不等待producer GPU完成。输出128×96、lighting64×48，多数mesh离屏，匹配资源/稀疏规模，不匹配MC GPU像素工作量，不外推MC FPS。

|阶段|旧值|新值|绝对差|变化|
|---|---:|---:|---:|---:|
|owner apply→fresh lease均值|13.456881 ms|7.520794 ms|-5.936087 ms|-44.11%|
|owner apply→fresh lease P95|34.420200 ms|11.660800 ms|-22.759400 ms|-66.12%|
|RESOURCES CPU包含均值|4.459031 ms|3.130925 ms|-1.328106 ms|-29.78%|
|RESOURCES CPU包含 P95|5.252300 ms|5.232000 ms|-0.020300 ms|-0.39%|
|FRAME CPU包含均值|1.509956 ms|1.632531 ms|+0.122575 ms|+8.12%|
|FRAME CPU包含 P95|2.102800 ms|2.680000 ms|+0.577200 ms|+27.45%|
|SPARSE_REGIONS CPU包含均值|0.659931 ms|0.670813 ms|+0.010882 ms|+1.65%|
|SPARSE_REGIONS CPU包含 P95|1.320700 ms|1.168300 ms|-0.152400 ms|-11.54%|
|TRANSLATION CPU包含均值|0.476094 ms|0.513844 ms|+0.037750 ms|+7.93%|
|TRANSLATION CPU包含 P95|0.603000 ms|0.959400 ms|+0.356400 ms|+59.10%|
|SPARSE_QUERY_PREPARATION CPU包含均值|0.024294 ms|0.023344 ms|-0.000950 ms|-3.91%|
|SPARSE_QUERY_PREPARATION CPU包含 P95|0.035600 ms|0.031900 ms|-0.003700 ms|-10.39%|

两个版本均PASS，保留完整resident source/mesh与22个fresh request身份；组合用例clone 2432→0（-2432/-100%），refit 2432→2432（0/0%）。最终scale-final.pfm两版本SHA256同为A01B70D91E31F680AA7ED2B8ED83F29963A2CD8648F0902C78085329E2A14890。source增量的region均值没有改善，translation和FRAME存在退化，不能把局部灯树结果或组合整链收益说成MC恢复180/200FPS。阶段有包含/重叠，不求和；LIGHTING/LIGHT_TREE在该采集窗口无事件，不把日志0当其总执行耗时已测为0。最终package 55/55、Local 77/77身份核验通过，1621个运行依赖与可执行shader文件锁定旧7.3.1字节，NVIDIA runtime 21文件与SDK 81文件核验通过。

## 全代码覆盖方法

全src/main文本（含shader、hpp、服务配置）、自有构建/tools/SDK patch建立文件与结构/生命周期/同步/分配索引；初始900文件清单漏掉部分扩展，已更正。以下是该时间点清单，不是逐行语义验收，也不是声称全代码零问题。手工深审重点为当前执行链、公共契约、资源归属、deferred和外部lease。

|模块|文本文件|行数|维护边界|
|---|---:|---:|---|
|buildSrc|1|120|构建插件|
|demos|24|3694|示例，不归因当前MC帧时|
|renderer-nvidia|58|10543|NVIDIA vendor接口与interop，保持资源契约|
|renderer-rtxpt|114|15634|当前场景/资源/队列/光照adapter，主要重构范围|
|gradle|5|622|构建逻辑|
|renderer-core|502|152989|Vulkan/generic公开能力，当前MC native链不执行；不能整块删除|
|renderer-api|274|28570|公开协议/不可变输入，保留|

原始覆盖与逐文件索引在build/renderer-audit/api-maintenance-audit/complete-owned-source-index.json、rtxpt-managed-surface-index.json、managed-contract-audit.md及对应静态索引。二进制vendor资源单列，不假装反编译审核。

## 公共契约与下放边界

- Renderer单writer/close串行；minimumSceneRevision不是任意历史快照；scheduled revision/sequence必须与真实像素一致。
- ResourceVersion要求仅storage shape/usage变化才换generation，ordered write保持同代并带fence；ResourceMutationKey区分同allocation内容写入。
- deferred必须零保留submission/native状态；不可撤销原地写必须位于全部可defer门之后。
- 输出plane等consumer fence后才复用，但AS只需保护实际trace读者；输入HostSurface request/resource generation不可被合并改写。
- CPU MeshAsset不可变所有权保持，GPU原地更新不意味着允许外部可变别名。
- RTXPT/Donut/NVRHI负责现有scene/AS/storage/queue执行和同步；特有deterministic光源/host baseline/gain/neutral128与MC输入转换保留必要adapter，不能偷偷换beauty/ReSTIR效果。

## 审计发现的正确性收尾

application patch原ArrayDeque累计无界，已改publication大小的权威shadow与4字节dirty BitSet，不保留patch对象。最终12项通过，覆盖完整publication失败保留重试、256/257脏区边界及10万次deferred patch。跨线程observation用不可变owner观测快照，非owner不调用native；跨线程与closed观测通过。

空场景bootstrap已改Donut内存场景入口，使用显式内部状态消费，不以basename猜来源；移除生产完整PNG/glTF/bin导出死协议，公开loadNativeScene保留。空/含mesh reset、公共文件和真实同名文件导入均通过。先前重复native初始化崩溃由错误文件加载入口留下null scene触发，已改为明确创建非null Donut场景并保留原加载生命周期；另外补回原空JSON携带的managedLighting标志。失败证据保留，这些不是MC崩溃。

GPU application patch首轮因旧receiver扩展ABI a55…与当前f767…不匹配而失败，未放宽验证；正式离线工具重编DXIL后4字节、相邻、间隔、重叠patch均通过。最终BLAS原地属性更新、输出deferred/retry身份、活AS排除、非兼容替换及删除复用通过。发布工具补compatible-managed-resource-locality证据分支，保留旧分支与通用严格身份链，真实JSON及17项拒绝用例通过。API共16类受影响检查通过，未重跑MC。

## 正式交付与主线停止点

- API源码/工具/文档已全量提交并推当前分支：e4c755398fda349d6789e83d0f826f10f048dc3f；随后四模块7.3.2发布Maven Local；独立纯文档回执c32ab99009bab743d9476ae0bdd8ae176bcff1a7已推送，API工作区干净。未切分支、未建worktree。API回执为<local-root>/code/APIs/RTRendererAPI/docs/quality/retained-locality-release.md及同目录data/retained-locality-release.json。
- 主线gradle.properties已接7.3.2；compileJava、compileGametestJava、jar、verifyRendererRuntime通过，8任务中5执行、3按Gradle输入判断up-to-date。此前稳定身份8项测试已通过，没有无理由重复。当前Loom不提供remapJar，首次任务选择失败（4.960s）后改用实际jar任务，失败日志保留，不当JVM或客户端崩溃。
- 最终包build/libs/mcvulkanrt-1.0.0.jar SHA256：8440ceb6602feaa56df38c05d2150d4c6b76846c7eebf86230109800a47aaf6f。主线运行时四模块哈希与正式Local一致。
- 嵌套JAR逐payload核对：api545、core1391、nvidia80、rtxpt113项，共2129项全部与正式Local相同；各模块只多Loom生成的fabric.mod.json，版本均7.3.2。证据build/renderer-audit/managed-renderer-package-identity.json。
- JNI SHA256：4960e5284e256c032338e0d5f3d5003305bc76065708fdb55b9a428320e7147a；runtime ZIP：08b87a2bbe9d33af4090409dd30d1d66fe9fa7c79d30d0c37689e7d95af672f5。

|步骤|旧值|新值|绝对差|变化|
|---|---:|---:|---:|---:|
|API package-only|无同条件配对|88.591s|—|—|
|API package身份核验|无同条件配对|16.027s|—|—|
|四模块Maven Local发布|无同条件配对|11.653s|—|—|
|Local身份核验|无同条件配对|16.496s|—|—|
|主线编译/打包/运行依赖核验|无同条件配对|88.630s|—|—|
|主线包内payload核验|无同条件配对|5.649s|—|—|

API package Job峰2.405GB，主线构建Job峰1.651GB，包内核验Job峰0.022GB，均为各进程树提交峰而非任务管理器内存。各重任务串行、Job cap9.5GB+host reserve0.5GB；无修后MC内存或FPS数据。本轮已停在人工启动前，不自动开窗。

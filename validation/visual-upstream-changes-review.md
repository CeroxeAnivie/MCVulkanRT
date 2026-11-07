# 7.0.0 之后的视觉修复与上游边界审查

日期：2026-11-07。只读审查生产代码；本报告是唯一新增文件。未构建、未运行 GPU 或客户端、未切分支、未建 worktree、未使用 computer use。

## 1. 范围与取证口径

- API 仓库：<local-root>/code/APIs/RTRendererAPI。
- 排除基线：eb38882ce6341f5cc0327ceff92124dfd71982a9，提交名 Prepare 7.0.0 local release and clean diagnostic artifacts，gradle.properties 明确为 7.0.0。
- 审查终点：fe0e0af0bb84db571c6f95b9ba02a5bc9185dafb。范围是基线之后的 42 个提交，包含候选改动；不把候选算作已正式发布。
- 消费方对照快照：<local-root>/code/MCVulkanRT，93222d26fd0e99b03897605929b33aa0f4564c5e。
- 下文 API 文件行号均指 fe0e0af 快照；历史文档被后续改名时明确指出历史提交。主代理正在重接桥接层，工作树现状不能代替这些固定快照。
- 只审视觉修复、视觉契约及其责任归属。资源池、上传、BLAS、诊断、内存、崩溃和一般性能改造不展开。混合提交只抽取视觉部分；历史像素测试只证明对应夹具，不证明原版上游有缺陷，更不证明属于官方推荐接法。

复核方式：git show 提交:仓库相对路径；例如 git show fe0e0af:renderer-rtxpt/src/main/cpp/RtrNativeLighting.hlsl。

## 2. 最新判定边界与直接结论

**用户最新纠正优先：所有自有视觉、诊断、兼容及正确有用的性能修复均须外置到 API 独立桥接层，禁止进入 RTXPT。** API 独立可选 DIY 光照/亮度映射允许，不因“在 API 中自写”就判违规或要求移 MC。B 层新增文件复制进上游树/修改 Shaders.cfg 也须外置；C 层修改官方原文件须恢复原版再找外部适配。两者含义不同，不能把 B 谎称改了原 NEE/BSDF；诊断和兼容也没有改本体例外。是否重复上游等价能力和维护面另审。

本报告按三层标记：A＝API 自有文件；B＝把新增自有文件复制进上游构建树并增加编译项；C＝修改上游原有文件/行为。B 证明构建输入并非纯原版，但新增文件本身不等于修改原版核心算法；C 才需逐项判断改了什么，以及能否改用上游支持入口。

用户最终补充：全部我们自己的修复／增强都必须独立在桥接层，禁止进入 RTXPT 本体。因而 B 也必须迁为上游源树之外的独立资产与构建步骤；保留 B/C 的事实区别，不能把 B 错报成修改原 BSDF，也不能因文件是新增就允许继续注入上游。视觉、诊断、兼容修复均适用。

1. **确实存在 C 层改动。** tools/patches 中有对 RTXPT 原 PathTracer、NEE、BxDF、DenoisingLayers、Donut Scene/Streamline/ToneMapping 的补丁；构建脚本实际应用。基线仍是 NVIDIA 1.9.0 的 303b408ab81790a5051abd7573830b7a4112eb8e，不能证明补丁后的原文件保持原版。
2. **也存在 A/B 层独立 pass，不能一概判为改了 RTXPT 核心。** 7.1.0 的 RtrNativeLighting.hlsl 在 API 自有源码中做 trace/shadow/source/gain/GI，随后复制到 Rtxpt/ProcessingPasses 并由 API 原生 pass 调度。它不是原版 RTXPT NEE/BSDF/MIS，但“非原版算法”与“改写原版算法”不是同一结论。API 可选 DIY 本身允许；按最新规则，复制与编译接线必须外置，不再保留源树注入，也不能冒称官方推荐。
3. **宿主视觉政策进 API 是事实，不再一律判错层。** L1/特殊衰减、中心支撑、sum/max/channel-max、baseline、sun/moon/fog、RGB 响应表、gain、编码及合成本可由消费方承担，历史实现确实在 API。按新授权可以作为 API 自有可选能力保留，前提是边界清楚、不改上游原实现，也不能声称本身是 RTXPT 原生能力。
4. **通用正确性需保全。** 方向/矩阵/属性正确转交、合法投影、精确尺寸、历史有效性、透明输出契约和错误传播不能因回退补丁而丢失。用锁定上游支持入口表达；没有支持入口时明确缺口，不凭本次报告授权重新打原文件补丁。
5. **当前活动路径有限。** 消费方快照 TerrainRenderer.java:18–21 只请求 DIRECT_GAIN，选择 HOST_RESPONSE_RATIO_V1；:52 为 NativeLightingReconstruction.NONE。自有 direct/host-response 活跃，classic gain 公式未走当前模式；一跳 GI、GI RR、完整 beauty、host-primary 与完整透明背景合成不应说成当前每帧都在运行。

## 3. 逐项视觉修复清单

| 编号 | 版本／提交 | 当时解决的视觉问题 | 改动位置与层级 | 最新边界下的判断／当前 direct-only |
| --- | --- | --- | --- | --- |
| V01 | 7.0.1／de976bb | 灯 range/castsShadow/spot/方向缺失或编码不一致；黑天空把烘焙太阳乘黑 | C：incremental-lighting.patch 改 EnvMapBaker、RTXDI bridge、PackingUtils、PolymorphicLight、NEE，附 HostManaged 条件 | 有通用适配也有自定义衰减响应；即使条件启用仍改了原文件。当前 direct 走自有 RtrAnalytic/RtrSource，不等于每帧走该 beauty NEE |
| V02 | 7.0.3／5c65388 | 连续 1 ULP 光照变化反复清 RR/NRD 历史，照明闪烁 | A＋C：API CONTINUOUS 契约配合上游 Sample/历史失效接线 | 有效性策略可由 API 暴露，但不得绕过上游合法失效。限 analytic、ReSTIR/SHaRC 关闭等前提。当前 direct 无 GI RR/NRD |
| V03 | 7.0.3／5c65388 | primary 背景改变误伤照明；RGB 编辑误伤 masked coverage 失效 | A＋C：背景与照明分离及材质失效分类 | 可由消费方或 API 可选能力提供，不因所在 API 判错；需清理原文件侵入。当时仍 opaque 输出 |
| V04 | 7.0.4／b9dbba3 | RR guide 强制 alpha1、标记变化未重建、alpha0 残 RGB、cutout/背景/UI 不一致 | C：transparent-background.patch 改 Streamline、guides、PathTracer coverage/miss、PostProcess、ToneMapping；A/B：自有 GPU 合成 | alpha 契约与可选合成本身允许；直接改原 guides/path tracer/tone-map 是独立问题。当前 direct 不走完整透明 beauty 分支 |
| V05 | 7.0.5／b806c65 | 外部输出/resize 精确尺寸；MASKED/TRANSLUCENT 动态切换维持材质能力 | A＋C：frame-preparation.patch 及尺寸接线，MaterialsBaker/PTPipelineBaker/Sample/Streamline | 通用正确性可留，不能据此保留修改原文件的实现方式。不把排列数减少当视觉修复 |
| V06 | 7.1.0／ad6d265 | 清晰底图仅加直接光/遮挡和可选一跳 GI，不跑 beauty；旧增亮及不同源组合 | A：自有 NativeLighting/Style；B：复制到 ProcessingPasses 并加 Shaders.cfg；部分 SparseDirect 还由 C 接入原 shader | **独立可选 DIY 允许。** 它不是原版 RTXPT 算法，但不凭这一点判为改核心；B/C 必须分别处理。当前 direct 真正执行 API 自有 pass |
| V07 | 7.1.0／ad6d265 | host primary 分工、emission/environment 防重复、lobe/radiance AOV | A/B：RtrHostAov；C：host-surface.patch 改 Hit、Sample、PathTracer、NEE、DenoisingLayers、BxDF | 这是直接改原光输运文件的重点项。策略可作为独立 API 能力，但不能靠改 RTXPT 原算法接入。当前 direct 不走 host-primary beauty |
| V08 | 7.1.0／ad6d265 | emission 压缩误差；矩阵布局、旋转叠非均匀缩放错误 | C：ShadingData emission 改 full float；A：矩阵/TRS 转接 | 矩阵修复可留独立适配；full float 明确改变原版存储，不是外围搬运。无支持入口时列缺口。当前 direct 矩阵相关，beauty emission 补丁非当前活动路径 |
| V09 | 7.1.1／0a78724；7.1.5／729f0e9 | 顶点色/alpha/barycentric、纹理材质相乘、角色/删除恢复；masked scalar opacity 丢失 | A：NativeLighting.hlsl:110–142/171 起；C：masked-alpha.patch 改 Donut Scene::UpdateMaterial | A 独立修复允许；C 强制 data.opacity=material->opacity，覆盖 Donut 默认，源于 API coverage 约定，不能称官方 bug。当前 direct alpha 候选相关 |
| V10 | 7.1.1／0a78724 | 真 GI RR、guides/motion/depth/coverage，薄 receiver 移动不残留照明 | A/B：native_rr、GI reduce/upsample/resolve；C：Streamline 访问/绑定接线 | 独立 GI DIY/RR 接入允许，但不能称原版 RTXPT GI；需用官方支持方式移除 C。当前 GI/RR 关闭；scale2 是画质/性能取舍 |
| V11 | 7.1.1／0a78724 | 半分辨率边界不一致、薄边漏色/跨边插值 | A/B：深度/法线/identity/coverage 引导重建与宿主合成 | 本可消费方做，也可 API 独立可选提供；不单凭此判污染。上游等价与维护面另审。历史 RR 测试不代签当前 direct 合成 |
| V12 | 7.2.0-rc.10／3a780ba | BOX 最近点切向与旧中心方向不同；持灯/静态源遮挡终点不符合旧画面 | A/B：CENTER_BOX/SPHERE 与自有 EvaluateSource/SupportShadow，默认 NEAREST_POINT 保留 | 模型差异非上游 bug。中心方向、固定容差本可消费方承担；按新授权可留 API 可选 DIY，不能注入 RTXPT 原 light/shadow 算法。当前源支撑相关 |
| V13 | 7.2.0-rc.10／3a780ba | 晃动/受伤旋转后的合法投影被误拒 | A：ExactProjectionState 逆投影中心判定及共享光线原点 | 通用 API 适配正确性可留；不改上游原 shader。当前 native direct 参数相关 |
| V14 | 7.2.1／e14289c | 手持/掉落/放置统一 lightmap 响应；动态球支撑独立半径 | A/B：RGB 表、HostResponseGain:636–648、静态覆盖/回退、sun/moon、compact255 | API 确实实现了宿主政策，但**最新授权允许其为独立可选能力**；不强制迁 MC。没有证据表明本项改了 RTXPT 原 NEE/BSDF，不能凭复制目标就下此结论。当前 HOST_RESPONSE 活跃 |
| V15 | 7.2.2／f5d670b | 旧 publication 留 response 尾部随机值，JNI 随机拒绝 | A：host_response_lookup.h:5–13 显式初始化全部 640 对 | API 自有兼容修复，不改视觉公式或上游实现。作为 V14 防回归保留 |

## 4. 必须分清的实现层次

### 4.1 自有 pass、构建树新增文件、原文件改写是三件事

- RtrNativeLighting.hlsl:111 读 receiver；:184 起筛候选；:222 trace；:251 shadow；:338 sum/max/channel-max；:427 源衰减和支撑；:658 一跳 GI；:697 main。
- rtxpt_native_lighting.h:230 起创建 app/ProcessingPasses/RtrNativeLighting.hlsl；:580 起 Dispatch，:660/:690 实际发出 compute。
- Build-RtxptBridge.ps1:1319–1321 把自有 HLSL 复制到 RTXPT/ProcessingPasses；:1326–1345 改原 Shaders.cfg，增加自有 pass 的编译项。这是 A→B 的构建耦合，不能把新增 HLSL 说成原版文件，也不能仅因同目录就说它改了原版 BSDF/NEE。
- API 自有 trace/GI 的维护面、与上游能力是否重复，是另一项架构问题。按最新用户边界，它作为独立可选 DIY 允许；本次不凭“自写”授权删除。独立 pass 的外部编译与官方支持接入可以消除源树注入；是否已有足够官方入口仍需主线核对。
- 与之不同，host-surface.patch 实际修改原 PathTracerHandleHit、PathTracerSample、PathTracer、NEE、DenoisingLayers、BxDF、ShadingData。即使 HostPrimary 为可选分支，也属于 C；不能因默认不开就说上游原文件未改。
- 另一条不同于独立 native pass 的链是 7.1.0 新增 RtrSparseDirect.hlsli：其 :2 起实现自有 RtrSparseBsdf；RtrSceneDirect.hlsli:53 include 它，:155 调用，再通过原 PathTracer 中既有 RtrSceneDirect hook 进入 beauty 光输运。新增文件本身是 A/B，通过修改过的原路径参与光输运是 C 耦合；当前 direct-only 不执行这条 beauty 链，不能混为同一个 pass。

### 4.2 特殊源模型与画风

- RtrNativeLighting.hlsl:435–451 自行定义 L1 或 falloff/inverse-square；:338–356 自行定义亮度 winner、逐通道 max、sum 与稳定 tie-break。
- :442–464 自行决定中心方向、内部支撑、球半径和遮挡终点。rc.10 文档明确这些是为了恢复宿主旧 shader 行为。
- RtrNativeLightingStyle.hlsli:10–19 自行把 baseline、dynamic/all-local、remaining、visibility、fog、sun、moon 组合成 gain；:21–23 定义 gain/GI 编码。
- 上述不是普通字段搬运，而是 API 自有的视觉政策实现。本可由消费方做，按最新授权也可由 API 独立可选模块提供；必须清楚标明 DIY，与原版 RTXPT 输出区分。它们和 V01 对原 PolymorphicLight/NEE 的补丁不是同一个层次。

### 4.3 宿主 RGB 响应并非“表直接传给上游”

- RtrNativeLighting.hlsl:625–634 双线性采样宿主 RGB 表。
- :638 决定静态覆盖替换 local，未覆盖时用 max(baseline,dynamic)；:639–641 处理太阳/月亮可见性；:643–648 算 after/before、零分母回退、雾与可见性混合及限幅。
- RtrNativeLightingEncode.hlsl:7–12 根据 response 位把紧凑编码范围从 15.65 改成 255。
- 这套算法实现具体宿主亮度语义，事实归属在 API 自有文件。最新授权允许这种独立可选实现，不要求只传原始数据或强制移 MC；但不能称其为 NVIDIA 原版亮度算法，也不能为了接入它修改原版算法。

### 4.4 透明能力：独立合成与原版改写分开

- rtxpt-transparent-background.patch 包含 Streamline alpha 资源创建/重建、primary coverage/miss、guide alpha、PostProcess 和 ToneMapping 的修改。
- alpha 生命周期、覆盖率和预乘契约是一般互操作；背景、tone-map、UI/宿主合成本可消费方负责，也可以 API 独立可选提供。问题在改原版路径，不在“API 提供合成”本身。
- rtxpt-host-surface.patch 和 RtrHostAov.hlsli:23–41 会过滤宿主拥有的 light contribution。可选 AOV/ownership 能力本身允许；通过修改原 PathTracer/NEE/BSDF 实现则仍违反新边界。必须查是否有上游支持的外部入口，不能把注入 patch 当官方接口。

### 4.5 C 层原文件修改清单（仅视觉相关）

| 补丁 | 上游原文件类别 | 实际改变 |
| --- | --- | --- |
| incremental-lighting.patch | EnvMapBaker、RTXDI bridge、PackingUtils、PolymorphicLight、PathTracerNEE | 天空/太阳输入、灯参数编码、HostManaged 衰减/spot/shadow，改变原灯光路径的条件行为 |
| retained-resources.patch 的视觉部分 | Sample、MaterialsBaker、PathTracer | 连续历史/背景与材质失效接线；本报告不展开其资源性能部分 |
| transparent-background.patch | StreamlineIntegration、DenoisingGuidesBaker、PostProcess、Sample、PathTracer、ToneMapping | alpha 资源/覆盖率、miss、预乘/量化及 tone-map 行为；RtrPreSrHistory 是自有新增文件，不能列成官方原文件 |
| frame-preparation.patch 的视觉部分 | MaterialsBaker、PTPipelineBaker、Sample、DeviceManager、StreamlineIntegration | 精确输出/resize 与材质动态排列接线；不把线程和缓存性能改造算视觉修复 |
| sparse-lighting.patch | Sample.cpp、ShaderResourceBindings.hlsli | 新增结构化光源/树绑定，属于原文件绑定接线改变；不是直接替换 BSDF/NEE 算法 |
| host-surface.patch | Sample、ShaderResourceBindings、DonutBridgeCommon、PathTracerSurfaceBridgeDonut、PathTracerHandleHit、PathTracerSample、PathState、PathTracer、PathTracerNEE、DenoisingLayers、BxDF、ShadingData | primary 交接、lobe/source ownership、AOV 与 full-float emission；其中多处确实改原光输运实现 |
| masked-alpha.patch | External/Donut/src/engine/Scene.cpp | 覆盖原 masked opacity 打包默认值；不是 API 外部数据结构自改 |

以上修改多数带开关、条件或仅宿主分支。条件范围限制影响面，但不改变“上游原文件被修改”的事实。是否现在执行，见逐项表，不能把未执行分支当当前画面或性能根因。

## 5. 历史视觉证据及其限度

下表引用原仓库保存的报告，本次没有重新运行，也不转述性能收益。

| 修复 | 保存的历史证据 | 不能据此声称 |
| --- | --- | --- |
| 7.0.1 灯语义/天空 | docs/quality/rtxpt-incremental-lighting.md：字段开关实际改变像素，第 20 盏方向灯进入采样，黑天空不再把太阳乘黑 | LDR PNG 不是 HDR 能量穷举；不能证明 NVIDIA 原始默认语义错了 |
| 7.0.3 背景解耦 | docs/quality/rtxpt-retained-incremental-updates.md：129023 个背景像素变化，101377 个内部像素保持，内部误差 0；另有连续光照重建闪烁对照 | 当时仍是 opaque；不能据此声称宿主透明合成已经正确 |
| 7.0.4 透明输出 | docs/quality/rtxpt-transparent.md：物体内部 raw RGB 一致；RR 内部 MAE .000219/255、max 1/255，透明源/cutout/玻璃和背景/UI 公式检查 | 像素正确性不决定应由 API 还是消费方实现；原文件修改另审，不代签当前 direct-only |
| 7.0.5 尺寸/材质 | b806c65:docs/quality/rtxpt-frame-preparation-705.md:8–10：MASKED/TRANSLUCENT 增量切换；960×540、640×360、2560×1600、641×361、3001×1703 及返回尺寸精确 | 不证明所有 DPI/物理屏或宿主消费方均验过 |
| 7.1.0 host surface | docs/release-independent-native-and-host-lighting.md：raw AOV、lobe/source ownership、once emission、矩阵/TRS；记录 .25 emission 编码为约 .258 的精度差 | 修复自有协议不等于原版上游必须采用这些 source ownership 规则 |
| 7.1.1 属性/GI/RR/边缘 | docs/quality/lighting-repair-validation.md:9–15：顶点色/alpha、barycentric、28 次 SDK evaluate、32 帧薄 receiver、3392 新暴露像素，最大积分误差 5.91885%，GL guides | 有真实 RR 不等于 GI 采样来自原版 RTXPT；RR 关闭时不能引用该结果代签 |
| 7.1.5 masked opacity | docs/quality/optimization-closeout.md:54、238 及 resource-latency.md:24：保留 masked opacity 修复，属性/拓扑专项通过；补丁直接显示覆盖 Donut packer | 不能把本 API 的 coverage 约定说成 Donut 官方 bug；19 份 HDR/guide 搬运逐位一致不是新画面改进 |
| rc.10 中心支撑 | docs/release-source-visibility.md:19–25、37、43：16 张 GPU gain 图/813 检查，中心最大绝对误差 .001735999，小图界限 .008；最近点默认未改 | 旧效果模型不等于物理模型；固定夹具不代签整个真实世界 |
| rc.10 投影 | docs/release-host-contract.md:7、16：85608 条光线、48 组旧误拒变换，最大方向分量误差 2.3002566e-7 | CPU oracle 不是新增整场 GPU 视觉验收 |
| 7.2.1 宿主响应 | docs/quality/host-response-and-sparse-upload.md：7 帧缺表/静动态/半径/遮挡/表更新/编码；GL 3762 个 RGB 检查，新编码最大相对误差 .02205597 < .023 | 固定表/夹具不能证明所有手持/掉落/放置场景均肉眼一致；也不能证明算法归 API |
| 7.2.2 lookup | docs/quality/flight-resource-hotspots.md:55–59、74–77：poison 构造覆盖 384 对尾部，旧 publication 和后续局部提交通过 | 修随机拒绝不是亮度公式改进 |

## 6. 不记作 7.0.0 后新增视觉修复的内容

### 6.1 基线已有的上游定制

在 eb38882 的 Build-RtxptBridge.ps1 已存在以下内容：RTR_EXACT_SMALL_POINTS、RTR_SPLIT_POINT_ENVIRONMENT、summed continuous BSDF over native mixture PDF、directional sampling domains、HostDLSSFixedExposure、RtrSceneTransportTrace、RtrSceneReplayCache。

因此，不能把当前所有 NEE/BSDF/MIS/玻璃/固定曝光补丁都追责为 7.0.0 之后新增。后续把内联逻辑整理成 patch、修复重复应用或反馈块重入，也不自动构成新视觉算法。父任务的全量纯上游接入仍需处理这些既有改动；这里只按用户指定时间边界归因。

### 6.2 性能动机的算法变化

7.0.2／532940d 的 SCENE_ANALYTIC 大灯集合从完整求和改为自有空间灯树重要性采样，每 receiver 63 次、含 5% 均匀支持。历史 docs/quality/rtxpt-retained-702.md:16、32、54 明确：单帧噪声分布不同，质量对照只是 35 灯、48 帧线性 HDR 平均。这不是本次“解决视觉问题”的修复项，所以不展开性能数据；但它也不能被说成原版上游实现或逐帧像素不变。其上游原路径耦合和重复能力归主线另外审查。

7.1.x–7.3.x 的源遍历剪枝、资源身份、上传/arena、BLAS、缓冲池、诊断和内存修复不作为新视觉效果列入。为证明这些性能改动没有损坏画面而做的图像 oracle，不能倒过来叫“视觉修复”。

7.3.3／3c61362 的首帧 CONTINUOUS eligibility/bootstrap guard 修复解决首帧报错/回退，是契约与可用性保护，不是新的光照画风；同样不借机展开性能和崩溃专项。

## 7. 按最新边界重新接入时的保全清单

- **优先处理 C，而不是因为 DIY 就删 A。** 精确回退本批目标范围内对 RTXPT 原 shader/核心行为/默认实现的更改，改用已核实的上游支持入口；必要的独立 API DIY 保留为显式可选能力。不能整仓 reset 或借此丢既有功能。
- **B 单列改造。** 新增自有 shader 的编译/打包必须外置，不复制进 ProcessingPasses、不修改 Shaders.cfg；通过有依据的外部扩展方式接入。不把复制本身等同改了原 BSDF，但同样不得继续注入源树。
- **原始“哪些本可消费方承担”问题的答案：** V06 的画风/gain、V07 的 source ownership、V11 的宿主边缘合成、V12 的特殊源支撑、V14 的 lightmap 响应都可由消费方承担，历史上由 API 实现。按最新授权这是可选架构归属，不是必须迁 MC 的违规清单。
- **重复能力和维护面另审。** API 自有 trace/shadow/GI、灯树、重建与上游是否有等价，需逐个对应入口和语义；已有等价应收敛，但不能用“自写”这个标签代替等价证明，也不混同“污染上游”结论。
- **保全视觉契约。** 不丢输入/坐标/矩阵/顶点属性、精确尺寸、alpha/AOV、历史和同步/错误语义。若原版不支持既有需求，明确列缺口和代价，不偷改默认、也不擅自改变用户要求的画面。
- **只补受影响验收。** 方向/天空、masked scalar/texture/vertex alpha、非均匀缩放、晃动投影、透明/预乘及源亮度一致性。当前 direct-only 不假装验证已关闭的 GI/RR。
- “光过渡梯度太强、肉眼可见”仍是待调查观察，本专项不擅自调图，不用历史测试冒充已修。

本报告只给代码、历史证据和最新责任边界结论，不宣称已完成迁移、画面验收或性能恢复。

后续只读接法复核另见 visual-bridge-reintegration-review.md；它基于纯官方导出源，核对真实调用挂钩、外部编译和具体功能缺口，不重复本报告 42 个提交审查。

# 纯上游之外的视觉桥接复核

日期：2026-11-07。继 visual-upstream-changes-review.md 的 7.0.0 后历史审查。本次只读核对外部接法，不重复 42 个提交审计；未构建、未运行 GPU/客户端、未改上游或 API 生产代码。

## 1. 边界与来源

所有自有修复都放 API 独立桥接层。API 可保留独立、可选的 DirectGain/HostResponse 等 DIY；禁止把新增文件复制进 NVIDIA 源树，禁止改原 Shaders.cfg、原 shader、核心算法、默认实现或诊断/兼容代码。允许破坏性 API 迁移到 8.0.0 不等于可以悄悄改变画面语义。

- API 根目录：<local-root>/code/APIs/RTRendererAPI。
- 官方导出：build/upstream-rtxpt/source。
- 来源清单：build/upstream-rtxpt/source-manifest.json，标明 NVIDIA-RTX/RTXPT、v.1.9.0、303b408ab81790a5051abd7573830b7a4112eb8e。
- 本次逐文件核对 Sample.h、Sample.cpp、AdvancedSample.cpp、shaders.cfg、Rtxpt/CMakeLists.txt、Donut ShaderFactory.h/.cpp，均与清单 SHA256 一致。不是全树重新身份验收。
- 导出目录没有独立 .git。git -C source rev-parse 会向上找到 API 父仓库，返回 API 提交号，不能拿它作为 NVIDIA 身份。以下官方行号来自该导出源；API 自有行号为本次只读时内容，owner 修改后可能移动。
- 已授权 API owner 独占生产代码。本报告给接法和检查项，不替 owner 改生产、构建或发布。

## 2. 可以保留的最小外部 DirectGain/HostResponse 路线

**现有独立 pass 已有自己的 constant buffer、binding layout、PSO 和输出，不需要修改原 RTXPT PathTracer/NEE/BSDF。** 最小迁移是把 shader 编译和加载位置外置，再由官方实际调用的派生类挂钩调度它；不是删除 DIY，也不是宣称其 trace/光照算法已经由 RTXPT 原生托管。

| 现有 API 自有位置 | 外部最小接法 | 上游依据／限制 |
| --- | --- | --- |
| rtxpt_native_lighting.h:216–244 Prepare | 保留独立 nvrhi BindingLayout/ComputePipeline；使用外部 bridge ShaderFactory，改变或外部映射 app/ProcessingPasses/Rtr*.hlsl 的逻辑加载路径 | Donut ShaderFactory.h:98–113 公开构造函数接受任意 IFileSystem 与 basePath；ShaderFactory.cpp:62–110 按 basePath/name.bin 加载 |
| RtrNativeLighting.hlsl、Style/Encode、Dynamic/Deep/Reconstruct、GI reduce/upsample/resolve 等 | 保持在 API 目录；桥接层独立 shaders.cfg、ShaderMake 目标和产物目录；include 官方 Donut 头可以只读引用，不复制自有文件进官方目录 | Donut/compileshaders.cmake:28–50 公布 CONFIG/SOURCES/DXIL/INCLUDES/SHADER_MODEL；:164–177 组 ShaderMake 命令；官方 Rtxpt/CMakeLists.txt:54–65 示范 helper 调用 |
| rtxpt_native_lighting.h:580–624 Dispatch 输入 | 用官方 scene 的 instance/geometry/material/descriptor table、官方已更新的 TLAS；自己的源表、attributes、baseline/response、application data 保持独立资源 | Donut Scene.h:145–148 公开取表/缓冲；Sample.h:79 GetScene，:347 protected scene，:401 protected TLAS，:283–290 protected bindless layouts |
| rtxpt_native_lighting.h:616–624 绑定、:690 dispatch | 继续自己的两套 layout/bindings，不把自有 t96/u96 等塞入官方 global set；保留当前帧资源引用直到实际 GPU 完成 | Sample.cpp:3382 明确 binding set 必须匹配预先创建的 layout；自有 pass 不需要 AddCustomBindings 扩展原 layout |
| HostResponseGain、gain 编码、source visibility、vertex/role attributes | 保留在 API 独立 shader/数据协议；所有自有字段进自有 Constants/Buffer，不再写 pt.RtrScene*、覆写官方 padding 或给原 path tracer 加 RTR_* 宏来激活注入逻辑 | 旧 rtxpt_jni.cpp:538–548 和 :642–677 依赖原文件补丁，不能原样搬到纯官方 SampleConstants |
| 精确 direct 输出 | 自有纹理按请求 width/height 分配并对 dispatch 尾部做边界检查；只把真实请求尺寸回交消费方 | 不必修改原窗口/beauty RenderTargets 的尺寸政策；641×361 等不许暴露工作组 padding |

外部编译目标可调用 Donut helper，概念参数是：TARGET=rtr_bridge_shaders、CONFIG=API 自有配置、SOURCES=API 自有 HLSL、DXIL=API 外部 runtime/bridge/dxil、INCLUDES=只读官方 External/Donut/include 与所需官方头路径。配置内保留实际使用的宏排列，不能丢掉 group/composition/analytic/counting 等变体后复用旧二进制。

ShaderFactory 的 basePath 指向上述外部产物目录。可以改变自有 shader 逻辑名，也可在外部文件系统保持旧逻辑名；逻辑名里有 app/ProcessingPasses 不代表物理文件必须位于上游树。二进制查找、宏排列清单、源码 hash 和扩展 ABI 必须一致，缺文件要明确报错，不能偷偷回退上游旧缓存。

**CMake 注意：** 官方 Rtxpt/CMakeLists.txt:61 等使用 CMAKE_SOURCE_DIR/External；不能随意把官方工程 add_subdirectory 到一个新的桥接根工程，假设路径仍正确。可以分别构建未改官方目标并在独立桥接工程链接，或采用 owner 选择的外部配置机制；本报告没有运行配置，不能宣称某种包装已经编译通过。不要为省事再 append/include 到官方根 CMakeLists。

## 3. 哪些挂钩真的能用

| 官方入口与位置 | 确认的执行时机 | 用途与约束 |
| --- | --- | --- |
| Sample.h:237 OnRenderTargetsRecreated；Sample.cpp:2756 调用 | render target 重建通知 | 标记桥接分辨率相关资源失效；不要在回调外还保留旧尺寸引用 |
| Sample.h:259–264 UpdateCustomResources；Sample.cpp:2952 调用 | 官方灯光准备后，:2955 bindless validation 快照之前 | 创建/重建桥接纹理和 descriptor；派生 AdvancedPathTracer 时保留其调用链，以免丢掉已有 SHaRC 资源工作 |
| Sample.h:254–257 UpdateCustomConstants；Sample.cpp:3077 调用 | 官方 constants 上传前、SampleRenderCode 前 | 可上传桥接自己的 CB/源表；只触碰官方已支持字段，不新增 SampleConstants 成员或偷占 padding。先 chain 原实现以保留其工作 |
| Sample.h:162 SampleRenderCode；Sample.cpp:3081 调用 | scene/BLAS/TLAS、材质与灯光更新后 | 记录独立 DirectGain/HostResponse dispatch；direct-only 不调用 AdvancedPathTracer::SampleRenderCode，否则该实现会 :39 PathTrace、:41 Denoise。beauty 模式需原样 chain，再处理独立输出 |
| Sample.h:239–241 AddCustomBindings；Sample.cpp:3516 调用 | 原全局 binding set 重建时 | 仅适合原 layout 已存在且语义合适的 slot/placeholder。Sample.cpp:407 已创建 layout，:3382 要求精确匹配；该 hook 本身不能扩展 root layout。自有 pass 用自己的 layout 最简单 |
| Sample.h:243–246 GetCustomPTPipelineGlobalMacros | 原 pipeline 构建的已有宏扩展入口 | 只可选择原版认识的配置；新加 RTR_* 宏不会自动产生官方不存在的 shader 功能，更不能再补原 shader 来识别它 |
| Sample.h:248–252 UpdateCustomLighting | **只有声明，官方 Rtxpt 全树没有调用** | 不可依赖它上传/执行灯光；不能为“修 hook”又改官方源码。用实际调用的 UpdateCustomConstants 或自有 SampleRenderCode |

官方 AdvancedSample.cpp:114–129 自身也强调资源应在 UpdateCustomResources 创建，使 descriptor 在 bindless 快照前存在；这不是任意调整的调度细节。若自有管线使用 ResourceDescriptorHeap，Sample.h:285–289 要求对应 heap layout 最后；现有旧式 bindless table 管线应继续匹配其实际 HLSL，而不是只改布局名称。

AdvancedPathTracer 的定义在官方 AdvancedSample.cpp:27，而不是稳定导出的类头。现有桥接通过外部翻译单元包含未改官方实现再派生，属于源码级适配；不能称 NVIDIA 支持的稳定二进制 ABI。公开 virtual 挂钩确实存在，但整套宿主封装仍需 owner 编译验证和独立身份标记。

## 4. 不能冒称已被公开入口等价覆盖的缺口

| 原补丁能力 | 纯官方具体情况 | 外部处理与限制 |
| --- | --- | --- |
| 原 HostNativeLightingOnly 直接跳过 beauty 整段 | SampleRenderCode 可跳过 PathTrace/Denoise，但 Sample::Render 之后仍执行 Sample.cpp:3131 PostProcessAA、:3146 PreToneMapping、:3150 ToneMapping | 独立 direct 输出不应当 radiance 送进 tone-map。最小 hook 路线仍有官方前后处理成本；不能声称已实现旧零-beauty尾处理或性能恢复。若需覆盖 Render，需明确额外生命周期维护面，不能补原分支 |
| host-primary 在第一交点交接、lobe/source ownership 过滤、各路径 AOV | inspected Sample/PathTracer 公共入口不提供旧 HostPrimary 那套逐 hit/path-state 过滤接口；旧 host-surface.patch 改原 Hit/NEE/BxDF/DenoisingLayers | 自有独立 pass 的能力可保留；但无法仅在最终 RGB 上准确倒推出各 lobe/emission/environment 并去重。不能以减一张底图代替精确语义；原 beauty 能力若暂缺须显式标记 |
| masked scalar opacity | 官方 Donut Material.cpp:90–101 对 AlphaTested/TransmissiveAlphaTested 将 constants.opacity 设为 1；:109–111 保留 cutoff | 独立 pass 可在自有材质 override buffer 保留 full-float scalar，再与 texture/vertex alpha 相乘；别再改 Donut Scene::UpdateMaterial。不要烘到 8-bit vertex alpha 而悄悄改变 cutoff。纯原版 beauty 若改用已有 opacityTexture 等输入表达，还需专门验证，不冒称旧效果天然一致 |
| full-float beauty emission | 官方 ShadingData.hlsli:53–60 的 active 分支固定 RGB10 log pack；不是现成 runtime 选项 | 自有 raw output 可用自己的 full-float 数据；不能用宏参数假装改了原版 packed emission。保留原 beauty 时需披露精度差，不能再改 #if0 或字段 |
| 透明 primary coverage、RR alpha 与最终预乘 | 原补丁改原 PathTracer coverage/miss、guides/PostProcess/ToneMapping；本次未找到同等的外部 coverage 路径注入口 | DirectGain 自有 receiver alpha/coverage 可外置；beauty 的玻璃路径透明度不能仅凭最终 RGB/depth 精确重建。独立 alpha 合成允许，但要明确它的输入契约和差异 |
| 原 FilterReconstructionInput 中段 pre-SR history | 官方 Sample.h/.cpp 没有该扩展方法；SampleRenderCode 返回后仍由基类进行 AA | 自有输出可单独后处理；没有依据把对 beauty 的“同一中段插入点”宣称已迁移。不得为保留位置再补 Sample |
| 原 HostFrameToken 与 evaluate-local GI RR | 旧 native_rr.h:166 调新增 HostFrameToken；官方 StreamlineIntegration.h:148 是 private token，无该 getter | 可考虑公开 StreamlineInterface::SetConstants、SetDLSSRROptions、TagResourcesGeneral、TagResourcesDLSSRR、EvaluateDLSSRR；不应再加 getter。但公开 tag 实现为 eValidUntilPresent，不等价旧八资源 eValidUntilEvaluate。无 Present 离屏必须先解决生命周期；当前 direct RR关闭，不需伪装迁完 |
| 连续灯光历史 | 原 CONTINUOUS 涉及上游历史失效，不能单凭 public macro 保住任意旧历史 | 自有 DirectGain/HostResponse 继续以自己的当前帧输入和输出语义执行；完整 RR/beauty 必须遵守原版失效契约，尚无等价证据时明确缺口，不偷跳 reset |

公开 Streamline 依据：External/Donut/include/donut/app/StreamlineInterface.h:325–360、385–398；实现 StreamlineIntegration.cpp:1311–1313、1460–1467 明确 eValidUntilPresent，:1491–1503 自己使用 private frame token。其 normal/roughness、specHitDist/specMotionVectors 互斥要求也不能漏掉。即使以后使用官方 Streamline 低层外部 API，也要单独管理合法 frame token/viewport，不能读取私有字段或重初始化同一个已启用实例来规避。

## 5. 迁移后的视觉检查清单

以下是待执行清单，不是 PASS。只复验真实受影响项；当前 direct-only 不跑已关闭的 GI/RR 来充数，也不启动客户端。

| 检查 | 必须保留的语义与关键反例 |
| --- | --- |
| 静态/手持/掉落亮度 | 同一源等级、颜色和有效几何条件下，用同一宿主响应；近处、远处、遮挡、白天/夜间分别比较。不得恢复旧 12 倍系数或另加自动高光压缩冒充一致 |
| 中心支撑与阴影 | BOX 共面 slab、单位发光体、球内/球外但 AABB 内、体外遮挡、动态半径单独变化；保留当前方向/终点/容差和真实遮挡者，不全局跳过发光实例 |
| 源组合 | sum、亮度 max、channel-max，各 group 独立；同分 tie-break、RGB 彩源、静动态混合；不得用平均或少算源改变旧画风 |
| HostResponse | 16×16×RGB、双线性插值、staticCovered 替换及未捕获 baseline 回退、sun/moon、fog/visibility；before=0、after=0、零分母限幅、只更新表不改场景都覆盖 |
| lookup 定义值 | 640×float2 全部定义；旧 512-float publication 仅覆盖前 256 对，新增 384 对尾部应为确定的零；poison 构造、缺表拒绝和后续局部提交覆盖 |
| 紧凑编码 | response 0/1/255 与旧 15.65 范围，RGB 解码和输出 alpha；保留模式位，不能拿旧 shader 解新编码。只沿用已声明容差，不靠放宽断言消除差异 |
| alpha 与材质 | scalar、base texture alpha、opacity texture、vertex alpha 独立及乘积；cutoff 两侧极近值、缺省白色、同 material 更新/恢复、前后面、shadow 与 primary 接受一致 |
| 属性/几何 | barycentric、材质×纹理×顶点色一次相乘；旋转加非均匀缩放、法线方向、role、删除/恢复、instance/geometry/material ID 迁移后不串色/串遮挡 |
| 投影 | 受伤旋转/行走晃动、非对称投影、jitter、GL/D3D 深度范围与反向深度；同一 inverse projection/origin，不丢精确仿射中心支持 |
| 输出尺寸/边缘 | 2560×1600、641×361、3001×1703 与 resize 返回；direct 输出按真实尺寸。薄边/深度不连续/法线变化/identity 边界不跨物体漏光，原合成画风保持 |
| 当前帧有效性 | 源/材质/姿态/geometry/表变化后输出 fresh sequence/revision，不用旧帧或部分场景遮盖失败；新 frame 不残留旧 motion/coverage |
| 天空/太阳 | 黑天空不把太阳乘黑，primary 背景变化不改变内部照明；只对迁移后实际仍承诺的能力执行 |
| 可选 beauty/透明/GI RR | 只有恢复公开等价接法后才验 alpha0无残RGB、预乘、玻璃/masked、AOV去重、guides/motion/depth、薄 receiver 新暴露清零及 RR生命周期；不以未启用作为通过 |
| 渐变观察 | 保留用户“光过渡梯度过强”的记录，不在外置迁移中顺手调衰减/滤波/编码来改观感；若效果变化需独立定位来源 |

## 6. 上游纯净检查的两条防漏

1. 原文件逐项 hash 与来源 manifest 一致，只证明原文件没有变；还必须枚举源树额外文件，拒绝 Rtr* 自有 HLSL/头、附加 CMake/config 和其他第三方修复被放入。当前 Assert-RtxptUpstream.ps1:23 起的 export 分支只逐 manifest 校验，没有额外文件集合对照；Git 分支 :63 又明确允许 untracked 依赖。它们都不足以单独证明“没有新增注入”。本报告只指出，不改 owner 代码。
2. 原文件和新增文件以外，还要确认运行包实际加载的是官方 core/shader 与外部 bridge 对应身份；不能清了 source 却继续使用历史 patched cache。外部 bridge 有自己的源码、配置、二进制与 hash，不能被算作 NVIDIA 原版内容。

本次结论：DirectGain/HostResponse 能作为 API 外部独立 pass 保留，已有官方资源/常量/渲染挂钩和 Donut 外部 shader 编译加载能力可用；但 UpdateCustomLighting 是未调用声明、原 layout 不能任意扩 slot、direct-only 后处理旁路与若干 host-primary/透明/RR 精确语义仍有缺口。代码迁移、编译和画面验收由 owner/主线后续完成，本报告不代签。

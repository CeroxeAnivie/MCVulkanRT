# 上游原生接入与外部适配迁移

2026-11-07。当前目标为 **API 8.0.0：瘦身、迁移、验证**。用户已允许破坏性 API 调整并要求持续执行；此前“暂停构建／等待专项”和 7.3.5 计划已被覆盖。本文件不是完成报告。

## 工作与保全

- 主工程 <local-root>/code/MCVulkanRT 保持当前分支；API 位于 <local-root>/code/APIs/RTRendererAPI。不新建 worktree，不以回退上游为由丢未提交工作。
- 迁移前源码已上传 GitHub：API fe0e0af0bb84db571c6f95b9ba02a5bc9185dafb，主工程 93222d26fd0e99b03897605929b33aa0f4564c5e。当前新增迁移尚不能视为这些提交的一部分。
- API 当前仅构建 renderer-api 与 renderer-rtxpt，前者纯契约，后者正向依赖前者。旧 renderer-core、renderer-nvidia、自有 Vulkan 渲染路线及旧演示已删；不保留双后端兼容壳。
- API 生产文件按代理分工独占；主代理协调消费方接线、验证和最终交付。最终合并／删分支必须先保全全部工作，不强删独有提交。

## 铁规则

1. 核心尽可能原生。RTXPT／Donut／NVRHI 已有等价能力就直接调用并删除重复实现，不能以猜测自写更快为由维护两套。
2. 上游保持原版。自有视觉、诊断、兼容和正确有用的性能适配全部在外部桥中；禁止 patch、文本替换、宏／链接拦截、改原 shader／默认策略，或拷自有文件进上游树后改其编译清单。
3. 独立 API DIY 可以保留，但与原版算法分别标明。当前自有直接光增益 pass 不能叫作“原版 RTXPT 光照”；没有等价能力或实际公开入口就说明差异和代价，不能静默改画面。
4. 接法依据锁定版本的真实公开调用点和示例。存在声明不等于会执行，更不能自行补一个上游本不存在的入口。
5. 诊断止于真实 RTXPT 调用边界。仅有官方现有数值接口时才向内部延伸，没有就写未展开，禁止注入探针或读取 private 状态。
6. 纯度、编译、局部出图、输出正确性和整体性能分别验证；删行数、分配次数及小夹具数据不代签快飞目标。

## 当前实现方向

官方基底是 RTXPT v1.9.0，commit 303b408ab81790a5051abd7573830b7a4112eb8e。源码 build/upstream-rtxpt/source 有来源清单校验，既拒绝原文件变化，也拒绝清单外自有文件；不使用旧 build/rtxpt-sdk overlay。

外部桥把通用 packet 接到原 ExtendedSceneTypeFactory、SceneGraph 和 Scene.Refresh 等资源入口，原版承担资源／上传／AS。必要外部身份与采样元数据不写进原版 MaterialConstants flags；纹理过滤使用已有 Donut／NVRHI 硬件 sampler。独立 AdapterShaders 使用单独编译清单和 factory base，不注入官方 shader 树。

原版按进程 EXE 查 shader／资产，且自己解析真实 argv。自有 rtrenderer_jvm_host.exe 位于官方 bin，使用公开 JNI Invocation API；RTR_JVM_DLL／CLASSPATH／MAIN、OPTION_COUNT＋OPTION_0…、ARG_COUNT＋ARG_0… 传 Java 配置，真实 argv 留原版。无 CRT 伪写、私有 Java launcher 或 IPC 协议。主工程启动接线直接复用 Loom 的真实配置。

API 新诊断使用固定有界事件环，只记录 VALIDATION／TRANSLATION／RESOURCES／LIGHTING／ATTRIBUTES／RTXPT_FRAME。最后一项是含等待的 wall boundary，不是 GPU busy；原版 GpuProfiler 没有可供本桥读数的 observer，因此内部未展开。MC 自己的截取／合成／CPU／GL GPU 诊断仍由 MC 负责，OFF、异步输出和丢失计数继续验证。

## 既有修复的去向

“合理语义保留”与“旧实现原样搬迁”是两回事。当前源码已按下列边界迁移，但**尚不能称为全部迁完且逐项有效**；生产 proof 的 native 崩溃尚未解决，完整负载未运行。

| 既有职责／修复 | 当前归属与代码依据 | 当前验证边界 |
| --- | --- | --- |
| 资源注册、纹理加载／上传、GPU 资源与 AS 生命周期 | 改由原版 SceneGraph／TextureCache／Scene.Refresh／PathTracer 接管；API 的 rtxpt_upstream_resources.h 只做 packet、身份与必要转换 | 旧自管 arena／上传 worker／BLAS 周转策略不沿用为新运行路线；不能由此断言资源长尾与峰值已消失 |
| 稳定资源身份、材质关联、差量发布与 TRS 约定 | 外桥 Resources.Apply 保留实际变更及关联反查，材质走原 dirty 契约；不能无损表达的变换明确拒绝 | 仍须高频替换／删除、失败重试与本帧一致性验证 |
| 亮度映射、经典增益、中心／半径遮挡、透明／顶点色与 lightmap 响应 | 自有 RtrNativeLighting.hlsl／Style 与辅助属性保留于 API 外桥，不写回原版 shader 或 MaterialConstants flags | 手持／放置／掉落统一响应、阴影、透明及原画面语义尚未逐项复验；120 个 shader 编译不代签画面 |
| 自有直接光的稀疏源、区域、属性差量与有限信号 | RetainedLightTree／rtxpt_sparse_lighting.h／rtxpt_native_lighting.h 当前仍是外桥扩展；原版灯光则走原 LightsBaker | 保留不证明已是最薄实现；上游若有等价接点仍必须替换，完整数量级数据尚缺 |
| 纹理采样 | 原生硬件 sampler；外桥单独传采样策略，原版 beauty sampler 保持原样 | 最近／线性、寻址、cutout 与更新仍须新路径验证 |
| 共享输出、同步、本帧身份、lease 与错误传播 | rtxpt_signal_frames.h／rtxpt_upstream_jni.cpp 保留互操作契约；Session 在原 owner 线程请求真实新帧 | 双 API GPU 所有权、关闭重开、失败释放和输出完整性尚未通过生产验证 |
| 诊断与 OFF | RtxptDiagnostics 固定 1024 槽环＋增量游标；旧私有 native 状态／诊断导出退役，上游无官方数值接口就未展开 | CPU 检查通过不代签整链 OFF、写出收尾与诊断成本 |
| 上游本体补丁、overlay、CRT 拦截、旧 Vulkan／组合器与旧私有 ABI 测试 | 退役；外部 CMake 目标、AdapterShaders 和标准 JNI 宿主替代旧接法，不把旧补丁逐行移植 | 上游完整性与 JNI 符号检查通过；真实生产 proof 尚崩溃，不能写运行全部有效 |
| MC 捕获、底图、lightmap 输入、GL 合成、UI／天空和 MC 自身诊断 | 继续由 MC 承担，不因本轮全部搬到 API；API 不接管宿主已经完成的工作 | MC 仍正式 7.3.3，8.0.0 接线未完成，无新画面／FPS／稳定性结论 |

## 已通过与尚未通过

| 检查 | 当前事实 |
| --- | --- |
| 纯上游 Core 与外桥编译 | 已通过，不代表生产功能已迁完 |
| JVM 宿主调用 | 14／14 通过，含 Unicode、空参数及生命周期 |
| 运行时提取 CPU 检查 | 7 组通过，未加载假原生文件 |
| 两模块 POM | rtxpt → api 的唯一同组 compile 边已通过 |
| 原版小场景出图 | 8 帧 256×256 截图、正常退出；初始 GPU 50%，仅功能 proof |
| 保留的 CPU main | 14 个全通过；40.598s，受限运行记录峰值 2.331GB，仅为该次检查记录 |
| 独立 AdapterShaders | 120／120 真编译通过，不代表视觉／实际出帧通过 |
| 最终 native 增量编译 | 31.233s，受限运行记录峰值 0.736GB；不是帧延迟数据 |
| 上游与 native 声明边界 | 4426 个上游原文件完整性通过；DLL 与 33／33 JNI 声明匹配，无多余旧导出 |
| 生产资源／direct／JNI 与共享输出 | 首次后台生产 proof 出现 native 0xC0000005，owner 正在转储定位；非 JIT，根因未闭合，运行验证未通过 |
| 完整通用动态模拟 | 3662 mesh／约 45k source 负载代码接近完成，尚未运行，无均值／P95／P99 结果 |
| MC nativeLightingSmoke 启动接线 | 已改为新 host Exec＋两个既有断言 main，静态 diff check／PowerShell 解析通过；尚未实际配置、编译或运行 |
| 正式包／8.0.0 Maven Local | 尚未发布 |
| 主工程 8.0.0 画面、快飞及稳定性 | 尚未验证；当前配置仍 7.3.3 |

## 完成标准

- 受影响的资源增删、纹理采样、TRS／最终顶点、阴影／透明／动态光、亮度响应与视觉属性逐项有效，不丢本帧语义。
- 输出 sequence／revision／attribute generation／clock 与 ready/completion fence、lease、关闭重开和错误传播正确。
- 诊断 OFF、固定容量、覆盖计数、writer 收尾和实际开销验证，内部缺测不填零。
- API 通用流式模拟覆盖实际数量级和增量操作，从 apply 到 fresh 输出；不得引入宿主专名或逻辑。冷启动和稳态、mean/P95/P99及失败分别报告。
- 正式源码先 GitHub，再两模块 Maven Local 与内容身份；主工程接正式包后按正常地形／创造／指令／16视距／2560×1600／同709格隐藏快飞验证，不降质量换 FPS。
- 同条件报告 FPS、优化／工作量、步骤延迟三组表，旧／新／绝对差／百分比和退化照列。当前移动 180 FPS 未达，不用通用模拟或原版小场景代签。

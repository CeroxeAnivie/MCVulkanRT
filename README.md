# MCVulkanRT · 原生底图与 RT 光照

Minecraft 26.2 Fabric 客户端接入。主路线是 **MC 原生清晰底图＋半宽半高直接光／遮挡＋单张 RGBA8 紧凑增益图＋深度引导 GPU 合成**，GI、RR 和介质关闭。

当前接入 Maven Local **8.0.0** 的 api＋rtxpt 两模块，保留原生底图和经典直接光响应。主源码／gametest 与定向 CPU 回归已通过；本批正在覆盖交付 API 的禁止运行时编译修复，MC 自有合成着色器也改为构建期 SPIR-V。尚无本批有效快飞／画面／稳定性通过结论，不能把 API demo 或删代码量当作 MC 性能恢复。详见[预编译交付状态](validation/precompiled-runtime-contract.md)。

## 原生优先，适配层尽可能薄

- MC 复用原版已经计算好的地形、实体姿态、最终顶点、纹理动画、相机和时钟；稳定身份与差异事务只发布实际变更。
- API 是 RTXPT 的消费者，资源、上传、加速结构和原生渲染循环尽量直接交给官方 RTXPT／Donut／NVRHI。已有等价实现就调用并删除重复实现，不再自建另一套池或调度器。
- 已实现的通用 NativeLighting／Sparse、共享同步与诊断留在 API 外桥。直接光增益 pass 是自有扩展，不能称为原版 RTXPT 光照算法；宿主亮度曲线、画风与最终合成归 MC，现有宿主策略迁出尚未完成。
- NVIDIA 上游源码、核心 shader、默认算法与推荐生命周期保持原版；禁止构建 patch、宏／链接拦截或把自有文件复制进上游树。没有真实公开入口就列限制，不静默降质。
- MC 继续负责自己的场景截取、宿主 lightmap 输入、底图和 GL 合成、UI／手部／天空以及本身的诊断，不把宿主解释器重写到 API。

早期边界与当时验证快照见[上游接入迁移记录](validation/upstream-renderer-contract-handoff.md)，其中历史失败与通过不转签后续制品；当前状态以本 README 及实际交付为准。旧代码已全量上传 GitHub 保全；当前迁移仍在原分支进行，不切主工程分支、不建 worktree。本工程已接入新契约，旧 Vulkan／CPU frame／通用 command／resource 路线不参与生产构建。

## 光照与输出契约

目标继续保留经典增益、中性字节 128、分段编码和四邻点深度引导合成。2560×1600 底图对应 1280×800 单张 RGBA8 增益图；奇数尺寸向上取整，相机投影使用 MC 实际 framebuffer。底图逐 texel 读取，不因降低 RT 尺寸而模糊底图。

保留纯 albedo、染色、UV、lightmap 基准、实例姿态及必要离屏阴影贡献，不能把原版已烘焙 AO／明暗再次当作 albedo。透明 cutout 使用实际 alpha；只在确认完整纹理与顶点 alpha 实心时选择 opaque 快路。手持、放置和掉落的亮度响应属于本次受影响回归项；强梯度的肉眼观察继续[保留记录](validation/lighting-gradient-observation.md)，不因迁移擅改画风。

D3D12→GL 交接校验同 GPU LUID，ready/completion fence 与 LightingFrameLease 保持真实 GPU 所有权。每帧严格核对 sequence、scene revision、attribute generation、clock、格式和尺寸，禁止缓存旧信号或漏场景语义换 FPS。

旧完整 beauty 源位于 src/rtxpt，不参与当前生产构建；本项目自己的旧 Vulkan RT 世界和 RtxptComposedRenderer 不是新路线的一部分。

## 诊断

H 切换状态 HUD；F8 为诊断总开关，F9 切换摘要／深度。MC 自己的 CPU、GL GPU、CSV、JFR 与有界异步输出继续保留；运行时 OFF 应停止新采集，已有样本有界收尾。

API 诊断正在迁移到 schema 3 的真实外部边界：VALIDATION、TRANSLATION、RESOURCES、LIGHTING、ATTRIBUTES、RTXPT_FRAME。RTXPT_FRAME 是含原生等待的墙钟时间，**不是 GPU 忙时**。原版没有可读取数值的官方接口时，内部明确为“未展开”，不注入探针或访问 private 状态。旧 arena／index／admission／protocol／GpuMonitor CSV 不作为新接口兼容目标；历史记录保持原 schema 和制品身份。

新诊断输出、OFF 行为和开销仍须在本次生产路径中验证，不能引用旧通过记录代签。MC 自己有完成样本的 GPU 时间与 API 边界时间分开报告，包含耗时不能直接相加。

## 当前性能证据

唯一已完成足量真实快飞的当前基线来自 7.3.3 的 managed-creative-flight：正常地形、创造／指令、视距 16、2560×1600、DEEP，初始 GPU 1%。

| 项目 | 旧正式依赖实测 |
| --- | ---: |
| 静止 | 249.38 FPS |
| 创造快飞 300 tick／709 格／转向 72° | 39.9638 FPS |
| API_JOIN 平均／P95 | 14.8688／40.565 ms |
| 实际直接光 dispatch 平均／P95 | 0.92／2.11 ms |
| TLAS 平均／P95 | 0.15／0.30 ms |

快飞窗口有真实位移，但随后 renderer 关闭重开遇到属性分配失败，**整轮仍失败**。完整三组表、身份和根因见[验收记录](validation/managed-flight-acceptance.md)。这些数字不是 8.0.0 收益；移动 180 FPS 仍未达标。

## 构建与验收

Java 25、Fabric Loader 0.20.1、Fabric API 0.161.0+26.2。只嵌入同版本 renderer-api 与 renderer-rtxpt；LWJGL、JOML、fastutil 复用 MC。原版 RTXPT 按 EXE 位置找资源，新启动接线复用 Loom 的 classpath／参数，通过官方 bin 旁的标准 JNI JVM 宿主运行；接线和正式包仍待完成验证。

所有构建、测试、客户端和辅助进程经 tools/Invoke-BoundedBuild.ps1，任务进程树总上限 10 GiB，Gradle --no-daemon，重任务串行。代理只配置调用进程，不写入项目。普通文档修改不触发重构建或重跑已过项。

修后仍以同一 709 格路线测量，不能降视距、分辨率、速度或场景完整性。先记录 GPU 初始占用，高于 10% 或没有基线时 FPS 只作观测；分别报告静止／移动、优化工作量、各阶段延迟的旧值、新值、绝对差和百分比，平均与 P95 分开，退化照报。

自动验收默认后台隐藏，不显示、置前、抢焦点，不使用 computer use。明确人工亮窗时为正常地形、创造、允许指令、窗口化，用户自己操作；不部署启动器，不覆盖玩家配置或存档。验收使用 MC 原版 260（无上限）、VSync 关闭并记录节流原因；普通客户端跟随玩家设置。隐藏渲染目标尺寸验证与真实前台全屏验收分别记录。

API 验证完成后先全量上传源码／工具／文档至 GitHub，再发布 Maven Local，主工程随后接正式制品。未正式交付的候选不代签可运行版本，不发布 Maven Central。

## 历史证据

validation/ 中历史审核、失败、性能、截图与制品身份保持原样。7.1.x／7.2.x 的 GI／RR、双 HDR、旧生存步行或静止成绩不代表当前直接光快飞，也不作为本次迁移通过证明。

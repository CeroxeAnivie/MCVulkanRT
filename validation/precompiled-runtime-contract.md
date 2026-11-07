# 正式运行时禁止后编译

用户于 2026-11-07 明确要求 API 与 MC 最终成品禁止任何形式的后编译；API 有实现修改时仍覆盖发布 Maven Local 8.0.0，不改版本。继续遵守先完整提交并上传 GitHub、后发布 Local、MC 核对正式制品再验证的顺序。原 RTXPT 源码禁改规则和唯一非交互进度窗补丁例外没有扩大。

## 本批 retained 迁回与正式依赖

2026-11-07：API main 的 ed97ee517f3ea160766ba7b373cd47de6b9fec99 已先推 GitHub，再覆盖发布 Maven Local 8.0.0。MC verifyRendererRuntime 已确认只使用正式 api/rtxpt 两模块，无 runtime override 或候选 classpath。api JAR SHA-256 保持 8f7a6c06ccaa3d08c3e7c70eb44fe72ffc84564d25f10202f5ddf1a06541a62c；rtxpt JAR 为 df2c4d262e553f4c81b5495a6f34052a0658dde3e0f2b64330bf97bc54baa9d8；内嵌 ZIP 为 f96258a10437df8637f180db8797e4d788efd174c1ec57b9c27ee109385acd63；DLL 为 745b4315e08e509fae8bae04ae29db46835769f0faa08484fc485f9dfcfd031f。发布 JAR、内嵌运行包、实际 DLL 身份核对一致。

API 集中修复了误全场材质重导入/AS 重建、属性-only 更新、近半圈和剪切姿态、边界诊断和失败清理。原生生命周期验证抓到 DXR scratch 随临时命令列表提前销毁（D3D12 id 921），现由 fence 保留 owner；外部上传/BLAS/共享拷贝补齐 GPU 队列依赖。提速后暴露的未导入且已归还 lease 错误背压已修复，外部 imported fence 检查保留。官方 20 仓/4426 文件未改，唯一进度窗例外未扩大。

API 48 帧混合合同通过；固定 512 mesh/1024 source 流式负载 69/69 fresh 通过，60 个移动样本 apply→fresh 平均 221.172→32.7867ms，P95 302.5894→61.4477ms；这是合成 pipeline 结果，不是 MC FPS，移动 180 目标仍未达到。旧控制最终弦长断言误差与新 oracle 差异已单列，未改变负载和计时代码。完整审计/各阶段均值P95及退化见 API docs/quality/retained-migration-audit.md 与 data/retained-migration-performance.json。

MC retained-streaming-flight 尚未创建客户端：默认 C 盘缓存解包因磁盘空间不足失败（C 剩约5.9GB，JAR约2.04GB，解包还需额外空间），不产生 FPS 样本。后续 retained-streaming-flight-cache 仅在本机 JVM 参数使用公开 top.ceroxe.rt.rtxpt.cache 指向 D:/RTRendererCache；仍从正式 JAR 校验并解包，不指定自编译 runtime，不删除旧缓存。正常地形、创造/指令、16视距、2560×1600、无VSync、260无限速、DEEP 隐藏快飞测试进行中，初始 GPU 0%。

## 当前结论

旧正式 8.0.0 不满足运行时禁止 shader 编译要求；本批候选已经补上有效门禁。API 构建期预编译 150 条校验命令、12 组全局配置；专用宿主和 native 会话启用 Windows 禁止子进程策略，真实启动测试返回 Win32 367。新目录冷缓存介质 4 帧、弹球 4 帧、材质切换 360 已接受帧通过；损坏二进制被 SHA-256 拒绝。尚未取得有效的本批 MC 快飞 FPS，不能据此承诺 MC 旧视觉效果全部保留。

MC 自有合成着色器改为构建期 OpenGL SPIR-V，运行时仅加载二进制、以固定入口创建 GPU shader/pipeline；没有 GLSL 源编译回退。通过 MC shader cache 管理生命周期，sampler 通过显式 location 绑定，计算公式和采样质量保持原样。MC 原版自身的资源包／GLSL 渲染器不属于本项目重写范围；本批没有声称禁止原版加载其自己的 shader。主源码、gametest 及构建期 SPIR-V 编译通过；precompiled-native-flight-fixed 隐藏客户端实载 vertex 1328 字节、fragment 6748 字节，均记录 sourceCompiler=false。

2026-11-07 后续原生崩溃已定位到 DXR 1.2 混合 OMM／非 OMM 几何的零地址解引用，而非 JVM。API 桥接通过释放可选 OMM baker 选择原版普通 BLAS 路径，保留直接光自身逐命中透明覆盖判断；同一网格不透明／裁切六帧及拓扑替换回归退出 0。初次仅关闭 OMM 使用开关不能阻止结构重建重新排队，已被回归证伪并替换；上游源码未修改。修复已推 GitHub 060d043c，随后覆盖发布 Maven Local 8.0.0。renderer-rtxpt JAR SHA-256 为 605d6cc900ed1c6c9966b090aaaa3f8ca5d378c250053d423c2c9fb20df8bda7，内嵌 runtime ZIP 为 81c21846501acbff985670eada0d227ac15f1a3e86c0c383ffba26cfaafb7495；api JAR 保持 8f7a6c06ccaa3d08c3e7c70eb44fe72ffc84564d25f10202f5ddf1a06541a62c。完整正常地形快飞待实测，不用小场景替代 FPS 结论。

API 支持清单内配置，未收录的任意数字质量排列会明确拒绝；扩充必须离线构建发布，不静默换画面。整个渲染宿主禁止启动其它子进程，外部程序应由启动器进程启动。当前流程为验证后全量源码上传 GitHub，再覆盖 Maven Local 8.0.0，再由 MC 核对正式制品。API 实现与证据见 <local-root>/code/APIs/RTRendererAPI/docs/quality/precompiled-runtime.md。

## 实际证据

- API 源码目录：<local-root>/code/APIs/RTRendererAPI；正式 api/rtxpt 两模块 8.0.0 已接 MC。
- `build/renderer-audit/native-commit-flight-jni/run.log`：客户端创建正常地形之后，原版 PTPipelineBaker 调用正式 runtime 内的 DXC 编译 BUILD/FILL/SHARC 材质特化。日志包含 DXC `Out of Memory`，Job 峰 9.500 GB，退出 1。此前启动脚本的 NUL 重载、空输出流和 JNI 不支持 Java launcher 的 @classpath 文件三处接线缺陷均已分别修正；这些失败都未产生有效性能窗口。
- `RTR_RTXPT_REQUIRE_PRECOMPILED=1` 虽然由验收脚本设置，当前 API 生产源码没有读取该开关；不能将它描述为实际生效的编译限制。
- 对上述三个失败命令在受限 Job 中串行调用原版 DXC，均编译成功，进程树峰 0.222 GB。这只是失败定位，**不是可接受的交付修复**。临时脚本 `build/Warm-NativeShaders.ps1` 和本机缓存不得进入正式方案或作为发布前提。
- `native-commit-flight-discrete` 随后还遇到 Gradle daemon 的 Graal/JVMCI 崩溃（hs_err_pid44488.log），Job 峰 9.510 GB。没有完成静止或移动采样，不给 FPS 收益。没有在收到禁止后编译的新要求后继续启动客户端或编译着色器。
- 新 JNI host EXE 最初没有本机 java.exe 的独显偏好，OpenGL 选中 Intel。仅给精确的已提取 host 路径补了相同的 Windows `GpuPreference=2;`；原值及应用值保存在 `build/native-host-gpu-preference.json`，不写入项目通用配置。后轮日志中的适配器身份才是验证依据。

## 代码根因与边界

以下均为只读查看当前锁定的官方源码，尚未修改原文件：

1. API `renderer-rtxpt/build.gradle.kts::packageRtxptRuntime` 打包了 `ShaderDynamic/Tools`、`ShaderDynamic/Source` 和缓存，但没有预编译完整性及运行时禁止编译的有效门禁。
2. API `RtxptRuntimeBundle.verifyBin` 仍要求真正的 DXC 文件和动态源目录存在；现有检查证明安装完整，不证明只读二进制加载。
3. RTXPT `SampleCommon/ShaderCompilerUtils.cpp::ShaderCompilerConfig::Initialize` 要求编译器路径存在。`BuildDxcCommand` 的哈希纳入源和 include 的绝对路径。
4. RTXPT `SampleCommon/PTPipelineBaker.cpp::CompileIfNeeded_Enqueue` 同样把源/include 绝对路径和宏纳入缓存键；缓存不在或落后于源时间就生成 DXC 命令。`ComputePipelineBaker` 有同类逻辑。直接复制构建机的散装缓存到另一安装路径不能证明命中。
5. API 的 `PathTracer::Render` 对非空场景调用原版 `AdvancedPathTracer::Render`；随后才在 `SampleRenderCode` 执行独立直接光 pass。因此 MC 虽只请求直接光，仍会走到原版的材质/PT pipeline 准备。不能把这部分说成单纯 MC shader 或旧光照公式变化。

不采用以下规避：改官方核心源码、偷偷增加第二个内部补丁、伪造编译器/着色器成功结果、减材质语义、降采样质量、让玩家首次启动预热，或放宽内存限制掩盖失败。动态缓存搬运、预编译导入与编译禁用的接法必须明确对外，不把缺失配置静默改成另一种画面。

## 必须补齐的交付验证

- 构建阶段产生最终支持配置、材质组合和独立扩展所需的二进制及来源身份；开发构建的编译器仅用于构建。
- 明确安装目录变化后的原版缓存身份如何保持正确；有公开的上游入口先复用，无入口如实记录约束，不擅自修改上游算法或私有状态。
- 正式运行缺失、不匹配或损坏产物时明确失败，禁止退回编译、临时下载工具或生成替代 shader。
- 用全新缓存目录及另一安装路径验证正式包，记录子进程和文件变化；首次/重复启动、静态和动态材质、两个 demo 与 MC 受影响路径均须覆盖，不能复用本机手工补过的缓存签收。
- 发布 8.0.0 的新哈希并让 MC 使用这些正式字节验证。仍需 MC 亮度/阴影正确性及正常地形创造快飞结果；编译和 API demo 通过不代签它们。

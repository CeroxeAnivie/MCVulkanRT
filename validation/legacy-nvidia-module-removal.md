# 旧 renderer-nvidia 模块移除记录

日期：2026-11-07。API 仓库：<local-root>/code/APIs/RTRendererAPI。用户允许 8.0.0 破坏性收口并删除自有旧 Vulkan 路线；本次授权范围仅 renderer-nvidia/** 的 Git 受控旧源码、资源和构建声明。

## 已执行

删除前该模块 git status 干净，未发现未跟踪且非 ignored 的文件。逐文件精确补丁实际删除 79 个受控文件，未递归删除模块目录。

| 类型 | 删除数量 |
| --- | ---: |
| 模块 build.gradle.kts | 1 |
| src/main/cpp | 34 |
| src/main/java | 23 |
| src/main/resources | 1 |
| src/test/cpp | 1 |
| src/test/java | 19 |
| 合计 | 79 |

复核：git ls-files --deleted -- renderer-nvidia 得到 79 项；全部目标文件物理不存在。renderer-nvidia/build 仍存在，生成制品及证据未动；未跟踪非 ignored 列表前后均为空。没有整仓 reset、分支/worktree 操作或提交。

仅该旧模块生产文件被修改。未改 renderer-api、renderer-core、renderer-rtxpt、settings.gradle.kts、root build.gradle.kts 或 tools；这些区域由主代理/API owner 收口。未构建、未跑 GPU/客户端、未加任何上游内部探针。

## 为什么可独立删除

- renderer-rtxpt/src 对 renderer-nvidia 包、模块名和 nrd_session/rtxmu_session/streamline_runtime/NvidiaNative 等旧模块实现引用为 0。
- renderer-rtxpt/src/main/java 中，本次检查到的非 api/rtxpt 包 core 引入只有公共 SPI RendererBackendProvider，不依赖本模块的 NVIDIA/Vulkan 实现。
- 被删服务注册为 META-INF/services/top.ceroxe.rt.renderer.feature.VulkanFeatureProvider，属于旧 Vulkan feature provider 链。
- 旧模块 Java 仅 compileOnly renderer-api/renderer-core，并在测试时依赖二者；它不是当前 RTXPT 源码共享层。Gradle 的间接运行时闭包和测试替换仍需其他 owner 清理，不能因无源码 import 就说整个构建已干净。

## 被删模块专属构建链

旧 CMake/Gradle 内容取自 Git HEAD，未恢复到工作树：

- 独立 JNI DLL rtrenderer_nvidia.dll，包含 NRD/NRI、RTXMU Vulkan manager、Streamline Vulkan reconstruction/frame-generation 桥接。
- CMake 原第 61、82 行分别 add_subdirectory NRI、NRD；:144 链接 NRD NRI rtxmu。
- :66 只嵌入 NRD SPIR-V；:94–97 设置 RTXMU_WITH_D3D12=OFF、RTXMU_WITH_VULKAN=ON，并使用 Vulkan headers。
- 原 Gradle :98–108 接收 NRD_ROOT、NRI_ROOT、RTXMU_ROOT、STREAMLINE_ROOT；这些旧模块配置与任务随 build.gradle.kts 删除。
- 删除的是旧模块依赖边，不是删除 D 盘 SDK、RTXPT 自身的 Donut/NRD/Streamline/RTXMU 依赖或官方导出源码。SDK 和生成证据保持原位。

## 跨模块剩余引用（删除时观察）

这是给负责方的清理清单，不在本子任务内修改。各 owner 可能正在并行改这些位置，行号需以工作树复核。

| 位置 | 尚存内容 |
| --- | --- |
| settings.gradle.kts:53 | include renderer-nvidia |
| root build.gradle.kts | 四模块发布/许可证描述、staging/runtime closure、POM闭包、验收任务和打包文件列表多处引用 |
| renderer-api/build.gradle.kts:60、64、73–74、384 | runtime/test dependency、substitution、license entry |
| renderer-core/build.gradle.kts:40、206、339 | testRuntimeOnly、测试 classpath 的旧 provider 过滤 |
| renderer-core/.../feature/VulkanFeatureProvider.java:8 | 旧可选 provider 模块的说明文字 |
| renderer-rtxpt/build.gradle.kts:33–34、277、619 | substitution 与四模块 SDK 文件清单；源码实现无该模块 import |
| demos/hex-ball/build.gradle.kts:16 | runtimeOnly 旧模块 |
| tools/Collect-NativeManagedResourcesEvidence.py | 四模块常量 |
| tools/Test-BlasReuse.ps1、Test-RendererMaintenance.ps1 | 旧模块构建列表 |
| tools/Test-ResourceLatency.ps1 | 排除旧模块 configure/compile 任务 |
| tools/Verify-FlightHotspotRelease.py | 四模块身份及旧 DLL 检查 |
| tools/Verify-IncrementalDiagnosticsRelease.py | 四模块及旧 DLL 制品验证 |
| tools/Verify-NativeResourceChainRelease.py | 旧 JAR/DLL 交付核对 |
| tools/Verify-ResourceLatencyRelease.py | 四模块/旧 DLL 验证 |

删除后针对 root/buildSrc、三个剩余模块、demo、tools 的受控源码/构建/工具扫描，排除历史 docs/json/ABI 后，匹配 15 个文件。它们是跨模块收口事项，不能先跑构建再把“模块不存在”当新回归。

## renderer-core 旧 Vulkan 残余：只读范围

没有删除 renderer-core 任何文件。下表是现有受控路径范围，不代表每个文件均可不做依赖核对直接删除。

| 主源码路径（均相对 renderer-core/src/main/java/top/ceroxe/rt/renderer） | 文件数／内容 |
| --- | --- |
| backend/vulkan/** | 102；VulkanGpuScene/renderer host、提交、资源、光照与 medium/CUDA 路线等 |
| feature/** | 20；VulkanFeatureProvider、feature session/context、NRD/Streamline资源契约等 |
| rt/acceleration/** | 92；旧 Vulkan AS/BLAS、geometry/scene 管理 |
| rt/device/** | 54；旧 Vulkan device/queue/内存/遥测 |
| rt/pipeline/** | 67；旧 Vulkan pipeline/shader/帧/合成 |
| rt/material/** | 12；旧材质/纹理路径 |
| rt/runtime/**、rt/diagnostics/**、rt/RtSceneReadiness.java | 3、2、1 |
| scene/**、orchestration/**、根包辅助文件 | 另有 39、6 及若干共享/宿主类，需按实际调用区分，不在本次授权内清除 |

资源：renderer-core/src/main/resources 有 371 个受控文件，包括 RendererBackendProvider 的 ServiceLoader 注册、bootstrap/gpuscene raygen/hit/miss 和 GLSL/compute 资源。测试方面 backend/vulkan 有 66 个受控文件，feature 有 5 个；其他 rt 测试需负责方进一步对应。

旧 core build.gradle.kts:43–54 仍发布 LWJGL core/glfw/vulkan/vma、shaderc 与 Windows natives；:214 后有大量 Vulkan 测试/硬件门槛任务。这些都是后续旧路线清理范围，本次只读，不擅自删除。

本次完成的是 79 文件的实质移除和边界证据；整个 8.0.0 构建/发布状态由主代理与 API owner 继续核验。

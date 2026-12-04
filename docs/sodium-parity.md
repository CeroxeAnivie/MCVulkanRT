# MCVulkanRT 单装平替 Sodium + Iris

**长期目标是让玩家用一个 MCVulkanRT JAR 完整替换 Minecraft/Fabric 实例中 Sodium 与 Iris 的组合，并继续使用原有的模组、资源包和 Iris 光影包。** MCVulkanRT 独立提供 Sodium 的渲染、优化、视频设置和实际生态接口，以及 Iris 的光影包加载、渲染、切换、设置和生态兼容性。最终验收实例移除 Sodium 和 Iris，保留其余用于验证的模组和包，按玩家原有的使用流程检查功能、画面、兼容性和同条件性能。

**Sodium 对应功能和优化必须同时覆盖普通渲染和 RT 接管后的实际渲染路径。** RT 关闭和 RT 接管成功时分别验收功能、画面、兼容性和性能。实测渲染帧时关闭 FG，另做 FG 和 RT 热切换回归。

首个验收里程碑以 Minecraft 26.2 Fabric 上的 Sodium 0.9.1 为对照，按可观察行为、公开接口和对照场景独立实现。长期目标完成需要通过 Sodium 双模式验收，以及 Iris 光影包与 Sodium 对应功能组合使用的单装验收。

MCVulkanRT 自有的 Minecraft/Fabric 代码采用限制竞品利用的[源码可见许可](../LICENSE)，随 JAR 发布。独立 API、原生组件及第三方代码各自适用相应许可。

## Iris 与组合替代验收

用同一批现有光影包对照同版本 Minecraft/Fabric 的 Sodium + Iris 实例。核对光影包发现和启用、游戏内切换、设置修改与保存、资源重载、渲染正确性、第三方模组兼容性及同条件性能。开启光影包后还要验证 Sodium 对应功能和优化继续生效，覆盖玩家原先同时使用 Sodium 和 Iris 的流程。

## 功能验收清单

下表按功能域归组。现有实现必须通过对应场景才算覆盖；能进入游戏、路径中有同名设置、或退回原版均不算完成。

| 功能域 | 单装替代验收 |
| --- | --- |
| 区块构建和更新 | 构建线程与延迟策略可配置；进世界、快速移动、传送、改方块、换维度时正确取消或更新构建，不显示过期区块。 |
| 可见性和剔除 | 验证区块遮挡、雾裁剪、区块面剔除和实体可见性。RT 接管时可以复用可见性数据，但不能误删离屏阴影投射体、RT 所需几何或可影响屏内的光源。 |
| 地形网格和绘制 | 覆盖网格存储、GPU 上传与回收、绘制批处理、区块边缘、不同材质和资源重载。RT 读取同一版本的区块结果，不通过额外启动一套原版渲染来回避缺口。 |
| 透明排序 | 相机移动、透明面交叠或相交、跨区块透明几何时正确排序和必要的面拆分；检查玻璃、水和第三方模型，包括 RT 接管时的透射表现。 |
| 纹理动画 | 仅更新实际需要的动画纹理，重返视野后帧正确；RT 材质采样、阴影透明度等消费者也计算在内。 |
| 视频设置和诊断 | Sodium 对应选项有实际效果，保存后能恢复；可以热切换的选项不用重启；明确有资源重载或重启要求的选项。同步验证硬件和驱动能力检测、故障提示。 |
| Fabric 生态和资源包 | 在不安装 Sodium/Iris 的 MCVulkanRT 实例中，确认 Fabric Renderer API 的实际注册实现，并验证自定义方块模型、物品模型、流体、材质和第三方提交的几何都进入正确的普通绘制与 RT 场景。当前 Fabric API 带有 Indigo 默认 Renderer；Indigo 的存在不等于 Sodium 专属扩展接口已兼容。逐一验证本基准常见模组实际调用的公开接口，不伪装已加载 Sodium。 |
| 支持范围 | RT 关闭时不依赖 NVIDIA/DXR、RTXPT 原生初始化成功或 FG 支持；对照基准的系统、显卡和驱动覆盖逐项实测。RT 接管测试使用满足 RT 要求的设备。 |

## Sodium 功能的双模式验收

1. 分开准备 Sodium 对照实例和只装 MCVulkanRT 的实例。核对 Fabric 已加载模组，固定世界、相机路线、视距、分辨率、画质、资源包、JVM 和驱动。
2. **RT 关闭、FG 关闭**：与 Sodium 对照画面正确性、区块更新、功能、模组和资源包兼容性。固定场景重复采样，比较渲染帧时间、长帧、区块构建和上传、内存及显存；不以单次平均 FPS 代替验收。
3. **RT 接管成功、FG 关闭**：确认 RT 真实输出，并验证同一功能清单、画面正确性、兼容性和渲染路径计数。用同一 RT 配置比较优化启停或改动前后的结果，证明优化仍在工作；不能用 Sodium 非 RT 的整帧时间代替 RT 对照。
4. **RT 热切换和 FG 回归**：场景内反复开关 RT，再在支持设备上验证 FG。区块选择、队列、网格上传、动画和资源重载不中断，RT 场景无漏面、漏光或残影。FG 生成帧不算入渲染性能成绩。
5. 每项保留游戏日志、可复现场景、画面对照和必要的性能证据。按仓库采样规则先做短录制；缺数据、回退或仅验证一种模式的项目不算通过。

## Fabric Renderer API 验收范围

当前项目依赖的 Fabric API 随包提供 Indigo 作为 Fabric Renderer API 的默认实现，MCVulkanRT 尚未注册自己的 `Renderer` 实现。单装验收因此要确认无 Sodium 时 `Renderer` 服务仍由 Fabric API 正常提供，并分别验证自定义方块与物品模型的 Indigo 网格能通过 MCVulkanRT 捕获流程；液体、镂空/透明材质及模组自定义顶点也要检查 RT 几何、贴图和光照结果。若后续改由 MCVulkanRT 实现 Renderer，必须完整满足公开 API 契约后再声明接管，不能只为满足注册检查而返回一个不参与实际网格生成的适配器。

## 区块构建回归

普通绘制和 RT 场景共享区块编译结果。后台调度按可用缓冲和 `chunkBuildThreads` 控制并发。`chunkUpdateLatency` 提供原版、立即、下一帧和完全后台四档。旧 `deferChunkUpdates` 值 `0` 和 `1` 分别对应原版和完全后台，旧命令的 `off`、`on` 和 `reset` 仍可使用。区块高负载与同条件性能对照待验收。

给 `prepareAcceptanceClient` 增加 `-PchunkBuildSmoke -Pdisabled=true -PframeGeneration=false`，使用隔离游戏目录和 RTXPT 原生 JVM 启动器。按 [验收套件](acceptance-suites.md) 中的准备条件配置 JVM 启动器及运行库，再执行下列命令，`$hostPath` 指向原生启动器的绝对路径。

```powershell
$run = Join-Path $PWD ('build/acceptance/chunk-build-' + (Get-Date -Format yyyyMMdd-HHmmss-fff))
.\gradlew.bat --no-daemon prepareAcceptanceClient `
  -PchunkBuildSmoke -Pdisabled=true -PframeGeneration=false `
  "-PacceptanceJvmHost=$hostPath" "-PacceptanceRunDirectory=$run/game" `
  "-PacceptanceLaunchDescriptor=$run/launch.json"
.\tools\Invoke-PreparedRtxptClient.ps1 -Descriptor "$run/launch.json" -LogPath "$run/client.log"
```

测试在同一世界关闭、开启并再次关闭 RT，核对每次更换方块后的 GPU 网格。立即档在游戏处理改动的当帧使用新网格，下一帧档在后续一帧使用新网格。测试也覆盖移除一个区块段的最后一个方块，并在 RT 接管时核对网格进入完整场景和光照帧继续交付。通过时日志输出 `CHUNK_BUILD_SMOKE_PASS`。

## 实体遮挡回归

`/mcvulkanrt entityOcclusion on` 使用区块遮挡图跳过完全遮挡的实体绘制。可以在世界内热切换。将上面的 `-PchunkBuildSmoke` 换成 `-PentityOcclusionSmoke`，用同样的隔离实例验证墙后的烈焰人：关闭和开启 RT 时均检查剔除开关，RT 接管时检查光照帧交付与实体光源，拆墙后检查实体恢复绘制。通过时日志输出 `ENTITY_OCCLUSION_SMOKE_PASS`。仍需用高实体密度场景比较开关前后的帧时间。

## 实体透明排序回归

`/mcvulkanrt entityTranslucentSorting on` 使世界透视中的透明实体批次按四边形最近点排序，默认保留中心点排序。将上面的 `-PchunkBuildSmoke` 换成 `-PentityTranslucentSortingSmoke`。测试通过 Fabric 世界渲染事件提交两个中心点和最近点顺序相反的四边形，核对 GPU 上传前的索引。在 RT 关闭、接管成功和再次关闭时均切换排序开关，并确认接管期间仍交付光照帧。通过时日志输出 `ENTITY_TRANSLUCENT_SORTING_SMOKE_PASS`。

## 地形透明排序回归

`/mcvulkanrt terrainTranslucentSorting on` 启用区块内的透明面排序。用分隔平面确定能分开的面的前后顺序，无法分开的面按最近点排序。区块初次编译时生成索引。相机跨方块、跨分隔平面或设置变化时，可见区块的重排任务更新原有索引。资源包光学回退也会在提交透明层时按当前相机位置计算索引。

区块编译可以沿一个分隔平面切分相交的透明面。四个顶点的光照贴图值相同才会切分，保留原三角形的纹理坐标插值。栅格缓冲同时保存原面和片段，退出增强排序时恢复原面的索引。RT 场景读取原始几何。

将 `-PchunkBuildSmoke` 换成 `-PterrainTranslucentSortingSmoke`。在彩色玻璃和两片相交透明面前后移动相机，分别验证 RT 关闭和接管成功时的索引更新、原地开关和同一网格复用。回归读取实际 GPU 缓冲区，并检查切分只影响栅格网格。通过时输出 `TERRAIN_TRANSLUCENT_SORTING_SMOKE_PASS`。复杂多面相交、跨区块绘制和水与第三方模型的画面对照仍待验收。

## 地形雾裁剪回归

`/mcvulkanrt fogOcclusion on` 在纯雾色背景下跳过完全被不透明雾覆盖的不透明和镂空地形批次。场景有可见天空或需要液体合成的地形深度时保留这些绘制。将上面的 `-PchunkBuildSmoke` 换成 `-PterrainFogOcclusionSmoke`。测试在失明场景切换开关，检查近处地形仍有深度、远处栅格绘制减少、裁剪像素保留雾色，以及 RT 场景继续交付光照帧。通过时日志输出 `TERRAIN_FOG_OCCLUSION_SMOKE_PASS`。

## 区块背面剔除回归

`/mcvulkanrt blockFaceCulling on` 按相机位置从不透明和镂空网格的栅格提交中裁去确定背向相机的轴对齐连续面段。每个原始绘制最多拆成两个，保留面顺序和完整的 RT 场景网格。将上面的 `-PchunkBuildSmoke` 换成 `-PblockFaceCullingSmoke`，在固定机位检查两个 RT 模式下的提交索引数、可见深度和光照帧交付。通过时日志输出 `BLOCK_FACE_CULLING_SMOKE_PASS`。分散背面的剔除覆盖率和实际帧时间仍需与 Sodium 对照。

## 方块图集按需动画回归

将上面的 `-PchunkBuildSmoke` 换成 `-PvisibleTextureAnimationsSmoke`。测试在 RT 关闭和 RT 接管成功时分别切换 `visibleTextureAnimations`，从 OpenGL 图集读回熔岩和火焰精灵。检查两张纹理在未使用时停止上传、动画时钟继续走，放入熔岩后上传的帧与当前时钟一致，关闭设置后火焰恢复上传。RT 接管场景还检查光照帧持续交付。通过时日志输出 `VISIBLE_TEXTURE_ANIMATIONS_SMOKE_PASS`。

两种模式都在优化开启且熔岩可见时重载当前资源包。测试确认图集发布了新的精灵查找器和动画状态，再重复未使用纹理与可见熔岩的读回检查。RT 模式还会等待光照恢复交付。

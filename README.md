# MCVulkanRT 1.0.1

Minecraft 26.2 客户端 Fabric Mod，通过 RTRendererAPI 5.0.0 给原版地形增加彩色硬件光追直接光与遮挡。

## 1.0.0 正式版范围

保留本轮验收的非介质光追改动：原版发光来源采集、地形/玩家/实体投影、屏外遮挡候选与原生编译调度、动画纹理及法线一致性、原生 lightmap 响应，以及减少重复资产上传的缓存和交付优化。原版继续负责纹理、几何绘制、相机、输入和玩法；本模组增加光追直接光与遮挡，不加入介质、反射、折射、GI 或路径追踪。光源颜色从原生资源和渲染状态提取，其中颜色与强度转换仍有近似，不能称为物理完整光输运。

正式安装不接管玩家输入，不修改游戏模式、移动速度、FOV、帧率/VSync、世界时间/天气、物品或存档规则。1.0.1 按用户要求在客户端启动时将视距设为固定默认值 **12**，进入后仍可通过原版视频设置调整，不逐帧锁定；模拟距离保持玩家设置。保留可控的光追状态 HUD，默认显示；按 **H** 显隐，可在游戏的按键设置里重绑定。可用 `-Dmcvulkanrt.hideHud=true` 默认隐藏，之后仍可通过按键开启。阶段计时和详细日志默认关闭。自动飞行、摇头、受控世界、窗口几何/鼠标回调修复和深度人工诊断只属于独立的 gametest，均不打入正式 JAR。

1.0.1 将默认阴影分辨率设为窗口宽高各三分之一，向上取整；原版颜色、深度与输出仍保持原生尺寸。成品：`build/libs/mcvulkanrt-1.0.1.jar`。依赖的 renderer-api、renderer-core、renderer-nvidia 全部保持 **5.0.0**，不修改独立 API 仓库或其产物。1.0.0 发布核对保留在 [docs/release-1.0.0.md](docs/release-1.0.0.md)。


下文的 0.4.0、第三版与第二版段落是历史记录；其功能边界及性能数字不代表 1.0.0 的重新测量。

## 第四版：彩色直接光（等待人眼验收）

0.4.0 将方块状态/模型发光、双手与装备、掉落物、展示实体、原版 renderer 固有发光、发光眼睛/动态发光图层、已接纳的发光粒子、彩色信标和特殊光束、太阳与月光统一送入真实硬件遮挡查询。受光及遮挡几何仍是 SOLID/CUTOUT 地形；实体、粒子和透明流体的**几何**仍由原版绘制，并未因此进入 RT 几何场景。

最小入口是内部固有发光探针：仅在受控查询作用域内屏蔽基类环境亮度，保留 renderer/particle 的实际固有发光 override；退出作用域恢复。正常游戏的亮度查询不变，普通受照实体和 Glowing 轮廓不被当作光源。发光图层另读其原始纹理及 alpha；不需要修改 RTAPI 或维护全类型的强度白名单。

原版发光字段没有精确发射 RGB。色度来自资源图像的高亮像素近似；sprite 直接借用 MC 已解码的 CPU 原图，不读回 GPU atlas，也不假设 atlas 名字就是资源路径。粒子再乘自身 tint/alpha，信标直接采用真实光柱分段颜色。实体眼睛的亮度、长光束的空间采样、月相强度及原版画面上的光照增益均属于风格化近似，不是辐射度测量或物理完整光输运。自定义 shader-only 发光需要通过 `lighting.LightSources.register` 注册来源；不能承诺自动解析任意第三方 shader。

逐帧 binding 33 为稀疏 RGB 方块表，34 为地形可见性，35 为亚方块位置/RGB/半径动态光源和月光。没有最近 N 灯截断。动态光没有原版 lightmap 贡献时也能照亮地形，遮挡由硬件射线求解。RGBA8 采用分段 RGB 增益编码（128 精确表示1），在 GPU 上复制并逐原生像素采样原版颜色再合成，保留原版纹理、AO、原生分辨率和天空；阴影重建仍独立于原生颜色分辨率。颜色快照随窗口尺寸重建、退出关闭；2560×1600 RGBA8 约15.6 MiB，不涉及 CPU 全帧回读。

**本版不实现材质反光性、镜面反射、粗糙度、反射射线、折射、多次反弹或 PT。** 第三版已验收的性能证据原样保存在 `validation/v3-0.3.1/`，第四版只做功能与必要回归，不开展额外性能优化，也不把第三版成绩冒充第四版测量。

人眼验收存档由开发测试生成，普通客户端打开后不含 GameTest、自动相机或自动退出逻辑：

```text
gradlew.bat runClientGameTest -PbuildLightGallery
gradlew.bat runClient -PmanualPlay -PquickPlayWorld=RT-V4-Light-Gallery
```

生成器导出到 `run/saves/RT-V4-Light-Gallery`（若已存在则创建带时间后缀的新目录，见 `build/v4-gallery-path.txt`），不改玩家原有存档。初始共245场景：109种注册发光方块的各个非零亮度、28种实际发光的 simple particle 实现，以及动态/特殊来源。**场景存在不等于该场景已通过人眼验收。** 普通交互保持鼠标/WASD/E/Esc；正面左按钮上一项，中按钮下一项，右按钮熄灭/恢复来源。也可在聊天输入：

```text
/function mcv4:next
/function mcv4:prev
/function mcv4:toggle
/function mcv4:home
/function mcv4:blocks
/function mcv4:particles
/function mcv4:entities
/function mcv4:beacons
/function mcv4:sun
/function mcv4:moon
/function mcv4:moving
```

`build/v4-gallery-scenes.txt` 为完整顺序。场景编号从1显示，直接跳转 `/function mcv4:scene/N` 的 N 从0开始。部分实体/光源有原生激活条件；状态不发光时应保持熄灭，不用测试代码伪造。正式 JAR 不包含场景生成器和数据包。

验收存档禁用方块/实体/生物的自然掉落，切换场景和熄灭来源时先清旧来源，重置方块后再清房间内无标签的掉落物，避免拆除支撑生成额外光源。专用掉落物场景显式召唤带 `mcv4` 标签的物品，仍可正常发光与移动；加载清理不会误删该来源。此策略仅属于验收数据包，不改变普通游戏的掉落或光源采集。正在运行的验收窗口输入 `/reload` 后加载数据包修补，无需重启。

功能验证：`gradlew.bat runClientGameTest -Pv4LightTest`。普通测试和真实 GPU 测试分别通过12项、3项，隔离暗室验证了掉落物彩色增亮与移除、双手/装备、燃烧/固有发光实体、动态发光层、粒子、展示实体、信标和满月输入；证据见 `VALIDATION.md`。本轮不将自动测试替代用户的人眼验收。

## 第三版：已验收的历史基线

2026-10-26，第三版功能、地下火把遮挡逻辑和当前性能已由用户验收，性能优化停止。最终移动采样为 286.35 FPS、P99 12.675 ms、P99.9 18.976 ms、最长 30.523 ms；配置、原始数据和限制见 [VALIDATION.md](VALIDATION.md)。这份数据作为后续版本的固定基线保留，不因开始新版本而覆盖。

第三版保留第二版的硬件遮挡算法、原版纹理和交互，直接使用 Minecraft 普通客户端输入：鼠标视角、WASD、跳跃/飞行、物品栏、菜单、游戏模式、FOV、视距和其他设置由 MC 处理。阴影采样独立于原版画面，见下方说明。正式安装包没有 GameTest、自动巡航、固定相机或输入拦截。开发入口默认 OpenGL；不会强制改变玩家的游戏模式、存档或画质设置。

规则 QUADS 的 CPU 源网格不再保存可推导的索引数组，按需生成相同三角形拓扑；每四个顶点从 136 字节源数组降至 112 字节，节省约 17.6%。这仅指该源快照，不是整个进程内存。同位置同层重编译保留 RT 对象身份；可见性和淡入通过公开 shaderData binding 34 的逐帧表传递，避免仅改变显示状态也更新场景实例。离屏驻留地形仍参与遮挡，表槽位随网格回收复用。HUD 显示实际显示 GPU，避免只核对 RT GPU。

普通游玩入口：

```text
gradlew.bat runClient -PmanualPlay
gradlew.bat runClient -PmanualPlay -PquickPlayWorld=RT-V3-Interactive
```

第二条需要开发运行目录已有对应存档。`manualPlay` 只增加每五秒的只读诊断日志，没有自动按键或转向；退出和保存由玩家控制。开发窗口默认 2560×1600，可以通过 `-PclientWidth=1920 -PclientHeight=1080` 调整。自动巡航属于独立 GameTest 任务，不要用它验收自由操作。

## 渲染方式与独立阴影采样

Minecraft 继续绘制原版地形颜色、纹理、AO/lightmap、天空、日月、雾、实体和 HUD。RTAPI 管理地形 mesh、BLAS/TLAS、Vulkan ray tracing、帧同步和结果回传。第三版通过公开 SceneShaderProgram 提交四个配套的 raygen、miss、closest-hit 和 any-hit：主射线定位与原版面剔除一致的地形表面，太阳与方块光源射线计算几何遮挡，输出阴影 mask。命中 payload 只传实例/三角形编号、重心坐标和距离（五个32位量），利用本适配器地形实例只有平移的条件，在 raygen 重建表面；主射线使用硬件 HitKind 判断背面，不透明候选面不重复读取三角形顶点。透明裁切仍使用真实 sprite alpha 与采样足迹。MC 自己的 GPU render pass 将 mask 乘到原版颜色上，原版深度为零的天空不参与合成；遮挡射线保持双面。

与首版替换整帧 RT 颜色相比，这条路径保留原版画面，只增加追踪得到的地形光源遮挡。阴影强度用太阳亮度、sky/block lightmap、区块淡入和雾权重混合，属于保留原版风格的光照近似；几何遮挡本身由硬件光追计算。

原版颜色、纹理、深度和输出始终使用原生尺寸；1.0.1 默认阴影遮罩宽高各采样三分之一，例如原生2560×1494对应854×498、约九分之一射线和遮罩像素。合成时用原版深度对附近四个阴影样本加权，减少跨物体边缘混合；从未缩放原版颜色。它会减少细小阴影的细节，不等价于逐像素阴影，也不是时域复用或插帧。`-Dmcvulkanrt.shadowScale=1` 可恢复原生逐像素阴影，范围1–5；开发任务可用 `-PshadowScale=1`。HUD明确同时显示原生画面与阴影尺寸。尺寸用向上取整覆盖奇数宽高的窗口边界。

编译区块时复制 CPU mesh；绘制时取 MC 实际选择的 SOLID/CUTOUT 区块层、最终投影与相机。mesh/BLAS 保留，实例按帧更新。离屏 cache 默认额外预算 16 MiB、最多保留 3 秒，减少转镜头时重复上传。这个预算是估算值，不是整个 RT 场景的内存上限；可见场景仍必须完整驻留。

透明材质只读取实际使用的原版 sprite 小块，静态纹理只读一次，动画透明度按秒检查，避免整张 4096² atlas 回读；每个 mesh 缓存去重后的 sprite 集合，避免逐帧重复扫描每个 quad。

Windows OpenGL 主路径通过公开 VulkanFrameInterop 导入 Win32 external memory，严格匹配 GL/Vulkan device UUID，关闭 API 的 CPU 帧回读。GL semaphore 完成布局交接，在 GPU 上复制到 MC 自有 mask，再异步用 GL fence 确认完成、归还 producer lease。每个 lease 都物化内存句柄以执行 provider 的 external ownership release；缩放先退休旧尺寸 lease/import，退出先关闭 consumer 再关闭 renderer。CPU 只观察完成和管理资源，不传输全屏像素。frame ring 为两个 slot，mask 上下翻转在合成 shader 中完成。

不具备互操作能力时使用公开 renderer.readFrame 作为 CPU 降级路径，在作用域回调内复制到 MC staging，不保留借用指针或构造全屏 byte[]。它仍有 CPU 像素传输成本。

尺寸、完整相机/投影、场景修订、环境、雾和光源数据完全相同时复用上一张相同采样设置的 mask；任何输入改变均重新追踪。原版颜色、深度和交互每帧照常更新，不降低原版输出尺寸。基准分别报告 traced/reused，静止缓存成绩不能代表持续移动性能。

帧交付校验 sequence、scene revision 和尺寸，GPU 导入额外核对格式、布局、分配与 completion 合约，避免旧图覆盖新深度。退出世界关闭资源；缺少完整输入、颜色附件尺寸不符或 RT 失败时保留原版画面。自定义 shader、应用数据与交付使用 API 5.0.0 的公开接口；当前项目另有针对 API5 的内部 Mixin/包内桥接，用于资产表复用与驻留，不能视为兼容任意 API 版本。桥接不改动嵌套的 API JAR。CPU 回读还验证 RGBA8_UNORM、TOP_LEFT 和 row stride。

## 方块光源

直接读取方块状态的原版发光强度（0–15），不维护火把白名单。区块加载分时扫描 palette 与发光状态；实际 setBlockState 变更捕获开关、放置和移除；卸载/断开清理索引。初次扫描每 tick 预算约 2 ms（单个 section 扫描可能跨越该软预算）。GPU 使用稀疏 section 哈希，仅查询原版发光范围内的邻区，不按最近 N 个截断来源。

不可变 ResourceData 通过 shaderData 提交至公开 binding 33，光源与上传范围未变则复用同一实例，不借 emissiveTexture/像素通道，不因光源数据变化提交地形事务。完整世界索引保留全部已捕获来源；上传只选择当前受光地形实际顶点包围盒覆盖的 section，并向各轴外扩一个 section，保守覆盖 shader 的邻区查询。越出原生16格 section 的自定义模型也参与边界计算，不用相机距离或灯数截断。打包用 fastutil primitive cursor，驻留表使用原生整数键，减少移动时的临时对象；这些改动不能单独保证没有慢帧。

追踪每个候选发光方块的直接可见性，并对原版 block light 贡献应用遮挡，保留原版光色、环境与亮度风格。这不是重新计算完整辐射能量，也没有间接反弹。发光实体、粒子、手持动态光和透明液体遮挡几何尚未接入；太阳以外的天空光仍沿用原版。

隔离验证（测试世界，不修改玩家存档）：

```text
gradlew.bat runClientGameTest -PlocalLightTest
```

## 构建与安装

Java 25、Fabric Loader 0.20.1、Fabric API 0.161.0+26.2。Gradle 使用单 worker、1 GiB 堆；开发客户端上限 3 GiB。推荐 MC 使用 OpenGL 显示后端，RTAPI 独立使用 Vulkan 硬件光追；开发任务默认使用这个组合。安装模组后保留 MC 的 OpenGL 设置即可，模组不强制更改用户图形选项。

```text
gradlew.bat build
gradlew.bat nativeSmoke
gradlew.bat runClientGameTest -PlifecycleStress -PresourceReload
gradlew.bat runClientGameTest -PterrainBenchmark -PvalidateResize
gradlew.bat runClientGameTest -PvisibleMotionDemo -PbenchmarkWidth=2560 -PbenchmarkHeight=1600
gradlew.bat runClientGameTest -PperformanceProbe -PbenchmarkWidth=2560 -PbenchmarkHeight=1600 -PjfrProfile=profile
gradlew.bat runClientGameTest -PmotionProbe -PbenchmarkWidth=2560 -PbenchmarkHeight=1600 -PjfrProfile=motion
gradlew.bat runClient -PmanualPlay -PlowLatencyGc
gradlew.bat runClient -PmanualPlay
```

将 `build/libs/mcvulkanrt-1.0.1.jar` 放入 Minecraft 26.2 的 mods 目录，同时安装 Fabric API。需要支持 Vulkan RT 的 GPU 与驱动；验证环境为 Windows x64、RTX 5080 Laptop GPU。API 的 renderer-api、renderer-core、renderer-nvidia 三个 5.0.0 模块嵌套打包；LWJGL、JOML 和 fastutil 复用 Minecraft 自带版本。

需要测试 MC Vulkan 显示时可以加 `-PmcBackend=VULKAN`。本机该后端在 RT 从未开启的对照中仍出现窗口切换后的 `VK_ERROR_DEVICE_LOST`；0.3.1 推荐 OpenGL 显示以避开这条已知失败路径，硬件 RT 本身不受这个选择影响。

混合显卡电脑需要同时核对 MC 显示 GPU 与 API RT GPU。Windows 图形设置应把实际启动 Minecraft 的 Java 可执行文件设为高性能；只选择 Vulkan RT 独显不足以保证 OpenGL 也在独显上。本机已为当前 Java 配置应用级独显优先，并由 MC 日志确认显示端切换至 RTX 5080。此配置不写死在模组中。

可选 JVM 参数：

- `-Dmcvulkanrt.disabled=true`：禁用 RT。
- `-Dmcvulkanrt.timeoutMs=2000`：每帧提交和回传的总等待上限，范围 50–30000 ms。
- `-Dmcvulkanrt.offscreenCacheMiB=16`：额外离屏 mesh cache 的估算预算，范围 0–128 MiB。
- `-Dmcvulkanrt.cpuDelivery=true`：诊断时强制使用 CPU 帧交付。
- `-Dmcvulkanrt.disableMaskReuse=true`：诊断时每帧重新追踪，不复用静止 mask。
- `-Dmcvulkanrt.shadowScale=3`：仅阴影宽高的采样除数，默认3，范围1–5；1为原生阴影采样。
- `-Dmcvulkanrt.spinWaitMicros=1500`：GPU等待和场景提交各自的短自旋预算，范围0–5000微秒，0关闭。预算耗尽即恢复退避休眠；不创建额外线程，但会增加渲染线程的CPU占用。

左上角 HUD 显示接管状态、MC 实测 FPS、RT 接入段耗时、阴影与原生尺寸、最近 240 帧的 P95/峰值/超过 50 ms 的数量，以及已加载区块数和渲染队列状态。文字和统计格式化每 250ms 刷新。RT 毫秒包括场景更新、交付等待、复制与合成提交，不能当作纯 GPU 时间。JFR 的 mcvulkanrt.GpuTiming 定期记录 API 公开的累计 GPU timestamp，供区分 GPU 追踪与 CPU 交付成本。模组不额外限制 FPS，遵循游戏帧率/VSync 设置。

慢帧验收使用移动对照的 P99/P99.9、最慢帧、>16.7/25/33.3/50ms 次数和最长连续慢帧数。测试专用 `mcvulkanrt.SlowFrame` JFR 事件只记录超过8ms的真实帧间隔，直接与阶段事件、GC及执行栈对齐，不从帧时间中扣除加载或GC。15秒、约16格/秒的路线不等于长期高速飞行或冷区块生成验收。

开发任务可用 `-PlowLatencyGc` 选用 Java 25 ZGC；普通安装需在启动器自行使用 `-XX:+UseZGC`，模组本身不能切换正在运行的 JVM 收集器。它保留客户端3GiB堆上限，可减少GC暂停，但会改变CPU与内存行为，并不能消除同步场景更新的慢帧。当前默认收集器保持不变。

## 第三版范围与延续的几何限制

0.3.1 是混合渲染的地形太阳与方块光源阴影版本。实体、粒子、水、透明体继续由 MC 绘制，尚未进入 RT 阴影场景；没有 GI、光追反射、折射、多次反弹或路径追踪。补齐对象只是增加场景覆盖，PT 还需要光能路径积分、材质/光源采样等逻辑。

光追几何来自当前可见区块和短时离屏 cache；从未进入视野或已回收的遮挡物无法产生正确离屏阴影。`complete=true` 表示 MC 本次选中的地形网格均被完整捕获，不代表整个世界已进入 RT 场景。动态加载验收同时核对视距范围内的区块到达与 MC 渲染队列收敛。

GPU 主路径消除了全屏 CPU 像素往返，但仍有逐帧相机对齐等待、external ownership 交接与 GPU 图像复制，不是无成本的共享采样。测试基准在采样期间暂停 Fabric GameTest 的确定性线程握手，结束后恢复，避免把测试框架的 Phaser 等待误报为普通游戏卡顿；这段控制仅存在于测试模组。持续移动性能仍需独立验收，不声称已达到相对原版两倍以内、API 理论上限或所有情况下无长帧。测试结论、截图、性能数据和已知兼容性问题见 [VALIDATION.md](VALIDATION.md)。

# MCVulkanRT 0.3.0

Minecraft 26.2 客户端 Fabric Mod，通过 RTRendererAPI 4.2.2 给原版不透明地形增加硬件光追太阳阴影。

## 第三版：普通游戏交互与内存优化

第三版保留第二版的阴影算法和画面质量，直接使用 Minecraft 普通客户端输入：鼠标视角、WASD、跳跃/飞行、物品栏、菜单、游戏模式、FOV、视距和其他设置由 MC 处理。正式安装包没有 GameTest、自动巡航、固定相机或输入拦截。开发入口默认 OpenGL；不会强制改变玩家的游戏模式、存档或画质设置。

规则 QUADS 的 CPU 源网格不再保存可推导的索引数组，按需生成相同三角形拓扑；每四个顶点从 136 字节源数组降至 112 字节，节省约 17.6%。这仅指该源快照，不是整个进程内存。驻留区块复用不可变 transform/PrimitiveInstance，只有可见性 mask 或区块淡入值改变时才更新。HUD 显示实际显示 GPU，避免只核对 RT GPU。

普通游玩入口：

```text
gradlew.bat runClient -PmanualPlay
gradlew.bat runClient -PmanualPlay -PquickPlayWorld=RT-V3-Interactive
```

第二条需要开发运行目录已有对应存档。`manualPlay` 只增加每五秒的只读诊断日志，没有自动按键或转向；退出和保存由玩家控制。开发窗口默认 2560×1600，可以通过 `-PclientWidth=1920 -PclientHeight=1080` 调整。自动巡航属于独立 GameTest 任务，不要用它验收自由操作。

## 渲染方式（保留第二版画质）

Minecraft 继续绘制原版地形颜色、纹理、AO/lightmap、天空、日月、雾、实体和 HUD。RTAPI 管理地形 mesh、BLAS/TLAS、Vulkan ray tracing、帧同步和结果回传。第二版通过一个 Fabric Mixin 拦截 RTAPI 的 shader loader，替换两个 GPUScene shader：主射线定位当前地形表面，太阳射线计算几何遮挡，输出阴影 mask。MC 自己的 GPU render pass 将 mask 乘到原版颜色上，原版深度为零的天空不参与合成。

与首版替换整帧 RT 颜色相比，这条路径保留原版画面，只增加追踪得到的地形太阳遮挡。阴影强度用太阳亮度、sky/block lightmap、区块淡入和雾权重混合，属于保留原版风格的光照近似；几何遮挡本身由硬件光追计算。

编译区块时复制 CPU mesh；绘制时取 MC 实际选择的 SOLID/CUTOUT 区块层、最终投影与相机。mesh/BLAS 保留，实例按帧更新。离屏 cache 默认额外预算 16 MiB、最多保留 3 秒，减少转镜头时重复上传。这个预算是估算值，不是整个 RT 场景的内存上限；可见场景仍必须完整驻留。

透明材质只读取实际使用的原版 sprite 小块，静态纹理只读一次，动画透明度按秒检查，避免整张 4096² atlas 回读。帧交付使用 ScopedFrameReadback：在 GPU fence 完成后、host/session/slot/buffer 锁保护下直接映射回读缓冲，同步复制到 MC staging 后才回收帧槽，不再构造两份全屏 byte[] 快照。上下翻转在合成 shader 中完成。

帧交付校验 sequence、scene revision 和尺寸，避免旧图覆盖新深度。退出世界关闭资源；缺少完整输入、颜色附件尺寸不符或 RT 失败时保留原版画面。两个 shader ABI 文件和五个涉及私有生命周期的 API 类通过 SHA-256 固定到 API 4.2.2，版本不符时拒绝继续接管；公开 CpuFrame 不可变契约不受影响。

## 构建与安装

Java 25、Fabric Loader 0.20.1、Fabric API 0.161.0+26.2。Gradle 使用单 worker、1 GiB 堆；开发客户端上限 3 GiB。推荐 MC 使用 OpenGL 显示后端，RTAPI 独立使用 Vulkan 硬件光追；开发任务默认使用这个组合。安装模组后保留 MC 的 OpenGL 设置即可，模组不强制更改用户图形选项。

```text
gradlew.bat build
gradlew.bat nativeSmoke
gradlew.bat runClientGameTest -PlifecycleStress -PresourceReload
gradlew.bat runClientGameTest -PterrainBenchmark -PvalidateResize
gradlew.bat runClientGameTest -PvisibleMotionDemo -PbenchmarkWidth=2560 -PbenchmarkHeight=1600
gradlew.bat runClientGameTest -PperformanceProbe -PbenchmarkWidth=2560 -PbenchmarkHeight=1600 -PjfrProfile=profile
gradlew.bat runClient -PmanualPlay
```

将 `build/libs/mcvulkanrt-0.3.0.jar` 放入 Minecraft 26.2 的 mods 目录，同时安装 Fabric API。需要支持 Vulkan RT 的 GPU 与驱动；验证环境为 Windows x64、RTX 5080 Laptop GPU。API 的 renderer-api、renderer-core、renderer-nvidia 三个 4.2.2 模块嵌套打包；LWJGL、JOML 和 fastutil 复用 Minecraft 自带版本。

需要测试 MC Vulkan 显示时可以加 `-PmcBackend=VULKAN`。本机该后端在 RT 从未开启的对照中仍出现窗口切换后的 `VK_ERROR_DEVICE_LOST`；0.3.0 推荐 OpenGL 显示以避开这条已知失败路径，硬件 RT 本身不受这个选择影响。

混合显卡电脑需要同时核对 MC 显示 GPU 与 API RT GPU。Windows 图形设置应把实际启动 Minecraft 的 Java 可执行文件设为高性能；只选择 Vulkan RT 独显不足以保证 OpenGL 也在独显上。本机已为当前 Java 配置应用级独显优先，并由 MC 日志确认显示端切换至 RTX 5080。此配置不写死在模组中。

可选 JVM 参数：

- `-Dmcvulkanrt.disabled=true`：禁用 RT。
- `-Dmcvulkanrt.timeoutMs=2000`：每帧提交和回传的总等待上限，范围 50–30000 ms。
- `-Dmcvulkanrt.offscreenCacheMiB=16`：额外离屏 mesh cache 的估算预算，范围 0–128 MiB。

左上角 HUD 显示接管状态、MC 实测 FPS、RT 接入段耗时、最近 240 帧的 P95/峰值/超过 50 ms 的数量，以及已加载区块数和渲染队列状态。网格数指区块层网格，一个区块可含多个网格；RT 毫秒包括场景更新、交付等待、CPU 上传与合成提交，不能当作纯 GPU 时间。模组不额外限制 FPS，遵循游戏帧率/VSync 设置。

## 当前范围

0.3.0 是混合渲染的地形太阳阴影版本。实体、粒子、水、透明体继续由 MC 绘制，尚未进入 RT 阴影场景；没有 GI、光追反射、折射、多次反弹或路径追踪。补齐对象只是增加场景覆盖，PT 还需要光能路径积分、材质/光源采样等逻辑。

光追几何来自当前可见区块和短时离屏 cache；从未进入视野或已回收的遮挡物无法产生正确离屏阴影。`complete=true` 表示 MC 本次选中的地形网格均被完整捕获，不代表整个世界已进入 RT 场景。动态加载验收同时核对视距范围内的区块到达与 MC 渲染队列收敛。

CPU 往返与逐帧同步保证相机对齐，也有带宽和帧时间成本。借用回读缓冲去掉了全屏堆数组，并不等于 GPU 零拷贝。不声称达到 API 理论上限或所有情况下无长帧。测试结论、截图、性能数据和已知兼容性问题见 [VALIDATION.md](VALIDATION.md)。

> 当前分支 `codex/v8-render-performance` 为 1.0.0 成品收尾版本，基于完整 V8 代码 `1c3bb033`。介质功能尚未完成，默认关闭 RT 介质采集、边界上传、折射、吸收、散射和雨天大气介质；保留全部介质源码以及照明、玩家、手部、诊断和四面板图像协议，原版水、玻璃和距离雾继续绘制。普通开发客户端可用 `-PenableMedia` 重新启用，其他启动器可设 `-Dmcvulkanrt.disableMedia=false`。API 固定为本地 6.0.4。见 [新介质记录](validation/v8-labelled-media.md)。

# MCVulkanRT 1.0.0

Minecraft 26.2 客户端 Fabric Mod，通过本地 RTRendererAPI 6.0.4 增加硬件光追直接光、遮挡与一跳漫反射间接光。普通画面、输入、菜单和动态区块选择仍由 Minecraft 负责。

V7 已完成人工功能验收，完整源码保存在提交 `b0c9634e`。删除前诊断状态保存在 `3d852069`，唯一一次旧介质删除检查点为 `593ce8cd`。新实现使用双侧介质 ID 的空间界面、增量分区网格和有界光学积分，继续保留普通照明链路。同场景原版两倍以内的帧耗时目标尚未完成。此前启动工作见 [启动检查点](validation/v8-startup.md)。

## 功能范围

- SOLID/CUTOUT 地形及世界实心实体、方块实体的最终姿态网格参与 RT 受光和遮挡。在原版 CPU 网格释放前按语义读取位置、UV、lightmap、法线和顶点色，不维护第二套模型或动画系统。
- 复用原版方块、箱子、招牌等图集、普通资源和动态皮肤。只复制使用到的 sprite；动画借用原版已验证的帧序列、帧时长及当前时钟，不回读 GPU 图集或独立计时。
- 方块状态/模型、双手与装备、掉落物/展示实体、renderer 固有发光、发光眼睛/动态层、已接纳的发光粒子、彩色信标/特殊光束、太阳/月光继续参与真实硬件遮挡；增加带电能量层和前后荧光招牌颜色。普通受照物和 Glowing 轮廓不自动变成光源。
- 一跳漫反射使用命中面的实际纹理、顶点色和法线，再查询反弹点光源及硬件可见性。默认两条确定性半球样本、六格查询距离、0.35风格标定强度，没有逐帧随机累积。它是有限采样的近似 GI，不是完整物理 PT。
- 方块及持续存在的动态光源强度/颜色变化采用100ms有限过渡，快速切换从当前值继续；位置不延迟，卸载和消失对象立即退场。粒子按原生自亮曲线、实际quad面积、alpha及出生/结束包络决定功率；自亮不再等同房间级点灯。图层alpha只调能量，动态RGB以浮点功率上传，避免低亮度取整台阶。完整捕获无候选灯时不误用旧 lightmap。
- 第三版性能证据保留在 [validation/v3-0.3.1](validation/v3-0.3.1)，当前性能工作尚未达到同场景原版两倍以内，不把旧数字当作当前测量。

新介质覆盖水、玻璃及染色/遮光玻璃、冰、岩浆、细雪和雨天大气的不同参数，采用 Snell 折射、介电质 Fresnel、全反射、RGB Beer 吸收及有界单次散射。流体四角高度和三角划分沿用原版规则，含水结构按实心占据裁剪。普通阴影和 GI 光路也查询介质透射；新 GPU 测试不等于完整人工画面验收。

原版继续绘制粒子、透明流体及混合层；额外光学输出覆盖有实际介质光路的像素。界面两侧明确标记介质 ID，不携带嵌套容器栈。每批最多 32 个分区，按距离捕获后由单个 CPU worker 构建并原子发布；后续变化不能阻止当前有限批发布。完全相同的接缝网格保留身份，避免重复上传。连续变化时的发布延迟仍需压力验收。

## 人工验收

导出的普通客户端没有 GameTest 握手、自动相机、自动退出或输入拦截；鼠标、WASD、E、Esc 保持原版行为。进入世界后指针默认释放一次，点击游戏窗口即恢复原版鼠标锁定；菜单、背包和暂停界面始终由 Minecraft 原生接管。

~~~text
gradlew.bat runClientGameTest -PbuildLightGallery
gradlew.bat runClient -PmanualPlay -PquickPlayWorld=RT-Acceptance
~~~

导出到 run-client/saves/RT-Acceptance；已存在时创建带时间后缀的目录，实际路径见 build/lighting-gallery-path.txt。本轮259项：109种注册发光方块的非零亮度状态、32种实际发光 simple particle，以及动态/特殊来源。完整列表见 build/lighting-gallery-scenes.txt。

最前六项依次为红蓝漫反射、移动实体、箱子开合与材质、彩色荧光招牌、重生锚充能循环、红石灯开关。观察颜色反弹、实体受光/遮挡、姿态同步、状态切换是否白闪/跳亮及关闭后有无残留。自动运行通过不代替人眼验收。

home进入第7项固定灵魂火把，随后为固定四格重生锚、固定暖火把、独立粒子。把原生纹理动画/微弱光照波动与整片接收面跳亮区分；充能循环另列，不能把它的有意状态变化当随机闪烁。铁傀儡使用中央空跑道，两端停留3秒、各10秒缓慢往返；没有穿过石柱或瞬移回起点。

面前左按钮上一项、中按钮下一项、右按钮切换来源；也可输入：

~~~text
/function mcrt:home
/function mcrt:next
/function mcrt:prev
/function mcrt:toggle
/function mcrt:blocks
/function mcrt:particles
/function mcrt:entities
/function mcrt:beacons
/function mcrt:sun
/function mcrt:moon
/function mcrt:moving
/function mcrt:steady_soul
/function mcrt:steady_anchor
/function mcrt:steady_torch
/function mcrt:particle_energy
/function mcrt:state_changes
/function mcrt:golem
/function mcrt:golem_pause
/function mcrt:golem_resume
~~~

直接跳转为 /function mcrt:scene/N，N从0开始。验收包禁用自然掉落，切换后清理意外掉落；专用带标签掉落物仍参与测试。这只影响验收存档。光源遵守原生激活条件；正式模组不包含生成器和数据包。

## 实现与边界

原生输出保持原生尺寸。RT采样默认宽高各除以2，通过实际 RT receiver 与原版深度配对重建直接光增益和间接光。四个面板传递直接光增益/大气透射、线性间接光/散射、receiver 深度和光学辐亮度；GI只在线性空间相加。光学 RGB 使用 `sqrt(linear/16)` 编码到 RGBA8，合成时还原，具有范围和量化限制。

使用公开 SceneShaderProgram、SceneTransaction、shaderData 和 VulkanFrameInterop，不修改API发布物，也不注入API内部实现。1.0.0移除了绑定旧API内部TLAS实例编码的Mixin，避免在Mixin/ASM初始化阶段触发JVM崩溃；主视线继续执行可见性/裁切判断。Windows OpenGL主路径匹配显示/RT GPU UUID，通过external memory/semaphore与GPU copy交付；CPU交付作为能力不足时降级。校验帧sequence、修订和尺寸；退出先退休consumer lease，再关闭renderer。输入不完整时保留原版帧，故障明确显示回退。

逐帧binding33为稀疏RGB方块表，34为地形可见性，35为动态源/月光，36为照明选项与介质参数表。没有最近N灯截断。范围覆盖接收几何及反弹邻区，完整世界索引不因上传范围而丢弃来源。介质界面使用独立 mask `0x20`，不声明 API volume boundary，不触发 CPU 容积包含扫描。

RT地形来自原版选中区块和有限离屏缓存；实体来自本帧实心绘制。未捕获或已回收的离屏物体无法正确遮挡，complete不代表整个世界进入RT。额外离屏mesh缓存估算默认64MiB/3秒，以降低转身时的反复转换上传；实体CPU副本默认32MiB预算，退出和资源重载清理自有数据。预算不是进程或GPU总内存上限。

没有按生物类型限制实心网格；实际已提交的玩家/生物/盔甲/实心层均走同一入口。第一人称补交原版省略的玩家身体作为遮挡，手臂/手持采用独立投影与可见性通道；第三人称沿用最终原生姿态。离屏实体使用受控距离的原生模型补交入口。这些路径已有有限客户端检查，仍需第一/第三人称人工画面验收，透明/混合层不能据此视为全量覆盖。

原版没有物理发射RGB和辐射功率；颜色由资源高亮推导，粒子乘原生tint/alpha，信标采用真实分段色。荧光招牌8级为显式视觉标定。AO、lightmap、雾和增益保留原版风格；第三方shader-only发光需通过 lighting.LightSources.register 接入，无法自动推断任意shader语义。

## 构建与运行

Java25、Fabric Loader0.20.1、Fabric API0.161.0+26.2。Gradle单worker/1GiB堆，开发客户端3GiB上限。安装 build/libs/mcvulkanrt-1.0.0.jar 和Fabric API。嵌套api/core/nvidia三个6.0.4模块，LWJGL/JOML/fastutil复用Minecraft版本。

6.0.4 从本地 Maven 仓库解析，不上传 Central。也可为 MC 命令追加 `-PrendererRepository=<仓库目录或file URI>`，消费 API 已发布到本地的独立仓库。本地仓库只接管 `top.ceroxe.rt`，机器路径不写入项目。`renderer_version` 统一控制编译、运行与嵌套模块版本；`verifyRendererRuntime` 记录三个模块的实际版本、路径及 SHA，进行版本对照时保留各自制品。

内嵌模块及 NVIDIA/Streamline 原生库的许可与归属见 [第三方组件与许可说明](THIRD_PARTY_NOTICES.md)，原始许可文本随发布 JAR 一并保留。

~~~text
gradlew.bat build
gradlew.bat nativeSmoke
gradlew.bat runClientGameTest -PsceneGeometryTest
gradlew.bat runClientGameTest -PlabelledMediumTest
gradlew.bat runClient -PmanualPlay
~~~

开发默认OpenGL显示、Vulkan硬件RT；不强制修改玩家图形设置。自动枚举RT设备并优先选择独显；Windows同时请求高性能OpenGL适配器。GPU交付仍要求OpenGL/Vulkan设备匹配，不匹配时保留CPU交付回退，不把核显伪装为独显。普通开发窗口默认2560×1600，可用 -PclientWidth/-PclientHeight 调整。遵循原版FPS/VSync设置；精确输入相同时可复用mask，任何几何、姿态、相机、颜色或灯光变化重新追踪。

默认HUD只显示FPS和RT接管状态。开发诊断可加 `-PdebugHud`（或 `-Dmcvulkanrt.debugHud=true`）恢复阴影尺寸、帧耗时、GPU、区块和慢帧等详细面板。

JVM属性：mcvulkanrt.disabled=true；mcvulkanrt.debugHud=true；mcvulkanrt.shadowScale=1..4（默认2）；mcvulkanrt.indirectSamples=0..8（默认2，0禁用GI）；mcvulkanrt.offscreenCacheMiB=0..128（默认64）；mcvulkanrt.featureMiB=8..256（默认32）；mcvulkanrt.timeoutMs=50..30000（默认2000）；mcvulkanrt.cpuDelivery=true。开发 -PlowLatencyGc 可选ZGC。

`LightingQuality.current/set/update` 提供线程安全的运行时质量快照，可供后续 UI 调节阴影精度、GI 样本/距离/强度、离屏实体距离及介质质量。默认 `BALANCED` 为阴影宽高各除2、GI 2样本/6格/0.35和32格实体距离；介质默认12个界面事件、1个光学样本、8个散射区间、512格最大距离，通过 `withMediumTransport(...)` 动态修改。世界与手部参数分别缓存，改值后下一帧接收新快照。

HUD显示接管状态、MC实际FPS、RT接入耗时、原生/采样尺寸、近期慢帧及区块队列。RT耗时包含同步和交付，不能当作纯GPU时间；暂停菜单或静止成绩不能代表移动性能。测试结论与失败留痕见 [VALIDATION.md](VALIDATION.md)。

## 性能与画质回归

`runClientGameTest -PmotionProbe -PbenchmarkWidth=2560 -PbenchmarkHeight=1600` 保留逐帧移动对照；`-PloadStress` 为长路线及实体/光源/粒子混合压力，未完成或失败时不算通过。`-PlightingArtifactCheck` 在三个自然地形视角隔离原版、完整照明、参考遍历、直接光和间接光，诊断GPU回读只存在于测试源码。

原版方块光已包含在lightmap里；其RT颜色/遮挡只校正已有贡献，额外的暗处增益仅用于新增动态发光，避免水边和阴暗角落因估算差异变成纯白。GI仍保留相同样本、距离和强度。

新生成图库使用`mcrt`命名空间；已保存的旧图库数据包及其原有命令不会被运行时代码改写。

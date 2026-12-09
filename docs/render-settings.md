# 游戏内渲染设置

在 Minecraft 的「选项 → 视频设置」打开「MCVulkanRT 设置」。列表可以滚动，切换选项或松开线程数滑块后会直接保存并生效。每项旁边的「重置」会清除该项的保存值。

进入世界后，在聊天栏输入 `/mcvulkanrt` 查看设置；输入 `/mcvulkanrt <设置名>` 查看单项。设置只在当前客户端生效，调整后会存到实例的 `config/mcvulkanrt-render.properties`，下次启动自动读取。用 `reset` 清除该项的保存值，恢复对应的 JVM 启动参数或内置默认值。命令显示的是请求值，实际效果还取决于表中列出的条件。

```text
/mcvulkanrt directionalSpecular off
/mcvulkanrt shadowScale 2
/mcvulkanrt directionalSpecular reset
```

## 无需重启

「云层与光感」默认开启。输入 `/mcvulkanrt cinematicAtmosphere off` 可立即恢复先前的天空、云和镜头表现，再输入 `on` 开启。它作用于 RT 接管后的主世界空气视角，水下、下界、末地、手持物和 HUD 不套这层效果；它不改变水或玻璃材质。关闭游戏的「云」会关闭云体与云影，但保留晴空和高光。

原版材质无需另装资源包。侧着看同一排铁、铜和氧化铜，裸金属的亮带会随视角移动，铜锈的反光更宽、更弱；羊毛、木头和石头不会套上这层金属高光。浮冰和蓝冰保留自身的纹理，透明冰仍走透射路径。默认电影显色会区分洞穴与露天夜景，避免月光下的雪坡被提亮成白天。

| 设置名 | 默认 | 游戏内效果 |
| --- | --- | --- |
| `rt` | `on` | 开关模组的 RT 照明、介质合成和实体投影。首次启用时等待渲染器预热。 |
| `localDiffuseFill` | `on` | 在空气中，灯光、熔岩和受光彩璃也能照亮周围的岩壁和木架。近处保留遮挡细节，较远处复用按区块更新的间接光；只使用已加载区域，最远 92 格。彩璃紧贴实心墙时，透过玻璃仍能看到墙本身的材质。此补光不替代光追透射，不用于水面。 |
| `rainSurfaceFilm` | `on` | 开启大气效果时，在露天的水平地面显示雨天湿斑和雨纹。作用范围随距离淡出。 |
| `oreGlow` | `on` | 「矿脉微光」让附近矿石的矿粒在暗处保留颜色，不照亮岩壁，不增加 RT 点光源。遵循「云层与光感」总开关，不改变水下画面。 |
| `cinematicAtmosphere` | `on` | 按太阳方向和天气绘制分层云、云影、空气光束和日落天空，并合成辉光和太阳光晕。启用后，青金石块、绿宝石块、红石块和紫水晶块也会发出弱彩光。已有区块的灯光索引会分批更新。 |
| `chunkBuildThreads` | `0`（自动） | 后台区块构建和透明重排最多同时使用多少个工作线程，范围 `0` 至 `64`。`0` 沿用游戏的缓冲池预算；实际并发还受可用缓冲和游戏线程池限制。调低时不取消已在运行的任务。 |
| `chunkUpdateLatency` | `vanilla` | `vanilla` 遵循 Minecraft 的区块更新优先级。`immediate` 在本帧绘制前完成附近或玩家触发的更新。`soon` 让后台构建与本帧绘制并行，下一帧绘制前交付。`deferred` 全部交给后台，不等待完成。普通渲染和 RT 接管使用同一批网格。 |
| `entityOcclusion` | `off` | 开启后，实体的绘制包围盒完全落在区块遮挡图不可达的区域时，跳过该实体的绘制。发光轮廓、拴绳及特殊渲染实体仍可绘制。RT 接管时，实体光源和阴影仍按各自的范围采集。 |
| `entityTranslucentSorting` | `off` | 开启后，世界里的透明实体四边形按到相机最近点的距离从远到近排序。关闭沿用 Minecraft 的中心点排序。RT 关闭和接管成功时均生效。 |
| `terrainTranslucentSorting` | `off` | 开启后，按分隔平面排列区块内的透明面，在可切分的相交处按片段排序。无法分开的面按最近点排序。关闭恢复原始面和中心点排序。普通地形和 RT 接管时的透明栅格层均生效。可在世界内切换，已经可见的区块随后台索引更新生效。 |
| `fogOcclusion` | `off` | 背景为纯雾色时，跳过完全被不透明雾覆盖的不透明和镂空地形批次，例如失明时。保留可见天空前的地形轮廓和液体合成依赖的地形深度。RT 继续使用完整场景。 |
| `blockFaceCulling` | `off` | 在提交不透明和镂空地形前，跳过确定背向相机的轴对齐连续面段。保留网格顺序、透明层和自定义索引绘制。RT 接管时也会减少栅格提交，光追使用完整网格。 |
| `visibleTextureAnimations` | `off` | 仅把当前可见区块及使用方块图集的暂存绘制所需动画帧上传到 GPU。纹理动画时钟照常前进，重新可见时补到当前帧。RT 接管还会更新其驻留场景几何使用的动画纹理。打开菜单或关闭此项时恢复整张图集的常规动画更新。 |
| `localLights` | `on` | 开关 RT 局部光源，包括区块灯光和动态光源。 |
| `dynamicLights` | `on` | 开关实体、手持物品和粒子等 RT 动态光源。需要 `localLights`。 |
| `entityGeometry` | `on` | 控制实体及模型部件是否提交为 RT 几何。 |
| `directionalSpecular` | `on` | 开关方向性高光。 |
| `sunPenumbra` | `on` | 开关太阳阴影半影。需要 `shadowReconstruction`。 |
| `shadowReconstruction` | `on` | 开关低分辨率阴影边缘重建。光学漫射合成仍使用自己的重建路径。 |
| `shadowMotion` | `on` | 开关阴影的运动重投影。需要 `shadowReconstruction`。 |
| `shadowScale` | `3` | 采样网格的宽高各除以该倍率并向上取整，范围 `1` 至 `5`。Minecraft 的画面和深度保持原分辨率。 |
| `opticalDiffuse` | `on` | 开关玻璃、水等介质产生的漫射光学贡献。需要 HDR 光照合成。 |
| `dielectricRadiance` | `on` | 开关玻璃、冰和液体表面的 RT 辐射信号。 |
| `dielectricRefinement` | `on` | 开关介质命中细化。需要 `dielectricRadiance`。 |
| `liquidMedia` | `on` | 开关模组液体介质覆盖层，包括水下或熔岩内的雾。 |
| `liquidSurface` | `on` | 开关模组液体表面合成。需要 `liquidMedia`。 |
| `frameGeneration` | `on` | 请求 DLSS 2× 帧生成。关闭后恢复 Minecraft OpenGL 呈现。实际生成状态和缺少运行库的原因见 HUD。 |

按 **H** 显隐状态 HUD。视距、窗口分辨率和垂直同步在 Minecraft 视频设置里调整。修改资源包提供的透射、吸收和粗糙度时，重新加载资源包即可。

区块设置和 `visibleTextureAnimations` 不依赖 `rt` 或 `frameGeneration`。普通绘制和 RT 场景使用同一次区块更新的结果；RT 仍需要的驻留动画纹理不会按屏幕视锥裁掉。

## 拍照

在「MCVulkanRT 设置 → 摄影设置」里调整。从 1.0.8 起，全新安装默认用电影显色：明暗层次更分明，阴影略冷，亮部略暖，彩灯保留自己的颜色。视野、曝光和快门不变，不加颗粒或运动模糊。它只处理主世界的空气视角，不给 HUD 染色。原来手选的显色档会保留；用 `/mcvulkanrt photoColor reset` 恢复默认，选 `0` 则只关闭显色，保留云和光感。

- **镜头** `photoLens`：0 原始视野，1 广角，2 鱼眼，3 人像，4 旋焦，5 柔光横芒，6 宽银幕椭圆散景，7 柔边散景。`photoFocus` 选中央自动对焦，或 0.75 米到无穷远的固定距离。较大的光圈（较小的 f 数）让焦外更柔。
- **曝光** `photoExposure`：0 关，1 程序自动，2 光圈优先，3 快门优先，4 手动。可选 f/1.4～f/16、1/1000～1 秒、ISO 100～6400；补偿每格半档，范围 ±3 档。自动模式支持全景、中央加权和点测光。手动模式下 ISO 提高一倍与快门时间加倍同样增加一档曝光。
- **长曝光**：例如先输入 `/mcvulkanrt photoExposure 3` 和 `/mcvulkanrt photoShutter 8`，再输入 `/mcvulkanrt photoTrails on`。此时每 1/4 秒完成一张曝光，平移相机可见运动轨迹。关闭 `photoTrails` 恢复逐帧显示。
- **显色与介质**：`photoColor` 的 0～6 档从原色到黑白，8 为默认的电影显色；`photoRecording` 的 0～4 档分别是数码、彩色颗粒、银盐颗粒、模拟磁带、扫描显示。后两档才计算模拟视频的列溢光与信号失真。
- **资源包调色**：`photoColor 7` 使用当前资源包的 `assets/mcvulkanrt/textures/camera/color_lut.png`。图片宽 N²、高 N，N 为 2～64；水平排列蓝色切片，每片从左到右是红色、从上到下是绿色。像素 RGB 表示输出的 sRGB 颜色。没有调色表时沿用原色。
- **成像细节**：`photoDetail` 默认 0。1 保留同一画面中灯光与暗部的层次，2 平滑斜向边缘，3 两项都开。

## 模组和资源包材质

标准地形、世界实体、物品和四边形粒子使用对应绘制管线的表面规则，无需为第三方方块填写 ID。客户端加载资源时缓存标准管线和各图集的精灵位置，资源包重载后重建。实际使用某张贴图时才向 RT 上传像素；同一张贴图可以同时用于镂空和普通半透明绘制。动画、顶点染色和运行时才提交的模型仍从当前绘制取值。

普通半透明绘制不自动获得玻璃折射率。已有的光学介质预设和资源包指定的介质仍单独生效。动态溶解、加法、屏幕合成和未识别的片元程序保留原绘制，没有对应的通用 RT 材质。实体和粒子这条接入路径用于 RT 阴影投射，不代表每个效果都能出现在反射、折射中。

## 启动时选择

- `-Dmcvulkanrt.vanillaWater=true` 切到完整原版水体对照路径。它改变区块编译时写入的水体几何和边界，与 `liquidMedia`、`liquidSurface` 的合成开关分开。默认继续使用模组水体路径。
- `-Dmcvulkanrt.compactLightingGain=true` 切换到紧凑光照编码，影响原生输出和 OpenGL 合成管线。默认 HDR。RTXPT 本机库、帧生成桥和 Streamline DLL 的路径，在启动后的首次加载时确定，替换运行库或路径后重启客户端。
- Minecraft 图形后端、Java 参数、Fabric 模组列表和启动级诊断在下次启动读取。组件计时、帧 trace 和其他对照参数见[开发调试开关](developer-debugging.md)。

## RTRendererAPI 与 Minecraft 的区别

Minecraft 用的是有限光照会话。照明信号和网格大小由 `NativeLightingControl.nativeLightingPlan(...)` 更新，Minecraft 再把拿到的光照叠回原画面。RTRendererAPI 的完整路径追踪输出有自己的采样数、路径反弹、降噪器、DLSS 重建、帧生成、Reflex 和缓存配置。Minecraft 当前没有走这条画面输出路径，因此游戏内不提供这些参数。

API 调用方可以在同一会话更新场景、相机、环境、有限光照计划及该模式支持的 GI 重建。`RendererConfig` 中的渲染路线、设备和预算、完整路径追踪质量及呈现能力选择，要退役旧会话后创建新会话。API 宿主可在同一 JVM 重开，无需退出进程。

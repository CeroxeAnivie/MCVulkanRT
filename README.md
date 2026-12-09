# MCVulkanRT

MCVulkanRT 是面向 Minecraft 26.2 的 Fabric 客户端模组。它通过 RTRendererAPI RTXPT 桥接层，为 Minecraft 的地形、实体和光源增加硬件光追照明，并在水、玻璃、冰等介质上计算透射与吸收。

## 安装和启动

运行需要 Windows x64、Java 25 和支持 D3D12 光追的 NVIDIA 显卡。Minecraft 26.2 的最低依赖组合是 Fabric Loader 0.18.4 和 Fabric API 0.152.1+26.2。已安装适配 26.2 的更高版本无需降级；如果新版 Fabric API 要求更高的 Loader，请按它的要求安装。Minecraft 使用 OpenGL 绘制，光追由 D3D12 桥接层执行。

1. 关闭游戏，把 MCVulkanRT JAR 放入实例的 `mods` 目录，并移除旧版本。
2. 以 OpenGL 启动 Minecraft 26.2。
3. 进入世界。左上角 HUD 显示接管状态；出现“接管成功”后，RT 场景已开始呈现。

RTRendererAPI 8.0.0 和 RTXPT 模块已嵌入模组，不要另装旧版 API 实现。双显卡设备应在 Windows 图形设置中将启动游戏的 Java 设为高性能，让 OpenGL 与 D3D12 使用同一块显卡。

当前版本在 Fabric 元数据中声明与 Indium、Iris 不兼容；光影包兼容仍属于后续验收目标。

## 帧生成

Windows x64 客户端默认请求 DLSS 2× 帧生成。交付桥和 Streamline 已随模组 JAR 内置，与 RTXPT 一起校验并解包到实例的 `mcvulkanrt/` 缓存，无需另装 DLL。运行库初始化失败或硬件不支持时，客户端继续用原版呈现，并在 HUD 显示原因。调试时可用 `-Dmcvulkanrt.frameDeliveryProbe=<DLL>` 和 `-Dmcvulkanrt.frameGenerationSdk=<目录>` 分别覆盖路径，或用 `-Dmcvulkanrt.frameGeneration=false` 关闭帧生成。

HUD 默认显示渲染 FPS、实际呈现 FPS 和帧生成状态。按 **H** 显隐，按键可在 Minecraft 的按键设置中重绑定。进入世界后输入 `/mcvulkanrt` 查看[可即时调整的渲染设置](docs/render-settings.md)。

## 构建

在 Windows 上安装 PowerShell 7、Visual Studio C++ x64 构建工具和 Windows SDK，并确保 Gradle 能解析 RTRendererAPI 的 `renderer-api` 与 `renderer-rtxpt` 8.0.0 模块。将 `MCVULKANRT_STREAMLINE_SDK_ROOT` 设为 Streamline 2.14.16 的 SDK 根目录（含 `include/` 和 `license.txt`），也可传 `-PframeGenerationSdkRoot=<目录>`。构建时用该 SDK 的头文件编译交付桥，运行库沿用 RTXPT 制品内的签名 DLL。运行：

```powershell
.\gradlew.bat --no-daemon build
```

发布 `build/libs/mcvulkanrt-fabric-26.2-v1.0.9.jar` 即可。构建需要带 `Rtr-Player-Shader-Layout: 1` 标记的 renderer-rtxpt；玩家不需要安装 SDK、DXC 或测试启动器。`build` 会递归检查成品及其内嵌归档，防止把开发用可执行文件、脚本或原生着色器源文件带进玩家包。运行单元测试：

```powershell
.\gradlew.bat test
```

GPU 验收和性能采样使用独立准备与启动流程，见[验收套件说明](docs/acceptance-suites.md)。不要直接用普通 Gradle Test worker 初始化 RTXPT 原生主机。

## 文档

- [游戏内渲染设置](docs/render-settings.md)：在游戏里调整光追效果、阴影采样和帧生成。
- [透光材质资源包](docs/optical-resource-pack-profiles.md)：为方块指定折射率和吸收系数。
- [开发调试开关](docs/developer-debugging.md)：逐项关闭默认效果，定位兼容和渲染问题。
- [验收套件](docs/acceptance-suites.md)：准备游戏实例、运行 GPU 验收和采集性能数据。
- [宣传片场景工具](docs/trailer-studio.md)：生成隔离的演示地图、录制镜头并合成视频。
- [单 JAR 渲染功能验收](docs/renderer-parity.md)：区块与实体渲染、RT 关闭与接管时的优化，以及 Iris 光影包兼容目标。

## 许可

自有 Minecraft/Fabric 客户端按 [MCVulkanRT Minecraft Client License 1.0](LICENSE) 提供，许可正文也随发布 JAR 附带。允许正常玩游戏和非竞品用途的个人本地修改，不允许用本项目材料开发竞品或擅自分发。整合包可引用官方发布渠道。RTRendererAPI、RTXPT、原生组件和第三方文件仍按各自的授权处理。

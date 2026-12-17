<img src="src/main/resources/assets/mcvulkanrt/icon.png" alt="" align="right" width="104">

# MCVulkanRT

> Minecraft 26.2 的 Fabric 客户端渲染集成。保留 OpenGL 绘制，通过 D3D12 / DXR 计算光照，在游戏内合成阴影、反射与介质透射。

![Java 25](https://img.shields.io/badge/Java-25-23688b?style=flat-square) ![Fabric](https://img.shields.io/badge/Fabric-26.2-555?style=flat-square) ![Windows x64](https://img.shields.io/badge/Windows-x64-23688b?style=flat-square) ![NVIDIA RTX](https://img.shields.io/badge/NVIDIA-RTX-528000?style=flat-square)

[构建](#从源码构建) · [验证](#验证改动) · [渲染设置](docs/render-settings.md) · [材质扩展](docs/optical-resource-pack-profiles.md) · [RTRendererAPI](https://github.com/CeroxeAnivie/RTRendererAPI)

## 一帧如何交付

MCVulkanRT 使用 [RTRendererAPI](https://github.com/CeroxeAnivie/RTRendererAPI) 的独立光照接口，不用路径追踪窗口替换 Minecraft。游戏与光追后端必须运行在同一块 NVIDIA RTX 显卡上。

| 阶段 | 从这里读起 |
| --- | --- |
| 捕获场景 | [Mixin 接入点](src/main/resources/mcvulkanrt.mixins.json) 连接区块构建、实体绘制和资源重载。[地形桥](src/main/java/top/ceroxe/mcvulkanrt/bridge/TerrainBridge.java) 将游戏侧变化交给渲染器。 |
| 提交光照 | [NativeLightingDriver](src/main/java/top/ceroxe/mcvulkanrt/renderer/NativeLightingDriver.java) 管理原生会话，在提交线程与消费线程间移交帧租约。 |
| 交接与合成 | [LightingFrameCopy](src/main/java/top/ceroxe/mcvulkanrt/bridge/LightingFrameCopy.java) 等待共享资源就绪，在 GPU 上复制光照平面，再发出完成信号。[显示着色器](src/main/resources/assets/mcvulkanrt/shaders/core) 负责游戏内合成。 |
| 帧生成 | [交付桥](tools/FrameDeliveryProbe.cpp) 接入 Streamline。帧生成不可用时保留 Minecraft 的 OpenGL 呈现。 |

## 从源码构建

在 Windows x64 上准备 JDK 25、Python 3.11+、Visual Studio C++ x64 构建工具和 Windows SDK。使用仓库内的 Gradle Wrapper。

1. 确保 `top.ceroxe.rt` 下的 `renderer-api` 和 `renderer-rtxpt` **8.0.0** 可解析。Gradle 优先读取 Maven Local，再查 Maven Central。双仓联调时先按 [API 构建说明](https://github.com/CeroxeAnivie/RTRendererAPI#local-build) 在本机发布两个模块。后端必须支持 `Rtr-Player-Shader-Layout: 1`。
2. 将 `STREAMLINE_SDK_ROOT` 指向 Streamline **2.14.16** SDK 根目录，目录下应有 `include/sl_version.h` 和 `license.txt`。旧变量 `MCVULKANRT_STREAMLINE_SDK_ROOT` 已停用。单次构建可传 `-PframeGenerationSdkRoot=<目录>`。桥接脚本使用 `--sdk-root`，会检查头文件版本是否匹配后端附带的 DLL。
3. 在仓库根目录运行：

```console
.\gradlew.bat --no-daemon build
```

交付物是 `build/libs/mcvulkanrt-fabric-26.2-v1.0.10.jar`，不分发 `-sources.jar`。玩家包内嵌两个渲染模块、预编译着色器、帧生成桥和 Streamline 运行库。玩家不需要开发 SDK、DXC 或额外的渲染器 JAR。

## 验证改动

| 目标 | 命令或入口 |
| --- | --- |
| Java 单测 | `.\gradlew.bat --no-daemon test`，不含原生 GPU 场景。 |
| 检查最终 JAR | `.\gradlew.bat --no-daemon verifyPlayerArchive`，核对模组图标、嵌套模块及 Fabric 登记，递归排除开发文件。`build` 已包含此检查。 |
| 本机联调 | `.\gradlew.bat --no-daemon runClient`，默认使用 OpenGL 和基础帧。传 `-PframeGeneration=true` 请求帧生成。进入世界后用 **H** 查看接管状态。 |
| GPU 场景与采样 | 按[验收套件](docs/acceptance-suites.md)准备并启动独立客户端。需要读取进程信息时安装 `psutil`；不要在普通 Gradle Test worker 中初始化原生宿主。 |

**成品复核**：将玩家 JAR 放入独立的 Minecraft 26.2 Fabric 实例的 `mods` 目录，移除旧版模组。最低组合为 Loader 0.18.4 和 Fabric API 0.152.1+26.2；新版 Fabric API 可能要求更高版本的 Loader。不要同时加载 Indium 或 Iris。以 OpenGL 进入世界，确认 HUD 显示「接管成功」。与开发启动不同，玩家包默认请求 DLSS 2× 帧生成，实际状态以 HUD 为准。

## 开发参考

- [渲染设置与摄影](docs/render-settings.md) · [透光材质资源包](docs/optical-resource-pack-profiles.md) · [逐项关闭效果与阶段计时](docs/developer-debugging.md)
- [单 JAR 渲染验收范围](docs/renderer-parity.md)

## 许可

自有 Minecraft/Fabric 客户端适用 [MCVulkanRT Minecraft Client License 1.0](LICENSE)，允许正常游戏和非竞品用途的个人本地修改。整合包可引用官方发布渠道，不得擅自分发。RTRendererAPI、RTXPT、原生组件和第三方文件分别遵循各自的许可。

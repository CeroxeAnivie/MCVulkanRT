<img src="src/main/resources/assets/mcvulkanrt/icon.png" alt="" align="right" width="104">

# MCVulkanRT

> 给 Minecraft 的 Fabric 客户端加上硬件光线追踪光照。原版 OpenGL 绘制照常进行，阴影、反射以及玻璃和水的透射由 D3D12 / DXR 计算，再合成回游戏画面。

![Platform](https://img.shields.io/badge/Platform-Windows%20x64-555?style=flat-square) ![GPU](https://img.shields.io/badge/GPU-NVIDIA%20RTX-76B900?style=flat-square&logo=nvidia&logoColor=white) ![Graphics](https://img.shields.io/badge/Graphics-D3D12%20%2F%20DXR-555?style=flat-square) ![Loader](https://img.shields.io/badge/Loader-Fabric-555?style=flat-square)

[构建](#从源码构建) · [验证](#验证改动) · [渲染设置](docs/render-settings.md) · [材质扩展](docs/optical-resource-pack-profiles.md) · [RTRendererAPI](https://github.com/CeroxeAnivie/RTRendererAPI)

## 一帧如何交付

MCVulkanRT 不替换 Minecraft 的渲染窗口。它通过 [RTRendererAPI](https://github.com/CeroxeAnivie/RTRendererAPI) 的独立光照接口提交场景、拿回光照结果，再由游戏自己的着色器合成进画面。游戏和光追后端必须运行在同一块 NVIDIA RTX 显卡上，因为两边直接共享 GPU 资源。

| 阶段 | 这一步做什么 | 从这里读起 |
| --- | --- | --- |
| 捕获场景 | 游戏照常绘制地形、实体和粒子，模组在旁路记下区块网格、相机和光源的变化。 | [Mixin 接入点](src/main/resources/mcvulkanrt.mixins.json)、[TerrainBridge](src/main/java/top/ceroxe/mcvulkanrt/bridge/TerrainBridge.java) |
| 提交光照 | 把场景变化交给原生会话，由它向光追后端提交一帧，并接收返回的光照结果。 | [NativeLightingDriver](src/main/java/top/ceroxe/mcvulkanrt/renderer/NativeLightingDriver.java) |
| 交接与合成 | OpenGL 侧导入共享纹理和 GPU fence，等 GPU 完成后复制光照平面，再由显示着色器合成。 | [LightingFrameCopy](src/main/java/top/ceroxe/mcvulkanrt/bridge/LightingFrameCopy.java)、[显示着色器](src/main/resources/assets/mcvulkanrt/shaders/core) |
| 帧生成 | 可选。交付桥把合成结果交给 Streamline 插帧；不可用时退回 Minecraft 自己的呈现。 | [FrameDeliveryProbe.cpp](tools/FrameDeliveryProbe.cpp) |

## 从源码构建

构建在 Windows x64 上进行，使用仓库自带的 Gradle Wrapper。需要 JDK、Python，以及 Visual Studio 的 C++ x64 生成工具和 Windows SDK；JDK 版本见 [build.gradle](build.gradle) 里的 toolchain 设置。

1. **准备渲染模块。** 依赖 `top.ceroxe.rt` 下的 `renderer-api` 和 `renderer-rtxpt-adapter`，版本写在 [build.gradle](build.gradle) 的 `rendererVersion` 里。Gradle 先查 Maven Local，再查 Maven Central。需要本地联调，或者中央仓库还没有同版本制品时，按 [RTRendererAPI 的本地构建说明](https://github.com/CeroxeAnivie/RTRendererAPI#local-build) 先把两个模块发布到 Maven Local。
2. **准备 Streamline SDK。** 把环境变量 `STREAMLINE_SDK_ROOT` 指向 SDK 根目录，目录下要有 `include/sl_version.h` 和 `license.txt`。SDK 的版本必须和渲染器附带的 Streamline 运行库一致，编译桥接时会核对，对不上直接报错。只构建一次时，可以用 `-PframeGenerationSdkRoot=<目录>` 代替环境变量。
3. **构建玩家包。**

   ```console
   .\gradlew.bat --no-daemon build
   ```

   产物在 `build/libs/`。包内嵌入了两个渲染模块、预编译着色器、帧生成桥和 Streamline 运行库，玩家不需要另外安装 SDK 或渲染器 JAR。

## 验证改动

| 目标 | 命令或入口 | 说明 |
| --- | --- | --- |
| Java 单测 | `.\gradlew.bat --no-daemon test` | 只跑 CPU 上的逻辑，不涉及 GPU。 |
| 检查玩家包 | `.\gradlew.bat --no-daemon verifyPlayerArchive` | 核对图标、嵌入模块和 Fabric 登记，并确认包里没有开发文件。`build` 已包含这一步。 |
| 本机联调 | `.\gradlew.bat --no-daemon runClient` | 默认以 OpenGL 和基础帧启动，加 `-PframeGeneration=true` 才请求帧生成。进入世界后按 **H** 查看接管状态。 |
| GPU 验收与采样 | [验收套件](docs/acceptance-suites.md) | 脚本会准备并启动一个独立客户端，覆盖画面检查和性能采样。 |

**成品复核。** 把玩家包放进一个独立的 Minecraft Fabric 实例的 `mods` 目录，替换掉旧版，不要同时安装 Iris 或 Indium。需要的 Minecraft、Loader 和 Fabric API 版本写在 [fabric.mod.json](src/main/resources/fabric.mod.json) 的 `depends` 里。以 OpenGL 进入世界，HUD 显示「接管成功」就说明光追已经接管；帧生成是否真的生效，同样以 HUD 为准。

## 开发参考

- [游戏内渲染设置与摄影](docs/render-settings.md)：视频设置里的选项、`/mcvulkanrt` 命令和拍照参数。
- [LabPBR 资源包](docs/lab-pbr.md)：法线、高度、材质参数、发光与动画的贴图约定。
- [透光材质资源包](docs/optical-resource-pack-profiles.md)：资源包如何声明玻璃、冰和水的折射与吸收。
- [逐项关闭效果与阶段计时](docs/developer-debugging.md)：启动参数、采样倍率和各阶段的 CPU 耗时。
- [单 JAR 渲染验收范围](docs/renderer-parity.md)：只装这一个 JAR 时要对照的功能清单。

## 许可

本项目自有的客户端代码、着色器、资源和构建脚本适用 [MCVulkanRT Minecraft Client License 1.0](LICENSE)：可以正常游玩，可以在本地修改自用，整合包可以引用官方发布渠道，但不得自行分发，也不得用来开发同类替代品。RTRendererAPI、原生组件和第三方文件各自遵循它们的许可。

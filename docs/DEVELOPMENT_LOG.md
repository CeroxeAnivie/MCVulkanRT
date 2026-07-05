# 开发日志

本文件记录本机开发事实、测试路径、阶段验证和参考资料。README 只保留项目介绍、技术简介和公开使用入口。

## 本机测试环境

Minecraft 测试版本目录：

```text
D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST
```

当前项目路径：

```text
<local-root>\code\MCVulkanRT
```

Java 25：

```text
C:\Program Files\Java\graalvm-jdk-25.0.3+9.1
```

测试产物复制目标：

```text
D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\mods\MCVulkanRT-0.1.0.jar
```

## 参考资料

- `<local-root>\code\AgentBridge`
- `<local-root>\code\NeoLinkMC-Root\NeoLinkMC-Fabric-NeoForge`
- `<user-home>\AppData\Local\Temp\mcvulkanrt_refs\VulkanMod`

`NeoLinkMC-Fabric-NeoForge` 对 Minecraft 26.x 的 Loader-only / Java 25 / empty named mapping 处理有参考价值。

`xCollateral/VulkanMod` 对 Vulkan raster 工程组织有参考价值，特别是 device / swapchain / queue / staging upload / chunk build 调度。未发现 acceleration structure / ray tracing pipeline / SBT 路径。其许可证为 LGPL-3.0，因此只参考架构边界和公开 API 用法，不复制实现代码。

## 阶段状态

已完成：

- Fabric Loader-only entrypoint。
- 26.2 runtime hook signature audit，当前目标 8/8。
- Renderer-owned scene database。
- Chunk section voxel snapshot extraction。
- Material palette/RLE encoding。
- Section-local face proxy。
- Triangle CPU staging mesh。
- Chunk unload / section removal 级联 cache invalidation。
- Scene cache budget 诊断。
- 延迟 Vulkan RT capability probe。
- RTCore capability gate。
- 独立 Vulkan instance / logical device / queue。
- VMA allocator。
- Device-address-capable bootstrap GPU buffer。
- RT command pool / one-time command submit wrapper。
- 最小 bootstrap BLAS 构建，已实际调用 `VK_KHR_acceleration_structure`。
- Section mesh apply result 携带本帧 built mesh map。
- Section BLAS cache 已接入生产 RTCore frame update 路径；真实 cached section 需要进入世界后由 chunk snapshot 触发。
- RTCore 在接收真实 mesh update 后会低频输出 `rtcore frame update accepted`，用于进入世界后的 section BLAS 验收。

仍未完成：

- Section BLAS cache。
- World TLAS。
- Shader module / pipeline layout / ray tracing pipeline。
- Shader binding table。
- Frame resource model。
- Surface / swapchain / final composite 策略。
- Temporal accumulation 和 denoising。
- 可视化进入世界后的真实 block shape、透明材质、fluid、跨 section 邻接剔除校准。

## 最新真实客户端 smoke 事实

真实客户端 smoke 已在 `26.2-RT-TEST` 观察到：

```text
present=8/8, missing=none
state=VULKAN_RT_CAPABLE
preferred=NVIDIA GeForce RTX 5080 Laptop GPU{type=discrete, api=1.4.341, as=true/true, rtp=true/true, bda=true/true, ready=true}
rtCoreState=READY_FOR_SCENE_UPDATES
nativeBackend=vulkanDevice
commandContext{commandPool=0x...}
bootstrapBuffer{buffer=0x..., allocation=0x..., size=4096, usage=0xa0022, deviceAddress=0x...}
asScratchAlign=128
bootstrapBlas{handle=0x..., type=bottomLevel, storageBytes=640, buildScratchBytes=1280, scratchAlign=128, deviceAddress=0x...}
sectionBlasCache{cachedSections=0, ...}
```

这证明当前生产路径已经完成：

- 硬件 RT capability gate。
- 独立 Vulkan logical device / queue。
- VMA allocator。
- GPU buffer device address。
- Command pool。
- Scratch alignment 查询。
- 最小 BLAS build size 查询。
- Acceleration structure 创建。
- `vkCmdBuildAccelerationStructuresKHR` 录制和提交。
- BLAS device address 查询。

启动使用离线 smoke 凭据，因此 Mojang 用户属性 / Realms 请求出现 401 属于 smoke 环境认证噪声，不是 Mod 崩溃。

## 常用验证命令

离线验证：

```bat
cmd.exe /d /s /c "chcp 65001 >nul && cd /d <local-root>\code\MCVulkanRT && set JAVA_HOME=C:\Program Files\Java\graalvm-jdk-25.0.3+9.1&& set PATH=C:\Program Files\Java\graalvm-jdk-25.0.3+9.1\bin;%PATH%&& set GRADLE_OPTS=-Dfile.encoding=UTF-8&& gradlew.bat sceneDatabaseSelfTest rtCoreSelfTest remapJar --no-daemon --offline --console=plain"
```

部署到本机测试版本：

```bat
cmd.exe /d /s /c "chcp 65001 >nul && copy /Y ""<local-root>\code\MCVulkanRT\build\libs\MCVulkanRT-0.1.0.jar"" ""D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\mods\MCVulkanRT-0.1.0.jar"""
```

真实客户端 smoke：

```bat
cmd.exe /d /s /c "chcp 65001 >nul && cd /d <local-root>\code\MCVulkanRT && tools\run_mc_smoke.cmd --version-dir ""D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST"" --java ""C:\Program Files\Java\graalvm-jdk-25.0.3+9.1\bin\java.exe"" --timeout 70"
```

GraalVM Java 25 自动 smoke 默认禁用 JVMCI compiler：曾在 Mixin 初始化早期遇到 `jvmcicompiler.dll EXCEPTION_ILLEGAL_INSTRUCTION`，发生在进入本 Mod hook 前。`tools\run_mc_smoke.cmd` 默认添加 `-XX:-UseJVMCICompiler` 只影响 smoke 进程，不写入 HMCL 或项目持久配置。

## 构建与测试规则

- 本机 Gradle 构建超过 30 秒视为异常，应停止等待并检查残留 Java / Gradle 进程。
- 不要结束用户的 `WebScreenShare-2.0.1.jar` Java 进程。
- 网络代理只能作为 Agent 单次命令环境使用，不写入项目文件。
- 反编译 Minecraft 只用于只读审计和定位 hook 点，不能复制源码进仓库。

## 下一步

1. 把 bootstrap BLAS wrapper 推进为 section BLAS cache。
2. 为 section mesh upload 建立 GPU vertex/index/storage buffer 角色，而不是继续使用硬编码 bootstrap triangle。
3. 引入 TLAS instance buffer 和 world TLAS bootstrap。
4. 准备 shader module / pipeline layout / ray tracing pipeline / SBT 前置 wrapper。
5. 进入可视化 MC 后验证真实世界 chunk dirty、packet replacement、unload 和 transparent/fluid/block shape 行为。

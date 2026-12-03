# 游戏内渲染设置

进入世界后，在聊天栏输入 `/mcvulkanrt` 查看设置；输入 `/mcvulkanrt <设置名>` 查看单项。设置只在当前客户端生效，调整后会存到实例的 `config/mcvulkanrt-render.properties`，下次启动自动读取。用 `reset` 清除该项的保存值，恢复对应的 JVM 启动参数或内置默认值。命令显示的是请求值，实际效果还取决于表中列出的条件。

```text
/mcvulkanrt directionalSpecular off
/mcvulkanrt shadowScale 2
/mcvulkanrt directionalSpecular reset
```

## 无需重启

| 设置名 | 默认 | 游戏内效果 |
| --- | --- | --- |
| `rt` | `on` | 开关模组的 RT 照明、介质合成和实体投影。首次启用时等待渲染器预热。 |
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

## 启动时选择

- `-Dmcvulkanrt.vanillaWater=true` 切到完整原版水体对照路径。它改变区块编译时写入的水体几何和边界，与 `liquidMedia`、`liquidSurface` 的合成开关分开。默认继续使用模组水体路径。
- `-Dmcvulkanrt.compactLightingGain=true` 切换到紧凑光照编码，影响原生输出和 OpenGL 合成管线。默认 HDR。RTXPT 本机库、帧生成桥和 Streamline DLL 的路径，在启动后的首次加载时确定，替换运行库或路径后重启客户端。
- Minecraft 图形后端、Java 参数、Fabric 模组列表和启动级诊断在下次启动读取。组件计时、帧 trace 和其他对照参数见[开发调试开关](developer-debugging.md)。

## RTRendererAPI 与 Minecraft 的区别

Minecraft 用的是有限光照会话。照明信号和网格大小由 `NativeLightingControl.nativeLightingPlan(...)` 更新，Minecraft 再把拿到的光照叠回原画面。RTRendererAPI 的完整路径追踪输出有自己的采样数、路径反弹、降噪器、DLSS 重建、帧生成、Reflex 和缓存配置。Minecraft 当前没有走这条画面输出路径，因此游戏内不提供这些参数。

API 调用方可以在同一会话更新场景、相机、环境、有限光照计划及该模式支持的 GI 重建。`RendererConfig` 中的渲染路线、设备和预算、完整路径追踪质量及呈现能力选择，要退役旧会话后创建新会话。API 宿主可在同一 JVM 重开，无需退出进程。

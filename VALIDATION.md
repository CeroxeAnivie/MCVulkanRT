# 0.1.0 首轮验证

2026-10-25，Windows 10.0.26300.9711，Java 25，Minecraft 26.2，Fabric Loader 0.20.1，Fabric API 0.161.0+26.2，MC Vulkan 后端；NVIDIA GeForce RTX 5080 Laptop GPU，驱动 616.92。使用 Maven Central 发布的 RTRendererAPI 4.2.2，复用 MC 自带 LWJGL 3.4.1。

## 已完成

- `build`：构建、三个普通测试通过，覆盖 BLOCK 顶点布局和颜色通道、带位置偏移的图像翻转、包含视角晃动和远坐标的精确相机转换。
- `nativeSmoke`：真实 GPU 创建 renderer，使用精确相机与帧实例提交，验证返回帧的序号、场景版本及中心像素。
- `runClient -PclientSmoke`：四个 Mixin 目标在真实 Fabric 客户端中变换成功。
- `build runClientGameTest`：最新执行 26 秒成功。独立平坦测试世界中放置石柱、镂空树叶，转动相机六次，测试正午和 9000 tick 光照、禁用及恢复接管、正常保存退出。

最新游戏日志在 19:59:41 记录：实际交付 1494 帧，HUD/MC FPS 340，状态 ACTIVE，52 个地形层网格，单帧接入段耗时 2.7407 ms。960×540、1 SPP，测试选项关闭 VSync 并设置游戏无限帧率。截图可见石柱和树叶在地面产生方向性阴影，手部及 HUD 继续由 MC 绘制。

这里的“区块”HUD 数量实际是选中的区块层网格数，一个区块可包含 SOLID 和 CUTOUT 两层。接入段耗时包括场景同步、API 交付等待和 CPU 上传，不是单独的 GPU 时间。上述 FPS 来自短时简单测试世界，不是复杂世界基准，也不是 API 上限。关闭 RT 的参考截图只等待状态切换，FPS 的一秒统计尚未刷新，不能拿它作为原版性能基线。

## 退出等待的定位

首次完整 GameTest 在退出世界时曾挂起。线程栈显示 render thread 等待 `IntegratedServer.halt -> executeBlocking`，server thread 与 test thread 停在 Fabric GameTest 的 Phaser 阶段屏障；该线程栈中的等待不在 RT 帧交付中。测试已改为在服务端线程先调用 `halt(false)`，再由测试上下文断开连接，并在 `finally` 中执行，以覆盖断言和截图失败时的退出。后续完整测试正常保存并退出。

启动日志中的 OSHI/Perflib 计数器异常和测试选项的各向异性数值警告仍存在，未阻止本次构建及游戏验证；未修改系统注册表。

## 交付与限制

安装包：`build/libs/mcvulkanrt-0.1.0.jar`。

SHA256：`129F946A1A8453CF0846AF3C6CCC632DF097C74613E2E5F68EBC65D5F03D21D7`。

安装包仅嵌套 renderer-api、renderer-core、renderer-nvidia 三个 4.2.2 模块，不含 GameTest、普通测试或重复 LWJGL 类。安装时仍需 Fabric API。

当前是硬件 RT 地形混合渲染首版。CPU 往返、原版地形深度绘制、仅使用可见区块、天空替换和简化材质/光照均为明确边界，详见 README。尚未验证复杂世界、长时间运行、分辨率切换、资源包重载及其他 GPU/MC 图形后端。

安装包、源码包、校验值、最新游戏日志和三张对应截图另存于项目外的 `<local-root>\artifacts\MCVulkanRT\0.1.0`；实现思路与执行日志持续记录在桌面 `1.txt`。

# MCVulkanRT

Minecraft 26.2 客户端 Fabric Mod，使用 Maven Central 发布的 RTRendererAPI 4.2.2 对不透明地形执行硬件光追。

## 工作方式

编译区块时复制 CPU 网格；绘制时取原版实际选择的 SOLID/CUTOUT 区块、淡入值和最终相机。RTAPI 保留 mesh/BLAS，并以帧级实例提交。当前帧光追结果通过 MC 自有 staging allocator 直接写入主颜色附件；继续使用原版深度，随后照常绘制实体、透明物体和 HUD。

四个小型 Mixin 分别负责网格捕获、绘制选择、最终投影和不透明地形绘制后的回填。无需接管 MC 的 VkDevice、重写着色器或增加全屏合成管线。

同步交付只接受相同 sequence、scene revision 和尺寸的图像，避免相机移动后把旧图盖在新深度上。默认 1 SPP；图集每秒更新。退出世界关闭 RT 资源，缺少完整输入或渲染失败时保留原版颜色。

## 构建与运行

Java 25；Fabric Loader 0.20.1；Fabric API 0.161.0+26.2。

```text
gradlew.bat build
gradlew.bat nativeSmoke
gradlew.bat runClient -PclientSmoke
gradlew.bat runClientGameTest
```

`build/libs/mcvulkanrt-0.1.0.jar` 可放入 26.2 客户端的 mods 目录，同时安装上述 Fabric API。支持 Windows x64、兼容 RTRendererAPI 的 Vulkan RT GPU。三个 renderer 模块随 mod 嵌套打包；LWJGL/JOML/fastutil 复用 Minecraft 自带版本。

可选 JVM 参数：`-Dmcvulkanrt.disabled=true` 禁用 RT；`-Dmcvulkanrt.timeoutMs=2000` 设置逐帧等待上限（50–30000 毫秒）。

左上角 HUD 显示当前接管/等待/禁用/回退状态、Minecraft 实测 FPS、当前帧 RT 接入段耗时（含交付等待与 CPU 上传）及区块数量。FPS 是实际游戏帧率，不是 GPU 耗时倒数。接入层采用有界的非阻塞取帧轮询，不设置额外帧率上限；垂直同步和帧率上限遵循游戏设置。

## 当前边界

这是地形混合渲染首版：仍绘制原版地形以保留深度，再替换颜色；实体、水、透明地形、粒子和 HUD 继续由 MC 绘制。光追场景只包含当前选中的不透明区块，因此视野外反射/阴影几何、实体投影尚不完整。材质来自实际图集与顶点色，使用通用粗糙材质；尚未导入资源包 PBR 或方块专属发光语义。

整帧颜色回填也会替换天空背景；当前天空使用 API 的环境模型，未保留原版日月、星空等效果。光照使用实际太阳角度和天空颜色的简化映射，尚未匹配原版 lightmap、天气及各维度的完整语义；色调不与原版等同。

CPU 回传和同步等待优先保证实现简洁、图像与深度一致，存在带宽及帧率成本；本版尚未实现零拷贝传输。

本版已在 MC Vulkan 后端和 NVIDIA RTX 5080 Laptop GPU 上验证。测试场景、退出等待问题的定位及性能证据见 [VALIDATION.md](VALIDATION.md)。

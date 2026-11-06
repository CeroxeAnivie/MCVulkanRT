# RTXPT 7.0.0：MC 接入审查与验收

当前是迁移中的可检查版本，不能宣布正常游玩性能已经验收完成。API 源码、DLL 和 Maven Local 发布物均未由本任务修改。

## 版本与定位

使用 `renderer-api` / `renderer-rtxpt` 7.0.0。API 是宿主无关的 Java 渲染合同：应用提交资产、实例、灯光、相机，后端处理渲染、资源与诊断。MC 方块、区块、粒子类型不能进入 API 公共字段。

API 工作目录后来已经进入 7.0.1 候选阶段；本次关键 `submit` / `prepareScene` 结论再次核对了 Maven Local 的 **7.0.0 sources.jar**，没有把候选源码当成本项目实际运行版本。

MC 版本固定为 26.2。`MinecraftRtxptSession` 是本项目绑定 7.0.0 包内实现的桥，不是 API 的稳定公开入口。它复用现有 RTXPT external-present host，避免启动 Vulkan 合成器；不替换 API 类或原生库。

## 适合保留的歪门邪道

| 接入方式 | 原因与正确性边界 |
| --- | --- |
| `RenderSection.setSectionMesh` / `reset` 生命周期注入 | 只在 MC 完成上传并接受新网格后登记。常驻已编译集合不跟随 raster 视锥反复进出。 |
| `ViewArea` 所有权登记 | 新 ViewArea 注册可接纳的 RenderSection；退休后拒绝迟到上传。显式 `forEach` 覆盖 26.2 原迭代器跳过的最后一槽。断开和停止清理自有引用。 |
| `ModelPart.compile` 姿态与 BufferBuilder span 注入 | 复用 MC 的局部 cube 与最终姿态；仅当实际写出顶点数量一致才替换重复解码。剪切、包装 consumer 等走原最终顶点路径。 |
| lightmap 专用去重 | RTXPT 不使用 vanilla lightmap。仅忽略这两个坐标；位置、UV、颜色、法线及拓扑变化仍然提交。 |
| 方块动画粒子来源注入 | MC 的同步调用链给出真实来源，不按距离、粒子名字猜。来源方块灯已提交时不再制造第二盏世界灯；独立火焰仍然点灯。嵌套和异常退出恢复来源上下文。 |
| D3D12 shared texture / fence 导入 GL | 三槽交接，odd ready / even completion；每帧 GPU wait/blit/signal，无正常帧 `glFinish`。resize/close 先排空 consumer、释放导入，再退休 producer。 |

不适合继续保留：重复 shadow-only 实体采集、每帧 raster 视锥进出驱动资产删除、三秒离屏网格保留、CPU 重算动画、只因 vanilla lightmap 改变而重传 RTXPT 网格。对应主线路径已移除或替换。

## 已修的问题

### 火把装饰粒子导致反复重载

修改前，固定时刻、静止相机仍连续提交 1～4 个变化的粒子点灯。环境、纹理、材质未变化，`scene-exports.csv` 仍持续记录整场景导出。

现在在 MC 的 block/fluid `animateTick` 调用期间建立来源域，`ParticleEngine.createParticle` 给实际创建的粒子附来源。方块灯在当前提交范围且仍存在时，粒子保持原生自亮绘制，避免重复世界点灯；独立粒子保留。

真实 MC 检查确认：独立火焰仍有一个动态光源；来源粒子去重确实执行；固定时刻连续 15 秒整场景导出为零，且每一帧仍调用新的 native render，没有缓存旧画面冒充优化。

### 灯放在自己的实体几何里面

旧接入把所有方块灯放在 voxel 中心。对有实体几何的发光块，这个点可以被自身完全遮挡。

现在读取 MC 原生 shape；空 shape 的流体读取原生 fluid shape，仍为空时使用发光 voxel。使用六个面外采样点，按面面积分配既有标定总能量，保留硬件遮挡。灯 ID 独立分配，避免有符号 BlockPos 截位碰撞和动态灯命名空间碰撞。

这是**六点离散近似**，不是连续面光源，也不意味着 MC 资源提供了物理辐射功率。火把和荧石夜间开/关对照已产生超过 17 万个亮度增加的地面区域像素；截图可见火把照明与猪的遮挡。没有关闭全局阴影来制造亮度。

### 验收代码锁帧

旧 RTXPT smoke 明确调用 `framerateLimit().set(120)`。MC 26.2 的 `Options.UNLIMITED_FRAMERATE_CUTOFF == 260`；`Minecraft.renderFrame` 仅在有效值 `<260` 时调用 `FramerateLimiter.limitDisplayFPS`。

此外，默认 AFK 策略在 60 秒无输入后降到 30、600 秒后降到 10。验收现在使用 260、VSync 关闭、`InactivityFpsLimit.MINIMIZED`。普通客户端遵循玩家设置。日志实测：

```text
MCVULKANRT_PACING: setting=260, effective=260, throttle=NONE, vsync=false, inactivity=MINIMIZED
```

RTXPT 原生 host 同时设置 `FPSLimiter=0`、`EnableVsync=false`。未发现第二处写死 120 的渲染后端逻辑。HUD 新增有效帧率上限、VSync 与节流原因，排名单独记录 `FRAME_LIMITER` 等待。

## 测量约束与证据

本任务进程树使用 Windows Job 限制在 10 GiB 内；Gradle `--no-daemon`。网络仅使用会话进程级代理。Graal 编译器重复崩溃后，本次验证进程临时使用 `-XX:-UseJVMCICompiler`，没有把该机器配置写进 Gradle。

新增 `tools/Measure-GpuBaseline.ps1`。GPU 初始负载高于 10% 或未采集基线时，**不以绝对 FPS 或帧率倍数证明性能**。本轮五次启动前采样峰值 59%，不满足条件；之前的 120 FPS 数字还受验收上限影响，不作为提升结论。

当前关键验收日志：`build/mc-uncapped-acceptance.log`。真实 MC 场景包含静态猪、红蓝墙、火把、玻璃和荧石，检查刚性替换逐顶点位置/UV/tint、独立与重复粒子灯、相机更新、两次 resize、夜间光照对照及停止释放。

- 960×540 → 640×360 → 960×540 交接通过。
- 刚性采集确实执行；单测还覆盖 normals、mirror、旋转、非均匀/负缩放及绕序。
- 夜间 torch：176324 个区域像素变亮；glowstone：176483。只证明这两个场景中的可见照明，不冒充全种类光源验收。
- 停止后 `trackedSections=0`。
- 本轮进程树峰值 5.693 GB，全部 GameTest 与普通单测成功结束。
- 普通单测 56 项，failure/error/skipped 均为零。`build/rtxpt-final-artifact.log` 中 native shared-frame 像素／多轮 resize／session 检查通过，build 与 `verifyRendererRuntime` 成功，进程树峰值 3.900 GB。
- 最终制品：`build/libs/mcvulkanrt-1.0.0.jar`。嵌套 API SHA256：api `d229d42e511411296c082a2c63fd10b7945326dc6da9d7adedbbd5154ae63d68`；rtxpt `abac265d59fa35b9fca5ff351cabd1134c67d6abdd032cfd06846f0fe1fc4727`。

对应完整计时目录：`run-client/clientGameTest/diagnostics/render-cost/20261102-195246/`。`costs.md` 为全程混合，`costs-steady.md` 仅包含确实调用 native frame 且无导出的 CPU 样本；startup/reload/waiting 分开。GPU 累计数据不伪装成稳态 shader 时间。基线原始 CSV/JSON 一同保存。

| 当前无导出阶段的 CPU 包含耗时 | 本轮观测 ms/采样帧 |
| --- | ---: |
| WORLD_RT | 2.102 |
| RTXPT_NATIVE_FRAME | 1.751 |
| SCENE_SYNC | 0.095 |
| BLOCK_LIGHTS | 0.026 |
| DYNAMIC_LIGHTS | 0.032 |
| EXTERNAL_COPY | 0.159 |

这些行存在包含关系，不能相加。GPU 有外部负载，表格只用于定位调用链，不能当成独占 GPU 的后端性能基准。

## 尚未通过的范围

1. **正常昼夜更新**：取消固定时刻后，5 秒中的 8 次 fresh frame 伴随 7 次 scene export。连续 revision=26 的导出只改变 environment；没有纹理、材质、网格、灯、实例事务。这会让正常游玩再次遇到重载。
2. 真正运动的独立动态灯、纹理动画、实体入场/离场和区块连续加载仍可能进入整场景重载。刚性姿态更新已有 transform 快路，不能据此替其他变化宣告通过。
3. 对称 FOV 相机映射不能保证任意非对称投影、受伤特效和 view bobbing 完全一致。
4. 透明地形、粒子、手部由原版后续通道绘制。介质禁用，不把玻璃截图当成 RTXPT 光学验收；离屏实体的完备遮挡也尚未验收。
5. 六点发光 shape 是近似；大型光源数量场景、复杂形状、邻接遮挡与多资源包仍需检查。`SCENE_ANALYTIC` 灯数增长的成本不能用当前小场景代替验证。
6. 普通桌面分辨率、移动画面清晰度和与 6.0.4 的同场景图像对照尚未完成。

正常昼夜更新的旧 API 增量更新请示已按用户要求删除。没有通过冻结时间、量化太阳方向或忽略真实场景变化来隐藏此问题。

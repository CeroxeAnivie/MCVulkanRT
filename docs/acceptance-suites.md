# V4 人工与隐藏窗口验收（API 8.0.0）

先用 tools/Prepare-AcceptanceSuite.ps1 准备，构建退出后再用 tools/Start-AcceptanceSuite.ps1 启动。每轮使用新输出目录保存日志和验收证据，不覆盖历史证据；客户端实例目录从用户级环境变量 `MCVULKANRT_ACCEPTANCE_DIRECTORY` 读取，并校验其中的 26.2-RT-TEST 版本文件。构建与 GPU 测试串行，进程树上限 10 GiB。

- HiddenCombinedStress：隐藏窗口混合压测。默认在种子 20261025、视距 12、模拟 5、RT 除数 3 下持续飞行 600 tick，每 tick 水平前进 6 格。相机独立快速转动，路线用已加载区块的高度提前避障。报告累计位移、净位移、穿越区块和实际速度。`-LegacyCombinedStress` 可复测旧路线。
- WindowedCombinedStress：同一混合路线在前台运行，用于 FG 开关对照。启动时传 `-ShowWindow`，保持前台直到采样结束。FG 和 Reflex 默认关闭。做 FG 对照时，两组使用相同的 `-FrameDeliveryProbe`，开 FG 的组额外传 `-EnableFrameGeneration` 和 `-FrameGenerationSdk`。
- HiddenFastFlight：隐藏窗口；NORMAL 种子 20261025，原生创造飞行，视距 12、模拟 5、时间 9000、晴天冻结。默认 2560×1600，1.0.1 起 RT 除数 3，可用 `-ShadowScale 2` 显式复测历史精度。
- HiddenRainShadows：在隐藏窗口生成雨天、晴天和夜间截图。需要单看反射信号时，准备阶段加 `-DebugSpecularPlane`。
- WindowedManual：人工验收用，默认 1600×900。采样后停止自动移动并交还键鼠。H 显隐 HUD。创建本轮 `inspection-finished` 文件可结束验收。
- LightingCorrectness：隐藏窗口光照检查。

准备参数：-Suite、-OutputDirectory、-Width、-Height、-RenderDistance、-ShadowScale、-JvmHost、-GradleExecutable、-InitScript。原生启动器可从 RTR_JVM_HOST 或本机安装目录发现；描述文件校验其 SHA256。它仅负责启动 JVM，渲染依赖严格校验为 API/rtxpt 8.0.0。

当前路线固定全高 1/3：只缩小光照增益网格，不按距离降低采样密度；GPU 使用 RTXPT native-lighting，并通过 D3D12 共享资源和 fence 交给 GL。自适应预算、接收面队列、同帧重建和原生深度交接已从生产源码及测试入口移除。保留全部非介质视觉修复、资源快照复用和生命周期校验。

地形 RT 场景按已加载区块层的生命周期常驻，使用稳定网格和实例身份。相机转动不会撤销仍驻留的地形；区块替换、卸载和淡入可见性通过带版本的变化列表发布。消费者漏掉一轮发布时改用完整快照恢复，避免丢更新。全方向阴影几何仍受区块实际驻留范围限制，不把相机不可见直接当成无需投影阴影。

内部计时通过 mcvulkanrt.componentTiming=true 开启，mcvulkanrt.componentTimingFile 保存 CPU 阶段耗时与工作量。API 8 的生产链记录 native 任务、场景及光源更新、共享导入、GL 等待和完成信号入队；以本轮实际输出字段为准。历史 API 5 的 gpu.fixed.entryDependency / gpu.fixed.shade 属于已有基线，不把它们当成 API 8 已测出的 GPU 数据。GPU 执行时间不能与 CPU 包含等待的阶段直接相加。

启动：tools/Start-AcceptanceSuite.ps1 -Descriptor <本轮 launch.json>。人工验收额外传 -ShowWindow -TimeoutSeconds 0。准备命令不会打开游戏。

代理等本机设置由调用进程提供，不写入仓库。

人眼验收和 FG 前台对照使用可见窗口。其余快飞、摇头、光照正确性和鼠标坐标回归在隐藏窗口运行。

启动器在开跑前保存三次 GPU 占用采样至 `gpu-before.csv` 和 `reference-policy.json`。任一次占用大于10%，或无法读取占用，则本轮标为 `internal-work-only`，继续追踪内部工作量与正确性，延迟和 FPS 绝对值不作性能参考。三次均不超过10%才具备性能参考资格；这不保证其他负载完全一致。不能用测试过程中的高 GPU 占用代替开跑前采样。

运行期间由独立 `nvidia-smi` 进程每秒写一条 `gpu-during.csv`：时间、GPU/显存占用、核心/显存频率、功耗、温度、显存用量、频率限制位、功耗上限/硬件过热/电源制动/软件过热状态。不进入游戏逐帧回调，启动器退出时关闭采样进程。没有 NVIDIA 工具或采样失败时仍继续游戏，错误保存在 `gpu-sampler-errors.txt`。占用率只表示驱动采样窗口内的活动，不能单独证明 RT 单元、显存带宽或整个 GPU 均已满载。

人工窗口接管后，`ManualWindowFocusMixin` 恢复 Fabric GameTest 取消的原生逻辑尺寸、帧缓冲尺寸和位置回调。鼠标继续使用原版 `MouseHandler` 的 GUI 坐标换算，不能按本机 DPI 硬编码倍率。这个补丁仅属于 gametest，不进入生产模组。

鼠标隐藏回归使用 `mcvulkanrt.manualGeometryCheck=true` 与 `mcvulkanrt.geometryOutput=<绝对路径>`：6 种尺寸（含 2560×1490）×3 种 GUI 缩放×9 个点。它先检查 GLFW 与 MC 尺寸，再通过实际注册的回调注入测试点，验证原版鼠标处理器的悬停和按钮命中；隐藏测试仅模拟焦点，不操作系统鼠标。该测试覆盖窗口变大、缩小和恢复尺寸；不把它称为可见窗口的最大化或跨显示器 DPI 人眼验收。

## API 8 隐藏 GPU 回归

先运行 `tools/Prepare-NativeTests.ps1`，构建结束后再运行 `tools/Start-AcceptanceSuite.ps1 -Descriptor <本轮 launch.json>`。准备阶段只导出描述文件，运行阶段由 `rtrenderer_jvm_host.exe` 启动 JUnit，不能用普通 Gradle Test worker 初始化 RTXPT。所有窗口隐藏，构建与 GPU 串行，沿用 10 GiB 进程树上限和 GPU 采样。

可用 `-TestClasses top.ceroxe.mcvulkanrt.renderer.NativeSmokeTest` 先跑共享导入冒烟；多个类用逗号分隔。不指定时执行全部 native 标签测试。摘要和 XML 在本轮 `reports`，无测试、跳过、失败、异常均返回失败状态。

通用视觉回归继续覆盖纹理动画、顶点 alpha、资源重载首帧、叶片覆盖及多层相关性、动态彩光、月光、原生响应和法线、帧图元及退场、GL 重建与运动。测试通过生产 `LightingFrameCopy` 导入真实共享纹理后读回；CPU 读回只属于验收。

旧 Vulkan 私有 ABI、旧 shader 实现逐字对照及 TLAS mixin hook 测试保存在 `src/api5Reference/test` 和 `src/api5Reference/gametest`，不加入 API 8 编译。通用 TLAS 代际证书的 CPU 测试仍启用。这些归档不代表 API 8 画质验证通过，必须看实际 native 回归结果。

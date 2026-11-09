# V4 人工与隐藏窗口验收（API 5.0.0）

先用 tools/Prepare-AcceptanceSuite.ps1 准备，构建退出后再用 tools/Start-AcceptanceSuite.ps1 启动。每轮使用新输出目录，不覆盖历史证据。构建与 GPU 测试串行，进程树上限 10 GiB。

- HiddenFastFlight：隐藏窗口；NORMAL 种子 20261025，原生创造飞行，视距 12、模拟 5、时间 9000、晴天冻结。默认 2560×1600，1.0.1 起 RT 除数 3，可用 `-ShadowScale 2` 显式复测历史精度。
- WindowedManual：可见窗口。采样后停止自动移动，释放测试输入，交还键鼠。H 显隐 HUD；看完直接关窗口，也可创建该轮 inspection-finished 文件结束。
- LightingCorrectness：隐藏窗口光照检查。

准备参数：-Suite、-OutputDirectory、-Width、-Height、-RenderDistance、-ShadowScale、-JvmHost、-GradleExecutable、-InitScript。原生启动器可从 RTR_JVM_HOST 或本机安装目录发现；描述文件校验其 SHA256。它仅负责启动 JVM，渲染依赖严格校验为 API/core/nvidia 5.0.0。

当前路线固定全高 1/3：只缩小阴影遮罩，不按距离降低采样密度；GPU 保持原来的单次阴影追踪和提前提交。自适应预算、接收面队列、同帧重建和原生深度交接已从生产源码及测试入口移除。保留全部非介质视觉修复、资源快照复用和生命周期校验。

内部计时通过 mcvulkanrt.componentTiming=true 开启，mcvulkanrt.componentTimingFile 保存 CPU 阶段耗时与工作量。额外启用 mcvulkanrt.shadowGpuTiming=true 时，仅围绕原来的单次追踪记录非阻塞 GPU timestamp；它不改变 shader、绑定、调度数量或提交顺序。gpu.fixed.entryDependency 单列前置依赖，gpu.fixed.shade 单列追踪与着色，平均值用 CSV 的 total_ms / calls。GPU 时间不能与 CPU 包含等待的阶段直接相加。

启动：tools/Start-AcceptanceSuite.ps1 -Descriptor <本轮 launch.json>。人工验收额外传 -ShowWindow -TimeoutSeconds 0。准备命令不会打开游戏。

代理等本机设置由调用进程提供，不写入仓库。

只有用户明确要求“人眼验收”才启动可见窗口。快飞、摇头、光照正确性和鼠标坐标回归一律隐藏运行。

启动器在开跑前保存三次 GPU 占用采样至 `gpu-before.csv` 和 `reference-policy.json`。任一次占用大于10%，或无法读取占用，则本轮标为 `internal-work-only`，继续追踪内部工作量与正确性，延迟和 FPS 绝对值不作性能参考。三次均不超过10%才具备性能参考资格；这不保证其他负载完全一致。不能用测试过程中的高 GPU 占用代替开跑前采样。

运行期间由独立 `nvidia-smi` 进程每秒写一条 `gpu-during.csv`：时间、GPU/显存占用、核心/显存频率、功耗、温度、显存用量、频率限制位、功耗上限/硬件过热/电源制动/软件过热状态。不进入游戏逐帧回调，启动器退出时关闭采样进程。没有 NVIDIA 工具或采样失败时仍继续游戏，错误保存在 `gpu-sampler-errors.txt`。占用率只表示驱动采样窗口内的活动，不能单独证明 RT 单元、显存带宽或整个 GPU 均已满载。

人工窗口接管后，`ManualWindowFocusMixin` 恢复 Fabric GameTest 取消的原生逻辑尺寸、帧缓冲尺寸和位置回调。鼠标继续使用原版 `MouseHandler` 的 GUI 坐标换算，不能按本机 DPI 硬编码倍率。这个补丁仅属于 gametest，不进入生产模组。

鼠标隐藏回归使用 `mcvulkanrt.manualGeometryCheck=true` 与 `mcvulkanrt.geometryOutput=<绝对路径>`：6 种尺寸（含 2560×1490）×3 种 GUI 缩放×9 个点。它先检查 GLFW 与 MC 尺寸，再通过实际注册的回调注入测试点，验证原版鼠标处理器的悬停和按钮命中；隐藏测试仅模拟焦点，不操作系统鼠标。该测试覆盖窗口变大、缩小和恢复尺寸；不把它称为可见窗口的最大化或跨显示器 DPI 人眼验收。

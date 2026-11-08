# 第三版固定验收证据

最终版本 0.3.1，RTRendererAPI 5.0.0；2026-10-26 用户验收功能、地下火把遮挡和当前性能，要求停止性能优化并保存数据。

- `v3-api5-gpu-selection-motion-retry.log`：最终 2560×1600 移动对照，RT 286.35 FPS、P99 12.675 ms、P99.9 18.976 ms、最大 30.523 ms；原版 724.58 FPS。对应原始逐帧数据在 `benchmark/`。JFR 随 GitHub Release 的证据包保存，不放入源码树。
- `v3-api5-surface-final-lights.log`：普通测试、真实 GPU 和方块光源验证。
- `v3-underground-torch-recheck.log`：火把、萤石、岩浆及动态红石灯验证。
- `torch-support/`：同一火把石柱 → 玻璃柱 → 恢复石柱的对照图和成功日志。18,657 个被检查的地面阴影像素解除遮挡；恢复石柱后阴影回来。
- `v3-release-validation.log`：最终构建、日夜、缩放和资源重载回归。

这些是指定场景、指定硬件与系统负载下的观测，不代表两倍以内、任意场景无慢帧或完整路径追踪。当前点光源近似、场景覆盖边界见仓库 README 与 VALIDATION。

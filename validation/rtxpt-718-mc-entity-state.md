# MC 同帧实体状态复用验证

2026-11-06。配套 MC 修改已通过主源码、gametest 编译、78 项 CPU 单测和真实 Fabric 隐藏窗口定向验收。运行依赖仍为已发布 API **7.1.7**；这里不是 7.1.8 API 验收，也没有测量帧率收益。

## 代码原因与修改

MC 26.2 的 `EntityRenderer.createRenderState(entity, partial)` 会依次提取实体状态并调用 `finalizeRenderState → extractShadow`，后者扫描脚下方块准备原版圆影。本项目 `ClientDynamicLights.capture` 原先为 intrinsic 纹理颜色和 emissive layer 分别调用这条完整链，同一实体最多重复两次。

新增 `EntityLightStates`、`EntityLightStateMixin` 和 `EntityLightExtractionMixin`，在原版世界提取阶段观察真正使用过的同帧状态。槽位属于实体；仅实际请求过灯光状态的实体参与，避免普通非发光实体的每帧 map/包装对象。复用必须满足 world、frame、renderer、partial 一致，帧末解除引用。第一次查询、第一人称或离屏实体仍用原版状态提取，内部查询独占的 scope 仅跳过 `extractShadow`，不取消原版渲染的阴影准备。颜色与所有 emissive layers 共用一次状态，实体冻结时使用与原版提取相同的插值时间。

本项针对重复 CPU 工作。旧移动场景动态灯光整体均值约 0.1ms，不能用该改动宣称解决 GPU 光照或持续帧率的大头。当前主要帧率修复由 API 子代理处理实际 MC 的 `VISIBLE_GROUP_CHANNEL_MAX` 查询路径。

## 实际验证

- 主源码、gametest 编译通过；78 项单测，0 失败、0 错误、0 跳过。
- 真实 Fabric/MC 同帧查询返回原版同一个状态对象；不同 partial 和下一帧不复用。
- 内部查询 `shadowPieces=0`；随后的普通原版提取 `shadowPieces=9`，证明圆影回退仍可用。
- 窗口从创建起隐藏；未置前、未改启动器或玩家存档。进程树峰值 3.030GB。
- 初始 GPU 占用 39%，只判断功能；没有 FPS 或毫秒收益结论。JVM 使用 `CICompilerCount=2`。

首次 2GB Job 中编译通过，但单测执行器因有效内存上限不足发生 Windows 1455 提交失败；8GB Job 重试单测通过。首次客户端用例错误地等待不会从服务器同步到客户端的实体 Tags，尚未进入生产断言就超时；改用实体网络 ID 后定向验收通过，重试没有修改生产代码。以上失败未计为通过。

原始运行日志、单测 XML、源码 hash 和结果在 `rtxpt-718-mc-state-evidence/`。尚未执行这项改动的实体丰富场景性能对照，也未做最终打包或部署。

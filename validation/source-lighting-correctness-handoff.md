# 光源与阴影一致性修复

用户最新明确要求“给我回到旧版的效果”。本批恢复旧版 direct shader 的计算，补回人物／离屏实体阴影，停止新增物理响应模式。不得将 ACTIVE、光源数量或 CPU 检查代替图像验收。主代理只改 MC，API 生产源码由 api_movement_root 独占。没有部署或 GitHub 上传授权。

## 路径和当前制品

- MC：`<local-root>/code/MCVulkanRT`。
- API：`<local-root>/code/APIs/RTRendererAPI`。
- MC 源码：`<local-root>/scratch/mcvulkanrt-mc-26.2-RT-TEST-cfr`。
- API 四模块：Maven Local 7.2.0-rc.9。
- 已接受的 projection/cache 候选：`<local-root>/code/APIs/RTRendererAPI/build/reports/host-contract/host-contract-overlay.jar`，SHA256 `a92e68d6470dd5dd1434d1b320af7f389dc4e21ac10e9925a3ab2650b153170a`。保留其中全部修复。
- MC 旧版计算：Git HEAD `058e168d` 的 `src/main/resources/assets/mcvulkanrt/rt/terrain_shadow.rgen`。不要调查旧 6.0.4 API。
- 当前人工客户端 `build/renderer-audit/manual-native-input/run.log` 已记录正常退出。没有运行中的人工窗口需要关闭。

## 代码证据与职责

1. 旧静态光：衰减使用距整个单位体素的 L1 距离，方向指向中心，阴影射线停在发光体素近表面，体素内表面直接可见。新 MC 的静态 BOX 使用真实 shape，API `RtrEvaluateSource` 把方向改成最近点，且 `dot(normal,direction)<=0` 全拒绝。例：地面 p=(2,0,0)，法线=(0,1,0)，光源 box=[0,1]^3，最近点=(1,0,0)，正常地面直接被拒绝。旧版中心方向 Y>0。这是明确计算差异，非性能优化。
2. 掉落物：MC 当前写死 position.y+.15、半径 .08，未使用 MC 最终 bob／spin／模型变换；API 阴影终点位于这个抽象小 BOX，而真实物品网格可能包住它。MC 负责捕获真实变换／包围；API 负责可声明的发光支持体和遮挡段语义，不能全局跳过真实遮挡者。
3. 手持：MC 当前将全部装备放在人物高度*.65的躯干中心，旧版同样近似；恢复旧效果不等于该位置已经物理正确。本批先保持旧采集语义，不另建物理模型；补回本体阴影后须实测有没有自身挡光，若失败仅定向修复该冲突。
4. 阴影：`ShadowEntityGeometry.capture` 当前无调用，且原筛选重复可见实体、漏离屏实体。MC 负责补入第一人称本体与离屏贡献，保留原版动画，不重复可见模型。
5. 亮度：旧 HEAD 修正仅对 DYNAMIC 部分做额外增亮；当前 MC 使用 CLASSIC_ALL_LOCAL，将静态直线估计也送入12倍增亮，违背旧版“静态光已烘焙”的修复。本批恢复 DYNAMIC_ONLY 原公式及全部系数，不自行降低常数、不新增 HOST_RESPONSE。旧版仍是经验修正，不宣称恢复后具有物理真实性。

## API 本批完整目标

- 保持原 BOX 最近点声明行为兼容；新增 `SparseLightSource.Visibility`：`NEAREST_POINT`（默认）、`CENTER_BOX_SUPPORT_V1`、`CENTER_SPHERE_SUPPORT_V1`，通过 `withVisibility` 显式选择，不扩大上传96B stride。
- 静态：MC提供单位voxel，L1衰减距AABB最近点，方向向中心；receiver位于发光体内／表面外.005内直接可见，否则 normal·direction<=.0001拒绝；阴影终点=中心距离－沿中心方向的发光AABB近表面距离－.004，<=.005直接可见。立方半宽.5时必须等价旧 `.5/max(abs(direction))`。
- 动态：衰减距radius AABB，方向向中心；distance<=radius+.005直接可见，否则同半球判断；阴影终点=max(.002,distance-radius-.004)，不能改为AABB slab。起点normal*.003、rayMin=.001遵守旧版。保持level/15强度与range=level。
- 不新增响应表／物理模式，不恢复GI／RR／beauty，不引入全分辨率宿主G-buffer。此前尚未编译的HOST_RESPONSE源码已定向撤回，不进入候选。
- 所有 composition／region／树剪枝／CPU oracle 和 GPU executor 对新语义一致；withLayer/withComposition/withAttenuation等保留visibility。非新模式维持原契约。
- 保留 host-contract 候选的所有投影、预算和生命周期修复；交付可在 MC 前置使用的统一覆盖层／必要 native 制品、身份和接入用法。不发布、不 push、不改 MC。

## 验收与效率

- 仅针对新增／失败项测试，不重跑已过无关矩阵。给出共面地面、内部／表面、发光实体自身网格、体外遮挡、RGB max、与旧GLSL独立公式对照的解析CPU oracle及必要GPU图像证据；不以两个同实现结果相同冒充正确性。
- 第一轮先简短回复已确认根因、采用契约和预估构建规模；随后一次实现完整本批。主代理同时做 MC，不重复查／跑 MC。
- 重型构建串行，总进程树≤10GiB；先通知主代理开始重型构建以便避让。UTF-8，联网使用会话指定的本机代理，不写入项目。
- 收益仅报告实测，当前不跑完整 API 性能矩阵。MC 后续使用相同快速飞行路线，报告静止／快速飞行 FPS 与平均／P95步骤耗时；初始GPU>10%则绝对FPS只作观测。

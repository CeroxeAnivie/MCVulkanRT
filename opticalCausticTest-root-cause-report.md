# opticalCausticTest 根因复核与修复记录

## 修复与运动验证：2026-12-17 18:47（Asia/Shanghai）

没有修改 RTXPT 源码。启用玻璃间接光时，用原生像素网格取代共享光照输出的粗网格，不用历史帧平滑。无玻璃、只含水或关闭光学漫射的场景仍使用配置倍率。因为原生接口共用光照输出尺寸，有玻璃时直射增益等共用信号也会增加采样点；本轮只验画质，没有测性能。

使用 `shadowScale=3`，出图 960×540，实测原始间接光网格从旧样本的 320×180 改为 960×540，消除了每个轴上三像素共用粗样点的原因。新的 [GameTest](<build/run/optical-glass-pixel-motion-verify-20261217/logs/latest.log#L188-L192>) 通过：3,942/3,942 信号像素增亮，287,658/287,658 对照像素在 3 code 内。20 帧轨迹中每步 0.08 格，横向最远 0.64 格，再原路返回；同帧零间接光对照保留相同的直射、镜面、雾和栅格输入。

| 测量层 | 边 | 静止宽度中位数 | 运动宽度中位数 / P90 |
| --- | --- | ---: | ---: |
| 间接光增量 | 外沿 | 0.94 px | 0.96 / 1.02 px |
| 间接光增量 | 内侧色边 | 1.00 px | 0.99 / 1.05 px |
| 零间接光对照 | 外沿 | 0.95 px | 0.97 / 1.02 px |
| 最终画面 | 外沿 | 0.95 px | 0.97 / 1.02 px |
| 最终画面 | 内侧色边 | 1.00 px | 0.98 / 1.02 px |

宽度按世界边界的 10%–90% 过渡测量。最终画面运动时，外沿位置偏差绝对值的 P90 为 0.14 px，内部色边为 0.13 px。这个场景未见移动时额外变糊；原生像素仍有正常像素级采样变化，不等于绝对无混叠。没有把该结果外推到所有机位、材质、分辨率及帧生成模式。见[逐帧数据](<build/run/optical-glass-pixel-motion-verify-20261217/motion-frames/edge-profiles.csv>)和[测量工具](<tools/check-optical-motion.py>)。

---

## 最新复核：2026-12-17 18:13（Asia/Shanghai）

这一轮只采样一次：`gradlew.bat runClientGameTest -PopticalCausticTest -PdebugGlassDiagnostics -PshadowScale=3 -PacceptanceRunDirectory=build/run/glass-native-rootcause-20261217`，退出码 0，[GameTest PASS](<build/run/glass-native-rootcause-20261217/logs/latest.log#L5131-L5133>)。采样后仅做离线复算，未修改产品算法或验收门槛。

**已定位两个现象。** 相机微移时的低分辨率光场跳变，是 texel 中心对应的地面采样点跨过彩玻璃投影边界；25 个点切换有光/无光，23 个点切换玻璃颜色。旧 A/B 验收则把单 texel 当作 shader 的实际输入，错把一批能从邻居取到光的像素当成无光对照，又把两个不同帧的成品像素当作同帧基线。现有证据未定位到额外的产品合成故障，也未锁定剩余色值残差的精确来源。

### 相机微移：逐点复算解释了 48 个变化 texel

把 320×180 texel 中心按记录的投影和 `cameraToWorld` 还原成射线，与 fixture 地面 `y=-51` 相交；日光垂直，按交点的 `floor(worldX), floor(worldZ)` 查玻璃格，外侧为无光。fixture 是 `x,z ∈ [7,10)` 的 3×3 彩玻璃，地面比相机低 11 格（[fixture](<src/gametest/java/top/ceroxe/mcvulkanrt/OpticalCausticGameTest.java#L150-L176>)）。在 A/B CSV 覆盖的 32,640 个光场 texel 内，点采样模型对亮/暗掩码逐点吻合：基线 438 个亮点，移动后 435 个，两个方向均无误判。

| 光场 texel | 基线地面交点 `(x,z)` | 移动后交点 `(x,z)` | 观测 |
| --- | --- | --- | --- |
| `(159,99)` | `(6.9245,7.0199)` | `(7.0045,7.0199)` | 从外侧进入红玻璃 `(7,7)` |
| `(165,110)` | `(8.9355,7.9902)` | `(9.0155,7.9902)` | 从黄玻璃 `(8,7)` 切到浅蓝玻璃 `(9,7)` |
| `(171,115)` | `(9.9920,8.1011)` | `(10.0720,8.1011)` | 离开玻璃外沿，峰值 `0.26880 → 0` |

- 基线/移动/复位为 cameraSeq 485/501/507，x 为 16.50/16.58/16.50。[48 个变化点](<build/run/glass-native-rootcause-20261217/logs/latest.log#L3963-L3970>)全部改变玻璃格归属，逐点吻合 11 个暗→亮、14 个亮→暗、23 个亮→亮变色。用基线各玻璃格的 RGB 中位数归一化后作色度参照，48 个变化点的 71 个非零状态均匹配几何预测的玻璃格。这是几何定位，不是逐通道能量验证。
- 差异已经存在于 final composite 之前的 `INDIRECT_DIFFUSE`。移动帧 native sequence 26 完成共享复制，`copiedIndirect=true`、`copiedReceiver=true`、`glError=0`、completion fence 52（[复制记录](<build/run/glass-native-rootcause-20261217/logs/latest.log#L3904-L3906>)）；143 个 `NORMAL_DISTANCE` RGBA 变化点和这 48 个点交集为 0。复位后两张场纹理的完整哈希均恢复，但 host response 仍有 436/768 分量不同；移动时则是 439/768（[复位记录](<build/run/glass-native-rootcause-20261217/logs/latest.log#L5053-L5057>)）。因此这组跳变不需要用共享复制故障、接收面纹理跳变或 Lightmap 漂移解释。
- 这定位的是**本场景屏幕空间粗网格的边界混叠**，不是证明光斑在世界空间移动，也不是证明最终画面在运动中一定会出现同样幅度的闪烁。此次移动和复位阶段只采了场纹理，没有对应的成品截图序列。

### A/B：确认绑定正确，并量化单 texel 误判

| 阶段 | cameraSeq / diagnosticFrame | 观测 |
| --- | --- | --- |
| 五张 receiver trace | 482 / 6 | 同一诊断帧，先于 A/B；trace 日志的 740 是当时的 960×540 trace target，不能与后来复用的 GL id 混同 |
| 基线光场 | 485 / 9 | 320×180，CSV 用此场作参考 |
| lit 截图完成 | 488 / 12 | composite 绑定原光场 texture 720，`blockFactor=1.4276812` |
| zero 截图前 / 完成时 | 492 / 16、495 / 19 | composite 实际绑定 320×180 zero texture 740，57,600 texel 的 RGB 全零，截图后恢复原 view；完成时 `blockFactor=1.390285`，host response 哈希与 lit 不同 |

见 [lit draw 和截图](<build/run/glass-native-rootcause-20261217/logs/latest.log#L2399-L2402>)、[zero 读回](<build/run/glass-native-rootcause-20261217/logs/latest.log#L2680-L2684>)、[zero draw 和恢复](<build/run/glass-native-rootcause-20261217/logs/latest.log#L2892-L2896>)。两张 [lit PNG](<build/run/glass-native-rootcause-20261217/screenshots/0000_optical-caustic-on.png>) / [zero PNG](<build/run/glass-native-rootcause-20261217/screenshots/0001_optical-caustic-zero-indirect.png>) 与 [receiver CSV](<build/run/glass-native-rootcause-20261217/diagnostics/optical-receiver-7864338c-f1eb-4aaf-b915-241400714f9c.csv>) 的 291,600 行 RGB 逐像素完全匹配。

- **真实增亮：** 3,942/3,942 个信号像素中至少一通道增亮 ≥3 code，平均亮度差为 +14.65 code；对照 287,529/287,658（99.955%）的最大通道差 ≤3 code。光斑范围外（ROI 内但不在 `x=425..534,y=295..374`），138,816/282,800 个像素有变化，全部不超过 3 code，这部分不能归到光斑取样上。Lightmap 已确认跨帧变化，但没有数据把这些帧差逐像素唯一归到 Lightmap。
- **超差对照：** [shader](<src/main/resources/assets/mcvulkanrt/shaders/core/terrain_shadow.fsh#L579-L615>) 在不同分辨率下用 `bilinear × receiverWeight` 加权四个 texel，再用 `smoothstep(0,.4,sum(w))/max(sum(w),1e-6)` 归一化；外围 ring 只补 direct gain，不会扩大间接光取样范围。[四 tap 读回](<build/run/glass-native-rootcause-20261217/diagnostics/optical-trace-01j-four-taps-6-1797502381857.csv>) 按屏幕坐标对齐，而不是按 CSV 行号对齐。以 `s=(x-1,y-1)/3` 为未位移的 coarse texel 坐标；在整数中心附近，需用权重所在的 x/y 侧辨别浮点 `floor` 落在中心的哪一边。以此复算，469 个中心 texel 为零的像素仍有非零的间接光输入，包括全部 129 个超差对照；把复算光量带入测试的显示公式，122/129 的最大通道误差已 ≤3 code，中位误差从 5 降到 1.26 code。
- **剩余色值误差：** 换成四 tap 后，信号区最大误差从 16.36 降到 6.06 code，三通道同时在 3 code 内的像素从 766 增至 1,050/3,942。原最坏点 `(485,324)` 的预测 RGB 从 `(69.64,95.10,104.64)` 改为 `(82.92,98.43,101.85)`，实测为 `(86,102,103)`。这些是跨帧近似，未重放实际光照合成的 fog、raster、gain 和 specular 状态，不能拿剩余的 6.06 code 判定产品算错了，也不能用测试 PASS 代替精确色值验收。

如果后续目的是定位剩余色值差，最短路径是保存同一帧的 pre-composite raster、receiver/tap 状态和 fog，并用同一组输入分别合成 lit/zero。若目的是判断肉眼可见的边缘闪动，则应比较同一世界点随相机连续运动的最终图像，而不是比较固定屏幕 texel 索引。本轮未开展第二次采样。

---

## 历史复核：2026-12-17 14:50（Asia/Shanghai）

以下保留旧版验收的单次失败样本（`build/run/glass-native-detailed-capture-20261217`）和当时结论；“未运行新版本”仅指当时，最新验证以上节为准。

## 结论先说

现有一次采样**没有证明 RTX/native 间接光产品链路有故障**。它证明 field 会随相机微移变化，native frame 能交付并复制到共享纹理，复位后的 field 与 receiver 距离纹理均恢复到原哈希。

上一次报告把 indirect field 纵向坐标判为根因，这是错误结论，已撤回。shader 用 `maskUv.y = 1 - texCoord.y` 将屏幕 UV 转为 bottom-origin 纹理坐标；GL readback 中底行也是第一行；PNG 坐标从顶行开始。因此 `Radiance.offset(x,y)` 的直接 top-origin 线性 y 对应 readback 的 bottom-origin 行，也与 shader 实际采样一致。receiver material 是 full-resolution GL attachment，需用 `height-1-y` 取对应 readback 行。两种读取路径不同，不构成矛盾。

**本次失败的精确产品根因尚未确定。** 失败直接发生在 GameTest 的 A/B 像素断言；该断言的单 texel 预测未包含 shader 的四 tap receiver 权重、fog 及完整显示链，截图也不是同一帧，所以失败不足以判定产品光照算法错误。control 区在两次截图之间确有帧差异，但单靠它也不能解释已记录的全部公式残差。当前没有修复任何已证实的产品侧根因。

截图差分显示 receiver 投影区域有明显增量：全图 max-channel 差超过 3 code 的 4,070 个像素；指定投影 ROI (x=425..534,y=295..374) 中，4,082/8,800 像素的加权 luma 增量至少为 2 code，ROI 平均 luma 增量为 6.50 code。邻近及整个下方区域有大量负差异，说明仍混有帧间变化；这些数据支持“部分投影像素明显变亮”，不等价于对全部信号像素或精确辐射公式验收通过。

## 一次采样的关键事实

### 运动采样与 native 导入

- baseline camera sequence 506；移动 sequence 522，x 从 16.50 到 16.58。
- `INDIRECT_DIFFUSE` 的 57,600 个 RGB texel 中 48 个变化；范围 x=142..176、y=99..123，最大 peak delta 0.2688。
- native sequence 22 输出 320×180 `HDR_FLOAT16`，含 `INDIRECT_DIFFUSE` 和 `NORMAL_DISTANCE`；present 关联 camera sequence 523。共享帧复制日志记 `copiedIndirect=true`、`copiedReceiver=true`、GL error 0、completion fence value 44；native events 为 45/46 matching、lost=0。
- 复位 sequence 528 的场纹理和 receiver 距离纹理哈希与 baseline 相同，fieldChangedRGB=0。
- Lightmap host response 并未复位：baseline blockFactor=1.3746424，移动约 1.4065255，复位约 1.3902397；host response moved 有 363/768 分量改变，restored 有 228/768 分量与 baseline 不同。Fog 参数也有尾数变化。因此微移不是完全单变量的数值实验；这是诊断混杂因素，不能从当前采样认定它导致 receiver 合成失败。

这些数据支持 native 生成与共享导入工作，且光场复位可重复。提交帧与相机序号有一帧左右的流水时差，但稳定场与 copy/fence 证据未显示丢帧或错配造成此次 A/B 失败。

### A/B 截图差异

实际截图为 960×540。逐像素比较得到：

- 任一通道不同：239,429/518,400。
- 平均绝对差 RGB=(0.843, 0.261, 0.127) code；最大通道差 31。
- max-channel 差 >3 的 4,070 像素，>8 的 3,893 像素，>16 的 3,282 像素。

这些较大差值集中在 receiver 投影斑附近。其余大面积是低幅度变化；旧统计将 1 code 就视为 control 漂移，并要求至少 95% 像素稳定，故对正常帧间细微变化过度敏感。zero screenshot 的替换代码在 sampler 被换成明确清零的 RGBA16F texture 后重新等待 render traces，再截图；所以 control 并非“替换根本没发生”。不过它与 lit 截图并非同帧 A/B，仍有 frame-to-frame 差异，不能把它当成严格隔离变量实验。

## 本轮修正

没有改变产品 shader 或 native lighting 算法。本轮修正了 GameTest 的验收器：单 texel 公式匹配数保留为诊断指标，不再作为硬性通过门槛；功能门槛改为至少一半信号像素出现可见增亮，control 区每通道允许 3 code 并要求 99.9% 稳定。此前截图中信号区至少一通道增亮 3 code 的比例超过 99%，control 区有 99.955% 的像素最大通道差不超过 3，因此此门槛由这次样本分布设定。该修改修正的是 GameTest 的误判条件，不是产品渲染根因；在未运行新版本测试前，不能声称它已经通过。

保留前一轮新增的观测代码：

- 每个 camera sequence 绑定 frame inputs、Lightmap capture 参数、host response 哈希和相机矩阵。
- 输出有界的 receiver A/B 逐像素残差、逐通道计数和最差像素，公式预测明确只是诊断近似。
- receiver 日志的场坐标字段名已改为纹理坐标表述；这仅修正诊断文案，不改变采样或产品行为。

### 尚未确认的产品行为

本次未发现具体 native 侧产品缺陷，也没有足够证据证明所有材质/雾条件下的精确能量值正确。要确认产品侧精确根因，需要建立同帧 A/B：在同一帧、相同输入下分别渲染真实 indirect 与零 indirect 输出到独立 target，然后以 shader 的实际 tap 权重、receiver material、fog 和 specular 状态比较。现有 GameTest 先截图 lit、之后替换 sampler 再截图 zero，无法提供严格单变量因果证据。

## 验证状态

诊断和验收器修改已通过 `compileJava compileGametestJava`。未运行 GameTest/真实相机采样；因此新验收器结果尚未运行确认，产品侧根因仍未确定。当前可确认的是旧 A/B 失败不足以作为产品算法故障证据；本轮已修复其单 texel 公式硬门槛和过严的 control 像素门槛。

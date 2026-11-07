# 放置、手持及掉落光源亮度一致性

日期：2026-11-06。当前工作区直接修改；未切分支、未建 worktree。API 7.2.1 已先全量上传 GitHub、再发布 Maven Local，主线已接入并完成下述定向验证；不代表人工视觉验收已通过。最新要求为默认隐藏验收，不显示、不置前、不抢焦点，不使用 computer-use。

## 已定位的代码根因

1. 放置光源已经烘焙进 MC 原生 lightmap；旧 `DYNAMIC_ONLY_V1` 又对动态光源单独套 `12 * max(D-B,0) * (1-B)`。两种身份不是同一条亮度曲线。
2. `direct_lighting.fsh` 后加的高光 shoulder 根据底图压低增亮；静态光源早已写进底图，动态光源才经过该压缩，进一步产生身份差异。
3. 静态单位格 BOX 的半径为 0.5，动态物品原来把 0.08 同时用作照明 BOX 和阴影支持；最近点 L1 距离不同，即使同等级也衰减不同。
4. 原 compact 增益最多 15.65。原生夜间最低响应约几个 UNORM8 码值时，达到放置光源响应可能需要超过 15.65；只改公式仍会被编码封顶。
5. `EmissionMaterials.item` 在取得 BlockItem 的原生发光等级后仍扫描物品 quad，并允许更高的显示材质自发光覆盖它。原代码因此允许同一个方块物品与放置状态采用不同 level/rgb；是否某个具体物品触发需运行时观察，不能只凭此分支声称已实测火把等级。

## 当前实现

- `NativeLightmapResponse.table` 按 Minecraft 26.2 `assets/minecraft/shaders/core/lightmap.fsh` 顺序计算 16×16 RGB：`level/(4-3*level)`、已解析 block/sky factor、block tint 的抛物线混合、ambient/night vision 最大值、boss 暗化、darkness、clamp、共同 RGB notGamma 比例、brightness 混合、RGBA8_UNORM 量化。表布局 `(sky*16+block)*3+channel`，768 float，3 KiB。
- `MinecraftLighting.capture` 复用现有 `LightmapCaptureMixin` 和原生 `LightmapRenderState`。不另算时间、天气、夜视或 gamma；响应值属于原生显示乘数域，不做 sRGB 解码。先比较 resolved 参数，再比较实际量化表；只有表真的变了才生成新的不可变 API 对象。
- `MinecraftScene.prepareAttributes` 随 attribute publication 独立发布表。无网格更新、无场景 revision、无 GPU 读回。首次未捕获原生表时 renderer 等待，不提交未初始化响应。
- API `HOST_RESPONSE_RATIO_V1` 使用同一宿主响应 `response(target)/response(original)`。有静态覆盖时使用统一可见 local；缺少静态候选时保留原生 baked B，与动态取最大值。天空遮挡改变 S，再从同一张响应表取值。可见度及雾只将修正收敛到 1。API 内部检查静态覆盖必须发生在遮挡前，不能把被挡住的源误判为缺失。
- 动态源现在使用与放置光源相同的半宽 0.5 照明支持；通过通用 `withVisibility(CENTER_SPHERE_SUPPORT_V1, radius)` 单独保留物品实际阴影支持半径。未把物品阴影支持扩大成整个单位格。主副手及掉落物仍取实际提交/实体位置。
- `EmissionMaterials.item` 对可放置的 BlockItem 和 BucketItem 直接使用对应原生方块/流体 Emission；不再被物品显示材质覆盖。不可放置物品继续使用已有模型发光解析。
- 单张 RGBA8 保留，改用显式 `COMPACT_RESPONSE_UNORM8`：neutral=128，低段 `128*g`，高段 `128 + 127*log(g)/log(255)`，最大 gain=255。GL consumer 严格要求此编码，按对应逆函数解码。旧 API 编码与旧模式语义保留。
- 最终合成直接 `nativeColor.rgb * gain`；移除动态专属高光 shoulder。原生响应已经包含饱和及 gamma，白天饱和 lightmap 的目标/原始比值就是 1。

实际 MC lightmap GPU 纹理可以取得，但当前 API 单 RGBA8 输出只包含 gain，不包含原始 B/S 与目标等级；GL 合成端无法仅凭该输出重新查原生纹理。API 没有 MC GL lightmap 输入导入接口。3 KiB CPU 表避免额外 GPU 回读、输出平面与场景重建。

## 定向验证

主代理已在 API 7.2.1 Maven Local 发布后串行执行。本批 API 最终 GitHub 提交为 `353751c81140f4ba598d9f97dfeab27f3741d94b`；生产源码首次上传提交 `e14289c161061820cc7d7fb509f5703be581423b` 在发布之前。API 28 项身份核验通过，主线四主 JAR 与 `verifyRendererRuntime` 均一致；无 overlay。最终 JNI SHA256：`b7faab55677bc5a16806ab00a66c6d2a00a221029e17ed7b5ccfea69b03537ee`。MC 本轮改动尚未提交，不声称已上传。

CPU：

- `top.ceroxe.mcvulkanrt.lighting.NativeLightmapResponseTest`（8 项）：原生坐标/量化、黑值有限性、gamma、天空色、夜视、boss/darkness、白天无额外高光、日夜/gamma/夜视下静态与动态目标相等、暗夜超过旧增益上限、静态缺失与零分母。
- `top.ceroxe.mcvulkanrt.lighting.SourceBrightnessParityTest`（1 项）：放置与主手/副手/掉落所用颜色、等级、强度、range、衰减、单位格支持一致，物品阴影半径仍为 0.08。
- `top.ceroxe.mcvulkanrt.renderer.DirectLightingPlanTest`（2 项）：direct-only 单平面预算、新模式、无旧 boost、最大 gain 255、新编码 neutral 与端点。

必要的新编码原生专项：

- `top.ceroxe.mcvulkanrt.renderer.NativeLightingRouteTest.compactDirectPlanProducesFreshSinglePlaneWithoutGiOrRr`，已更新首次响应 publication 及编码期望；6 个 fresh frame、单 RGBA8、GI/RR/beauty 0。

结果：MC 主源码/gametest 编译及上述 11 项 CPU 检查全部通过；Gradle SUCCESS，Job 108.882s、峰值 1.811GB。证据 `build/renderer-audit/mainline-light-response-compile/`。

原生新编码专项通过：6 个 fresh frame、单 RGBA8、GI/RR/beauty 均为 0；Gradle SUCCESS，Job 67.387s、峰值 2.772GB。初始 GPU 45%，不作 FPS 收益结论。证据 `build/renderer-audit/mainline-light-response-native/run.log`。API 自身的最终 DLL 7 帧 GPU、新旧三编码 GL、96 帧上传/12 份逐字节捕获和 32 次真实 NVRHI 碎写/逐字回读均已通过，详见 API `docs/quality/host-response-and-sparse-upload.md`。

本批只验证新改动和实际失败，不重复旧完整矩阵。隐藏快飞已启动，输出 `build/renderer-audit/mainline-light-response-fast-flight/`；初始 GPU 29%，只能报告观测 FPS。人工视觉验收待用户明确安排；若明确亮窗则采用正常地形、创造、允许指令、窗口化。

## 精度和边界

- CPU 按同一原生 GLSL 顺序计算 float，再按 UNORM8 量化；实际 GPU 浮点舍入在半码边界可能相差一个码值，未宣称做过真实纹理逐码 GPU 比对。
- 新 compact 高段的量化相对误差约不超过 2.3%；半分辨率/深度引导重建沿用现有实现。未将 CPU 契约相等称为逐像素视觉完全相等。
- 原始响应严格为 0 时，gain-only 乘法无法从严格黑色生成非零纹理信息；API 返回有限 neutral/上限，不产生 NaN。正常非零原生夜间响应不再受旧 15.65 上限限制；任意接近零的双线性响应仍受声明的 255 上限约束。
- API/原生专项不提供 MC FPS 收益；隐藏快飞深度结果单独记入 `validation/resource-update-crash-root-cause.md`，不把契约验证替代实际性能。

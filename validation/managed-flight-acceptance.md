# 托管更新修复后的隐藏正常地形验收

2026-11-07。用户先要求只做一次隐藏验收，首轮失败后明确要求“修复他再跑”；修复首帧契约后已完成一次隐藏重跑。两轮均已退出，没有CU或前台窗口操作。创造移动夹具后续修复仅编译，停在下一次客户端启动前。

## 首轮：初始化回退，未通过

- RunTag：managed-normal-flight，正式API 7.3.2。初始GPU三样本峰值2%，窗口从创建即隐藏，日志MC_AUTOMATIC_WINDOW_HIDDEN为visible=false。
- 正常地形，seed20261025，创造/允许指令，视距16，2560×1600，原版260（不限速）/VSync=false，DEEP，census/NMT/VMMap关闭。准备仅静止与300tick快飞；尚未进入任一采样窗口。
- 首个致命错误08:06:27：Continuous lighting requires SCENE_ANALYTIC without ReSTIR or radiance cache。调用RtxptNative.lightingPolicy→RtxptRenderer.submitFrame:638→TerrainRenderer.submitCurrent:254。RT回退后测试08:06:49主动报AssertionError并退出；不是JVM/native崩溃。没有OOM或预算命中证据，不能归为内存闪退。
- 代码根因：新Donut内存bootstrap先创建空场景。Java先设置CONTINUOUS，再上传首批灯光；原SetLightingContinuity调用sceneLightingActive，该执行谓词还要求sceneLights非空，误拒绝当前合法SCENE_ANALYTIC配置。原owner已分离配置合法性与本帧是否有灯执行；保留managed/SCENE_ANALYTIC/ReSTIR/cache限制与shader非空执行条件。

### 一、静止与移动FPS

|场景|旧同条件值|首轮新值|绝对差|百分比|
|---|---:|---:|---:|---:|
|正常静止|无|未采样|—|—|
|正常地形创造快飞|无|未采样|—|—|

历史人工24.05945FPS及放大化快飞成绩均非同条件基线，不拼入收益百分比。RT回退后的原版帧不能冒充RT FPS。

### 二、优化项与契约

|项目|旧同条件值|首轮新值|绝对差|百分比|
|---|---:|---:|---:|---:|
|稳定身份减少mesh上传|无|未进入移动|—|—|
|原地AS更新/clone减少|无|首个submit即失败，未观测|—|—|
|诊断分类丢失|无|frame/GPU/scene/native均0|—|—|
|采集队列末深度/高水位|无|0/10（容量256）|—|—|

### 三、步骤延迟

|步骤|旧同条件值|首轮新值|绝对差|百分比|
|---|---:|---:|---:|---:|
|RENDERER_READY CPU包含|无|10251.3948ms（1例初始化）|—|—|
|API_JOIN CPU包含|无|4121.8209ms（1例失败等待）|—|—|
|SCENE_SYNC CPU包含|无|26.1046ms（1例）|—|—|
|FEATURE_SYNC CPU包含|无|4.2659ms（1例）|—|—|
|完整进程树运行|无|68.061s|—|—|
|失败轮日志分析|无|0.201s|—|—|

单例初始化/失败延迟不当稳态mean或P95，各包含阶段重叠不可求和。Job提交峰5.178GB、分析Job0.025GB不是任务管理器内存。原始run.log、run.json、diagnostics及analysis.json在build/renderer-audit/managed-normal-flight，保留原样。

## 修复后重跑：初始化已恢复，移动夹具失败

- RunTag：managed-normal-flight-fixed，正式API7.3.3，初始GPU0%。沿首轮正常地形、创造/指令、视距16、2560×1600、DEEP、260不限速/VSync=false，隐藏窗口。没有内存专项、census、NMT或VMMap。
- 首帧已通过，静止1710帧/8.031秒：212.92 FPS，mean4.697/P50 4.443/P95 6.899/P99 10.340/max13.534ms；active1710、waiting/fallback/unexpected均0，traced1711/reused0。此静止窗口是在地面，不能当成修正后空中起点的同条件基线。
- 移动3016帧/14.954秒，原始201.69 FPS；只移动5格，要求至少64格，因此不是有效快速飞行成绩。mean4.958/P50 3.975/P95 9.092/P99 18.152/P99.9 48.863/max86.186ms；38帧>16.7ms、19帧>25ms、10帧>33ms、2帧>50ms，连续慢帧最长12。
- RT移动全程ACTIVE3016帧、fallback/waiting/unexpected均0；traced3017/reused0。最终是测试距离断言失败，BUILD FAILED/exit1；不是JVM/native崩溃。不能把Minecraft崩溃报告包装器当成原生崩溃证据。

### 一、FPS结果

|场景|旧同条件值|本轮新值|绝对差|百分比|
|---|---:|---:|---:|---:|
|正常地形静止，2560×1600|无|212.92 FPS，有效静止窗口|—|—|
|正常地形创造快速飞行|无|未取得有效结果|—|—|
|失败移动窗口原始值|无|201.69 FPS，仅5格，无效快飞|—|—|

没有同条件历史基线，不计算收益或宣称移动180 FPS达标。历史放大化/旁观者和人工24.05945 FPS不能与本轮拼接。

### 二、修复/优化项与实际证据

|项目|旧值|本轮新值|绝对差|百分比|
|---|---|---|---:|---:|
|CONTINUOUS空场景首帧契约|7.3.2首帧抛异常/回退|7.3.3首帧成功，9项JNI回归通过|—|—|
|正式Local交付|7.3.2|7.3.3，package53/53、Local75/75|—|—|
|稳定feature身份/原地AS的MC收益|无相同有效快飞窗口|本轮移动无效，不能给FPS收益|—|—|
|frame/GPU/scene/native诊断丢失|首轮均0|本轮均0|0|基数0，不计算|
|诊断队列高水位，容量256|首轮10|本轮44|+34|+340.00%|
|旧帧复用|首轮未采样|静止0、移动0|—|—|

队列两轮工作范围不同，高水位变化不代表同负载性能退化。原API微基准的owner mean−44.11%/P95−66.12%仍只是API整链CPU结果，不能转换成MC FPS收益。

### 三、步骤延迟

以下均来自失败移动窗口，保留作内部热点证据；不代表快速穿越地形的负载。单位ms，CPU包含阶段嵌套、CPU/GPU跨队列重叠，不可相加。

|步骤/口径|旧同条件值|本轮mean|本轮P95|本轮P99|本轮max|绝对差|百分比|
|---|---:|---:|---:|---:|---:|---:|---:|
|宿主API_JOIN，CPU等待/包含，3017样本|无|1.6770|3.9678|9.6298|68.7414|—|—|
|宿主BRIDGE，CPU包含，3017样本|无|1.9279|4.3162|10.2237|69.1890|—|—|
|SCENE_SYNC，CPU包含，3017样本|无|0.0733|0.0956|1.1205|7.2661|—|—|
|FEATURE_SYNC，CPU包含，3017样本|无|0.0188|0.0449|0.0792|0.9238|—|—|
|Java完整API submit，3005成功样本|无|2.0972|4.1870|9.5732|39.6011|—|—|
|native FRAME，1598采样scope|无|1.0797|1.5660|3.2946|21.0819|—|—|
|SCENE_GRAPH_REFRESH，44次|无|0.7329|1.3137|1.4558|1.4558|—|—|
|STAGING_ALLOCATE，仅2次|无|6.9256|13.5463|13.5463|13.5463|—|—|
|SPARSE_UPLOAD，219次|无|0.1633|0.2285|2.2429|16.7830|—|—|
|GPU完整NativeLightingFrameFull，3005样本|无|1.4774|2.2716|5.8257|21.3160|—|—|
|GPU NativeLightingDispatch，3005样本|无|0.6608|0.8307|0.9457|1.3850|—|—|
|GPU TLAS Update，3005样本|无|0.1354|0.1518|0.1713|1.2992|—|—|
|GPU ResourceBlasRefit，3585样本|无|0.0289|0.0426|0.0461|0.0800|—|—|

这轮剩余尖峰在API结果等待、偶发staging分配/灯光上传和完整GPU帧；单次/少样本高值不能当成逐帧平均根因。真正快飞的数据仍缺，不能据此断言移动掉帧的大头已清除或归到某一个kernel。

|执行步骤|旧同条件值|本轮新值|绝对差|百分比|
|---|---:|---:|---:|---:|
|隐藏客户端完整进程树|无可比成功轮|132.231s，失败退出|—|—|
|DEEP日志分析|无|2.338s|—|—|
|JFR证据导出|无|0.702s|—|—|
|移动精确帧窗口分析|无|1.707s|—|—|
|主源码/gametest/jar/runtime验证|无同批基线|59.605s，通过|—|—|
|飞行控制最后修改增量编译|无|6.255s，通过|—|—|
|分析器7项定向回归+重生成报告|无|1.666s，通过|—|—|

运行Job进程树提交峰7.225GB，构建1.052GB，最后增量编译1.049GB。它们是Job提交内存，不是任务管理器“内存”；本轮没有新的任务管理器内存达标结论。

## 创造快飞夹具：代码根因与已做修复

1. `ComplexTerrainBenchmark.view`原来只传到地表+16，随后等待地形与静止采样，创造能力flying尚未启用。实际日志明确从传送Y84掉到运动起点Y68。`measureMotion`才在地上设flying=true；原版`LocalPlayer.aiStep`在`onGround && flying && !spectator`时关闭飞行。它解释了日志虽然起点打印flying=true，随后却没有快飞的时序漏洞。旧日志未逐tick记录flying，不能冒称已从日志直接读取每次停飞。
2. 原`moveAndTurn`沿旁观者路线在END_CLIENT_TICK逐tick `setPos(y+1)`，绕过创造模式正常飞行动作/碰撞，服务端仍处理正常移动包。日志Y长期72.92159999847412，终点仅5格且yaw只累计约39.36°。服务端是否每次回拉没有专门事件证据，不能把39.36°直接等同已证实的纠正次数。
3. MC反编译依据：`<local-root>/scratch/mcvulkanrt-mc-26.2-RT-TEST-cfr/net/minecraft/client/player/LocalPlayer.java`的aiStep和onUpdateAbilities；`ServerboundPlayerAbilitiesPacket`只发送flying标志，不发送flyingSpeed，因此原先只改客户端`.12`也没有让两端速度一致。
4. 现在由服务端在view准备阶段启飞、设`.12`并发送原版abilities包，传到地表+40，再等待客户端收到能力且已离地；采样开始先验证，不再临时补flying掩盖时序。创造路线只用前进/疾跑/升降按键，位置交原版物理和移动包，不再硬改坐标。自动升降按键边沿间隔至少8tick，避开原版7tick双击停飞窗口；结束释放含下降在内的全部脚本按键。保留64格断言。
5. MOTION_POINT新增flying/onGround/collision/velocity，后续可区分停飞、撞墙与异常速度。分析器新增motion_validity与absolute_fps_eligible；本轮明确false。64格通过、5格拒绝、失败构建拒绝、缺结果拒绝、重复结果拒绝、生存步行兼容及真实本轮拒绝共7项检查通过。

夹具修复已编译，但没有启动第三次MC，所以不能声称运行验收通过。下一次有效正常地形创造快飞才可评价宏观修复的MC收益；新起点变为空中，旧地面静止也不冒作同条件收益对照。

## 制品与停止状态

- API7.3.3 source：3c613625222322dcb05346fa6e551931d77a3738；回执41265ac43e509b374775adaa663c960f24c6aa90。均已先推GitHub，再完成正式Local，API工作区干净。
- MC主包：`build/libs/mcvulkanrt-1.0.0.jar`，SHA256 `eadf1e2910afe1ecd5e4bce9da10c5ee6ac9c5475915a1e1a8f0c636f48ae6ad`，四模块7.3.3运行时哈希与正式Local一致。末次只改gametest夹具，不进入生产JAR。
- 原始日志、JFR、CSV不覆盖：`build/renderer-audit/managed-normal-flight-fixed`；analysis.json与movement-analysis.json为本轮分析。
- 已停下，无第三次客户端、无CU、无切分支/新worktree、无部署玩家目录。

## 追加授权后的真实快飞：移动成立，终点重开失败

用户追加“快修啊，修到数据有效为止”覆盖上述停止点。2026-11-07隐藏运行managed-creative-flight，API7.3.3，初始GPU1%，同正常地形/创造/指令/16视距/2560×1600/DEEP。修复后的夹具从Y108空中开始，所有50tick运动点均flying=true/onGround=false/collision=false；300tick位移709格、转向72.00165°，没有降低64格断言。

### 一、FPS表

|场景|旧同条件有效值|本轮值|绝对差|百分比|
|---|---:|---:|---:|---:|
|空中静止|无|249.38 FPS|—|—|
|创造快速飞行709格|无|39.96 FPS，移动窗口成立但整轮失败|—|—|

旧212.92是地面静止、201.69仅移动5格，两者均不能作本轮同条件收益基线。静止2004帧/8.036s，mean4.010/P50 3.615/P95 6.185/P99 11.457/max20.397ms。移动636帧/15.914s，mean25.023/P50 21.348/P95 58.916/P99 89.338/max135.526ms；432帧>16.7ms、243帧>25ms、136帧>33ms、48帧>50ms，最长连续慢帧59。移动ACTIVE636，waiting/fallback/unexpected均0，traced637/reused0。

### 二、修复项和有效性

|项目|上一失败夹具|本轮|绝对差|百分比|
|---|---:|---:|---:|---:|
|300tick实际位移|5格|709格|+704格|+14080.00%（仅运动有效性）|
|运动转向|约39.36°|72.00165°|约+32.64°|不作为性能指标|
|RT旧帧复用|0|0|0|基数0，不计算|
|诊断四类丢失|均0|均0|0|基数0，不计算|
|整轮成功|否：位移断言|否：终点重开属性buffer分配失败|—|—|

移动后08:37:28场景收敛成功：1057chunks、3662mesh、3318040 triangles、6636080 vertices。保留原native/RT终点截图往返，08:37:30关闭后重新创建renderer，08:37:38 CreateCommittedResource(Native receiver attributes arena)报HRESULT0x8007000e，随后RtxptNative.frame抛IllegalStateException，等待ACTIVE断言超时，BUILD FAILED/exit1。没有通过删重开检查或放大内存上限掩盖失败。API原负责人继续查通用arena/更新链路根因并修复，MC不擅自改API生产源码。

### 三、步骤延迟

精确移动637个frame identity均有frames.csv，无缺失。CPU包含阶段嵌套，API_JOIN是等待结果，不等于纯API CPU独占；GPU与CPU不可相加。native scope仅滚动留存部分，FRAME9/submit54个scope，不用这些scope的self合计除637冒充完整平均。

|阶段/口径|旧同条件值|本轮mean ms|本轮P95 ms|本轮max ms|绝对差|百分比|
|---|---:|---:|---:|---:|---:|---:|
|宿主API_JOIN，637帧|无|14.87|40.56|124.60|—|—|
|owner完整工作，637帧|无|15.0235|40.6518|124.7346|—|—|
|Java完整API submit，637帧|无|13.7514|37.5719|118.5705|—|—|
|宿主TERRAIN_SYNC，637帧|无|1.28|4.33|23.21|—|—|
|GPU完整NativeLightingFrameFull，637帧|无|7.07|18.88|48.54|—|—|
|GPU实际NativeLightingDispatch，637帧|无|0.92|2.11|2.52|—|—|
|GPU TLAS Update，637帧|无|0.15|0.30|1.21|—|—|
|native SPARSE_REGIONS，仅9次留存|无|18.42|68.65|68.65|—|—|
|native SPARSE_UPLOAD，仅9次留存|无|13.82|22.60|22.60|—|—|
|整场进程树|无|136.593s|—|—|—|—|
|DEEP分析/JFR导出/精确移动分析|无|3.124s/0.758s/1.558s|—|—|—|—|

Job提交峰9.712GB（十进制），不是任务管理器内存。现有限制脚本用9.5×1e9字节树预算和0.5GB宿主预留；峰值接近/超过该值且资源分配返回E_OUTOFMEMORY，预算拒绝与实际资源需求仍需结合代码/失败证据确认，不能仅据一个HRESULT说是显存用尽。

原始run.log/run.json/JFR/CSV、analysis.json/movement-analysis.json全部保存在build/renderer-audit/managed-creative-flight；分析器motion_validity与absolute_fps_eligible仍为false，理由为整轮未成功，不把709格之后的失败签成验收通过。

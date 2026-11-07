# 原生资源修复：第二波真实客户端与全链路对照

## 本轮身份与结论

2026-11-07，仅一次隐藏正常地形／创造模式快速飞行，渲染距离16，2560×1600原生底图、1280×800直接光、单UNORM8增益、GI0、RR关闭。初始GPU5%，VSync关闭、原版260表示不限速、有效节流NONE。API正式Maven Local8.0.0，源码7c26bc79fa54437a36478c95874cafe395ebcec0，DLL40aef07aa801cc5647455ff1e339f2d34fe286ccdca0b786034ac6ae757b7962。游戏宿主PID8952。本轮正常退出、快飞709格／300ticks，独立探针371帧，JFR边界覆盖372个诊断帧；无旧帧复用、fallback或waiting，诊断丢失为0。

**本轮仅证明该负载正常完成；移动180FPS和工作集5GB均未达标。** VMMap/jcmd增长快照14:32:50.606Z–14:32:53.685Z与快飞14:32:39.602Z–14:33:03.215Z重叠3.079秒。以下FPS和时延保留原始观测，不删除慢帧、不扣除采集时间、不宣称干净收益。解析器现分别记录GPU基线合格与快照干扰，absolute_fps_eligible=false。

## 一、静止与移动

|窗口|旧FPS|新FPS|绝对差|百分比|新平均ms|新P95ms|
|---|---:|---:|---:|---:|---:|---:|
|静止|未完成同条件旧窗|176.02|不计算|不计算|5.681|12.908|
|快速飞行|未完成同条件旧窗|15.72|不计算|不计算|63.603|155.613|

V3记录286.35移动FPS（API5.0.0、约700–895mesh、距离12）；本轮距离16且保留实体、透明和离屏贡献，RT sections1360→4340。旧崩溃负载未完成等条件窗口，因此不以286.35或其它历史版本算本批收益。

## 二、内存与修复项

GB采用10^9字节。旧值来自包含真实崩溃的管理员录制；旧负载提前失败、新负载完成，以下是各自全程峰值观测差，不是等工作量AB。

|指标|旧GB|新GB|新减旧GB|变化|
|---|---:|---:|---:|---:|
|宿主工作集（任务管理器口径）|4.383257|6.004462|+1.621205|+36.99%|
|宿主私有提交|9.266844|8.678466|-0.588378|-6.35%|
|进程树提交|9.500762|9.047618|-0.453145|-4.77%|

|修复项|修前|本轮实际证据|结果|
|---|---|---|---|
|Tracy|真实峰值分配643829760B|官方TRACY_ENABLE=OFF已进入正式DLL|保持自有HUD/CSV/DEEP|
|属性退休|稳定帧不再轮询，闲置binding强持有|全程35次DriverRelease，共释放1211987456B；CPU实际NVRHI生命周期夹具通过|并非527MB类别全部为泄漏|
|完整beauty首帧|创建direct不使用的beauty/baker/debug资源|46帧合同首帧lean=1/complete=0，8张输出逐字节一致|真实客户端工作集仍超5GB|
|无用SL服务|无条件加载、初始化|运行模块采样SL/NGX列表为空|仅本NONE/direct会话，不代签FG/RR会话|
|实际稳定性|旧宿主native malloc失败退出|本轮exitCode=0，MC_FAST_FLIGHT_CHECK_OK|一次通过，不等于长期压力已通过|

同一46帧API合同的宿主私有提交2.969338→1.096630GB（−1.872708GB／−63.07%），工作集0.757207→0.386691GB（−0.370516GB／−48.93%）；合同不代签真实客户端。

## 三、精确快飞步骤延迟

全部372个诊断帧，旧未捕获同窗则不补零、不计算收益。inclusive父子区间重叠，GPU_WAIT不是API_JOIN的同义词。

|步骤|旧平均ms|新平均ms|旧P95ms|新P95ms|绝对差|百分比|
|---|---:|---:|---:|---:|---:|---:|
|API_JOIN|未捕获同窗|52.471|未捕获同窗|138.844|不计算|不计算|
|WORLD_RT|未捕获同窗|2.595|未捕获同窗|6.739|不计算|不计算|
|SCENE_SYNC|未捕获同窗|1.344|未捕获同窗|4.395|不计算|不计算|
|TERRAIN_SYNC|未捕获同窗|1.282|未捕获同窗|4.333|不计算|不计算|
|MESH_CONVERT|未捕获同窗|1.050|未捕获同窗|3.564|不计算|不计算|
|ATLAS|未捕获同窗|0.481|未捕获同窗|1.885|不计算|不计算|
|BLOCK_LIGHTS|未捕获同窗|0.577|未捕获同窗|0.829|不计算|不计算|
|DYNAMIC_LIGHTS|未捕获同窗|0.164|未捕获同窗|0.321|不计算|不计算|
|GPU_WAIT|未捕获同窗|2.157|未捕获同窗|3.509|不计算|不计算|
|EXTERNAL_COPY|未捕获同窗|0.540|未捕获同窗|0.836|不计算|不计算|

原生桥接scope按调用统计；最后一列按372帧均摊独占时间，不将父区间相加。Frame含工作与等待，不是GPU kernel忙时；上游内部不擅自展开。

|桥接步骤|实际scope数|每调用平均ms|每调用P95ms|每帧独占均摊ms|
|---|---:|---:|---:|---:|
|ResourcePlan|372|29.047|88.238|1.282|
|SceneFullRefresh|349|15.286|36.675|14.341|
|Materials|35|31.489|51.912|2.963|
|Acceleration|349|6.980|19.410|0.368|
|BlasBuild|6686|0.313|0.544|5.634|
|TlasAllocate|349|0.615|1.002|0.577|
|ResourceIndex|359|3.005|6.611|2.864|
|Frame|372|47.618|123.683|47.618|

## 四、主线程V3/V4全链路对照与改造范围（下表为改造前审计）

旧MC提交99a34509／493820d4，旧API提交5c649d25。以下是路径机制对照，不把旧Vulkan实现直接带回RTXPT，不降低已验证正确性。当前改造同时覆盖整条链路；表中进行中项完成后逐项更新，不以一项局部成功宣称全量完成。

|链路|V3/V4机制|当前确认与缺口|本轮处理／责任|
|---|---|---|---|
|捕获|复用MC最终地形数据|当前已有commit journal、最终normal/tangent和实体/离屏贡献；审计发现透明terrain被排除，见本轮修复|完整保留／消费链代理复核|
|稳定身份|section位置身份复用|当前位置身份已具备；重新编译不能等同新增全场拓扑|消费链与原生代理联查|
|事务分类|position/index与shading dirty分域|当前native快速路径仅容许完全相同vertex/index布局，稳定mesh大小变化仍SetLeaf|原生代理扩展稳定graph布局下的真实几何变化路径|
|无变化事务|exact内容比较不提交|当前有sameContent和持久化场景，不能忽略host lightmap基线|API/消费链代理整链核对|
|纹理|稳定纹理身份、变化才上传|当前exact full/rectangle短路已具备|保留；消费链查重复发布|
|材质|稳定槽位与独立数据行|当前新材质需原生全注册；快飞35次，5966条全程缺材质文件warning|消费链审驻留/发布；原生代理保留原baker唯一权威|
|资源驻留|旧buffer/AS按完成时间退休|当前已修稳定帧及闲置binding回收|保留，不能提前释放在飞引用|
|BLAS|只构建真变化mesh|当前349次结构变更中部分可保留graph身份；6686个scope不等于全场BLAS每帧重建|原生代理完整dirty分域改造|
|TLAS|相同实例表复用／可更新则更新|当前349次CreateTlas分配随graph结构变化|原生代理避免稳定graph路径的新TLAS分配；真正新拓扑仍原生处理|
|场景准备|稳定slot、dirty写入|当前真实拓扑触发原Scene.Refresh；同帧可能eager+lean重复|原生代理合并合法重复；不复制上游packing或改private表|
|属性索引|持久slot与变化范围|当前ResourceIndex359次，每次约3.005ms，重做字符串/多表查询|API代理稳定对象缓存与真实dirty绑定|
|光源|静态区段索引、动态独立快照|当前原规则/亮度映射及源增量均保留|消费链/API代理核对无重复发布，不另造解释器|
|RT输出|半分辨率紧凑增益|当前单UNORM8、原生清晰底图，GI0/RRoff|保持当前语义/正确性|
|GPU交接|外部同步与GPU拷贝|当前D3D12→GL GPU交接，不能照搬Vulkan句柄|主线程核对当前帧、lease与等待，不做CPU回读|
|诊断|自有层计时|当前解析器旧字段漏掉新bridge边界，且曾只看GPU基线|主线程已修精确窗口bridge/API统计和内存采样干扰标记|
|构建发布|构建期制品|最终包禁任何后编译|全部候选统一构建、验证、源码先GitHub再覆盖MavenLocal8.0.0|

边界：上游公开Scene/Material接口不提供单材料注册及任意局部Scene表重排；真正新增结构仍要保留原生正确处理。全量吸收旧版的增量原则，不等于伪造上游没有的入口、复制上游算法，或恢复旧版漏掉的场景。

## 原始证据

- build/renderer-audit/native-memory-repaired-20261107-223015-run/{analysis.json,movement-analysis.json,second-wave-summary.json,run-result.json,run.log,module-state.json}
- 同目录diagnostics/{cpu-stages.csv,frames.csv,rtxpt-api-events.csv,rtxpt-boundary-events.csv,rtxpt-boundary-events.csv.1}
- build/renderer-audit/native-memory-repaired-20261107-223015/process-memory.csv
- build/renderer-audit/native-crash-capture-20261107-215057-trace/allocation-attribution-resolved.json


## 五、本轮全量落地清单

本表取代第四节“进行中”的任务状态；测试和发布状态独立记录，不以源码已改代替运行通过。

|链路|已落地方式|证据／剩余边界|
|---|---|---|
|MC捕获源头|journal 精确复用 CPU mesh；canonical capture 写回自有字段|不忽略 lightmap/tint/UV/alpha，不以旧帧顶替真实变化|
|透明地形|恢复所有 renderedLayers 捕获，沿现有 RGBA/TRANSLUCENT/water/glass 材质路径|shadow+bounce+double-sided，无 receiver；MC仍绘制透明颜色；像素验收未代签|
|提交增量|只发真正变化 layer，保留批内初始身份与 roles/visibility|删除后重新发布仍走真实语义|
|API事务|等值资源保留持久 roots、反向依赖与排序灯光视图|真实generation、remove+upsert及无效引用检查保留|
|mesh分类|区分纯属性、同布局形变、稳定graph几何重塑、真新增结构|稳定组数/材质顺序/type下允许顶点/索引/range扩缩容|
|BLAS|只处理本事务 buildMeshes；形变复用普通BLAS，重塑新建该mesh BLAS|旧AS按双队列fence退休，不复制原生构建器|
|TLAS|exact实例及子实例维度不变时保留原分配，执行原UpdateTLAS|维度真实改变仍由原CreateTlas处理|
|材质参数|既有材质映射公开PTMaterial+GPUDataDirty|真新材质仍必须原MaterialsBaker全注册|
|纹理重指向|既有材质texture ID走原InitFromLoadedTexture|保留真实texture generation和采样策略变化|
|属性元数据|weak-owner键/策略缓存，逐geometry journal，复用owner线程scratch|真实global index/count/opacity/owner仍验证，不强持有已退休资源|
|光照与交接|保留现有RTXPT路线、半分辨率UNORM8、本帧lease及GPU交接|GI0/RRoff；没有恢复旧Vulkan或缓存旧输出|
|资源退休|保留上一批已正式发布的fence退休、闲置binding回收及Tracy官方OFF|工作集5GB目标仍未达，不能混为本批已解决|
|诊断|新增真实mesh/material工作计数与metadata累计工作；解析精确快飞边界|VMMap/jcmd交叠显式标记，GPU忙不判绝对FPS收益|
|上游边界|4426原文件未改；2项已授权内部例外、3生成变体|仅非交互进度和离线行为；未改渲染/采样/画质算法|

七帧扩缩容合同修后通过：deformation-away/back、index reorder、grow-away/grown-back、shrink-back，六次更新SceneFullRefresh=0、TlasAllocate=0；新鲜像素、稳定dense身份、应复用BLAS和应新建BLAS均有断言。首轮第6帧失败原因是桥接比较逻辑字节数，而原生AppendBufferRange按16字节对齐；现比较相同对齐后的范围，没有放宽真实几何断言。完整46帧主合同此前已通过，无关联修改未重复。

## 六、通用重场景同字节对照

高速夹具两版均3662 mesh、45000 sources、256批加载+30静止+180移动=466 fresh，移动363次mesh更新／183次删除，210次形变，3000项source更新，纹理rectangle90／exact85／sampler-only5。旧/新GPU初始29/28/28%与27/30/29%，因此只判断内部工作量，不以观察吞吐计算正式收益。

|移动工作量|旧|新|绝对差|变化|
|---|---:|---:|---:|---:|
|TLAS新分配|8|0|-8|-100%|
|全场刷新（含采样与形变同帧误分类）|8|8|0|0%|
|必要BLAS scope|363|363|0|0%|
|ResourceIndex scope|97|97|0|0%|
|fresh输出（含加载/静止）|466|466|0|0%|

时延观测（GPU忙，均非收益结论）：apply-to-fresh平均21.942→13.608ms、P95 29.636→17.452ms；ResourceIndex每调用平均0.427→0.183ms、P95 3.378→1.111ms。进一步定位发现8次中有5次来自采样与形变同帧的桥接误分类，主线程已补修并新增混合事务合同；当前表保留补修前真实记录。详细结果见API build/reports/chain-reconciliation/streaming-fast/。

透明捕获补充：原版FluidRenderer.addFace会显式双写反向quad；现借用producer sidecar，仅在28字节顶点属性逐字节吻合后省去该背面副本的RT索引，避免同一物理水面双倍透射。原生raster字节、玻璃单面及其它真实重叠面均不删除。


## 七、最终候选：全量收齐后的验证

API生产源码028c95705f3d6709bc60f7ca589f1ff84e7fc2e5已先上传GitHub。当前最终候选再次通过46帧完整生命周期/材质注册合同、11帧形变/扩缩容/采样同帧/无用户新材质合同、20帧共享材质GPU像素与精确工作量合同。先前7帧和11帧材质合同只代表中间候选，不代替此结果。

新增收口：

- 无关新材质不再阻断已有mesh形变；无用户材质定义仍在API场景中，原生临时对象按原契约清理，不提前注册后立刻丢弃。
- 真材质域变化仍保留原完整重建，但不先单独重建形变BLAS再重复全重建。
- RGB、transmission、roughness、emission、纯texture像素更新不扫描几何或读取sampling policy；opacity只检查两个真正共享用户，policy读取0；texture ID/sampler只检查这两个用户、共享policy只读1次。无关receiver不被扫描，key/layout/corner重包均0。
- 未着色流体tint直接借原版已算结果，保留实际raster alpha、lightmap和MC绘制字节；单/双面及三方向shade生产sidecar回归通过。

最终两轮夹具与旧baseline的12份Streaming class逐项哈希相同，输入actual字段逐项相等，各3662mesh/45000sources、466fresh输出；中速/高速原始结果分别保留，不删除首轮medium守卫日志缺失的失败wrapper记录。GPU占用均>10%，仅以下内部重复工作可作为收益。

|移动工作|中速旧|中速新|绝对差|变化|高速旧|高速新|绝对差|变化|
|---|---:|---:|---:|---:|---:|---:|---:|---:|
|全场刷新|5|0|-5|-100.00%|8|3|-5|-62.50%|
|TLAS新分配|5|0|-5|-100.00%|8|0|-8|-100.00%|
|属性索引处理|95|5|-90|-94.74%|97|8|-89|-91.75%|
|BLAS scope|180|180|+0|+0.00%|363|363|+0|+0.00%|

时延观测另存API docs/quality/data/scene-incremental-comparison.json（平均/P95/P99/max分开）。高速剩余3次全场刷新对应真实流入/流出，不再包括5次采样+形变误分类；中速没有跨tile，误分类全刷已归零。BLAS scope包括原生空检查调用，不冒称每个scope都是一次实际AS构建。

### 与V3/V4仍不相同的原生边界

1. 真新增节点/几何组布局变化仍会重排RTXPT dense表；旧V3/V4由自己的stable slots处理。这是明确保留差异，不是已全面等同。
2. 原UpdateTLAS仍执行自己的逐帧GPU culling/build；本批取消的是不必要的新分配，未声称把原生GPU TLAS构建也全部跳过。
3. 此处原来把“AS需要PTMaterial CPU flags”扩大成“直接光必须完整Baker”的判断已被后续逐消费者审查纠正：直接光不读PT GPU表或SubInstanceData。当前候选通过公开PTMaterial对象提供真实CPU flags，直接光删除整段Baker更新和SubInstance上传；完整beauty入口仍执行原注册。原表格为此前候选实测，不据本条改写历史数据。
4. 不回退旧Vulkan，不改RTXPT渲染/采样/画质源码；只保留用户授权的非交互进度、离线接入两类例外。

因此“完整吸收可迁移的增量策略”不等于“新旧架构完全一样”或“FPS已经恢复”。真实MC快飞及5GB工作集结果必须在正式最终制品运行后单列。

## 八、真实快飞的消费侧归因与材质边界

本节只对应 build/renderer-audit/scene-incremental-final-20261107-232523/，不是此前夹具或其它运行。按原始JFR ReuseDecision窗口精确对齐frame 3802..4104、session 1、303个scene事务；起点1794065348600536000ns，持续41904483600ns。本轮快飞7.21 FPS，整链尚未恢复，不以源头去重已生效宣称性能通过。

|实际工作|303帧精确合计|解释|
|---|---:|---|
|全部mesh upserts|7882|含terrain与feature|
|terrain meshUploads|7860|原始mcvulkanrt.SceneChange事件，不是周期采样推算|
|terrain新实例|7173|首次流入的真实新mesh/instance|
|terrain替换|687|7860=7173+687；替换仅占terrain上传8.74%|
|terrain删除|4085|仅terrain事件计数|
|全部texture upserts|2014|302帧有纹理变化，包含真实原生动画|
|全部material upserts|134|27个事务；不能等同35次native Materials生命周期|
|全部instance upserts|7329|299帧有变化|
|transaction removals|8208|混合类型计数，绝不能当mesh删除数|
|mesh顶点／三角形|12134824／5861732|真实提交工作量|
|scene reset|0|不是atlas整体重建导致每帧重置|

原始SceneChange中297帧上传terrain、294帧新增、35帧删除。即使完全消除687个替换，也不能解释或解决7173个合法新资源引发的全场处理。1秒CostState采样括号1794065348596289400..1794065389728415500ns另观察到commits+5440、exactMeshReuses+3223、unchangedCommits+1333、residentMeshes1647→4874；这是采样区间而非精确303帧，作用仅是证明源头精确去重正在执行。

### V3/V4材质语义与当前差异

真实对照提交为MC V3 99a34509、V4 493820d4。两版生产MeshConverter的相关逻辑相同，不能用旧路线较少的材质工作量替代目前已要求的颜色与透射语义。

|项目|V3/V4|当前消费侧|处理结论|
|---|---|---|---|
|SOLID材质|共享材质1；生产fullAttributes=false|每sprite独立物理属性，完整RGB/UV/vertex tint|不能退回共享白材质，否则改变光照albedo与彩色透射|
|CUTOUT|每sprite一个MASKED材质，只取alpha|按真实sprite与layer选择固定OPAQUE/MASKED/TRANSLUCENT ID|保留稳定身份；不以颜色或lightmap生成新material ID|
|atlas像素|GPU读回alpha，RGB置255；sameAlpha|借MC原生CPU像素，比较完整RGBA，SRGB|保留真实颜色，不把alpha-only当等价优化|
|动画|仅非opaque动画，每秒至多一次|借MC实际动画revision，exact pixels变化才上传|不能原样搬回1秒门限而丢失实时动画/透射颜色|
|材质身份|一个sprite ID|Tile构造时固定三个blend ID，materialId只switch返回|tint/lightmap/亮度均不参与ID；未发现颜色造成身份爆炸|
|三变体发布|一个MASKED|首次sprite公开发布三变体|134项中132=44 sprite×3，另两项为单项；RtxptDelta只将真实引用变体送native，少发未引用变体不能消除35次bake，本轮不为此重写atlas|
|atlas资源替换|替换后重建|epoch/reset仅在原生texture对象替换|本次移动reset0，未发现atlas频繁换身份|

### 纯lightmap更新的完整分流

MinecraftScene现按精确内容区分UNCHANGED、BASELINE、GEOMETRY、GEOMETRY_AND_BASELINE。只有28字节BLOCK顶点中最后4字节lightmap不同，且layer、其余顶点字节、索引及prepared normal/source/corner映射均相同，才跳过MeshConverter几何upsert，改发NativeLightingPublication.MeshBaseline。

- MeshConverter.baseline沿TerrainVertexFrames.sourceVertex读取MC坐标，使用与完整MeshAsset相同的归一化和prepared-vertex布局；下游继续由API唯一group/corner实现分组，不在MC复制其算法。
- explicit baseline一旦激活，后续真实几何替换、grow/shrink或旧CPU捕获已不可用时，必须随新几何一并发布同ID新长度基线；不能让API持续覆盖旧数组。
- typed attribute generation仍由prepareAttributes独立递增；baseline-only帧不伪造scene revision。reset/close清除本地队列，API原有remove/reset清理override。
- JFR SceneChange新增primitive计数meshBaselineUpdates；baseline-only也会保留事件，不能把减少meshUploads误读成漏传lightmap。
- 定向测试TerrainUpdateTest覆盖全部非lightmap属性精确变化、纯lightmap、grow/shrink、缺失旧capture、非平面拆角、全部三角corner、baseline-only generation及旧publication不可变。此处源码已落地，TerrainUpdateTest、TerrainMeshTest、MeshConverterTest定向CPU回归已通过；未据此声称真实FPS收益。

## 九、V3/V4到当前8.0的完整链路对照

固定对照：MC V3 `99a34509`、V4 `493820d4`，旧API `5c649d25`；本次审查MC HEAD `d968fbf46665ce88416378f11a6a424f357d3e00`，API HEAD `028c95705f3d6709bc60f7ca589f1ff84e7fc2e5`。当前路径包含该HEAD之后同一工作树的未提交候选，尤其direct lean、材质生命周期和native metadata修复。候选源码或公开夹具结果不能当作正式Local已交付，更不能代签MC画面、FPS或内存通过。行号是本次审查位置，随并行修改可能移动，函数名与历史提交是主锚点。

### 全链每帧工作与迁移状态

|链路|V3/V4实际路径|当前8.0实际路径与每帧工作|状态及结论|
|---|---|---|---|
|地形捕获|`TerrainBridge.select:75..94`借prepareChunkRenders选中可见SOLID/CUTOUT；`TerrainRenderer.synchronize:122`每帧扫描selected/wanted；离屏仅16MiB、3秒grace|`CompiledTerrainStream.committed:16`在MC真实提交时入journal；`TerrainCommitJournal.snapshot:85..115`发布净delta，无变化复用list，变化时仍汇总完整sections list；MinecraftScene只处理delta|精确复用与增量已迁入，当前保留透明、离屏阴影和实体。不能用旧可见集/小缓存削语义换性能|
|内容与lightmap|重编译mesh会重新convert/upsert，没有当前typed四路分类|`MinecraftScene.terrainUpdate:203..208`分UNCHANGED/BASELINE/GEOMETRY/GEOMETRY_AND_BASELINE；`queueBaseline:210`只发prepared布局lightmap，`prepareAttributes:37`独立generation|候选已落地，纯lightmap不进几何/BLAS链；grow/shrink同步新baseline长度。定向测试由主线程集中执行|
|实体与实例姿态|旧地形路径不含当前完整人物/离屏实体捕获|FeatureScene按source稳定身份，geometry/material真变才发mesh，pose只发instance；ShadowEntityGeometry保留人物/离屏贡献|稳定身份及pose增量已在；不能回退删实体/离屏贡献|
|mesh属性/layout|V3/V4 `MeshConverter.convert:17..19`生产fullAttributes=false；SOLID共享材质1且无UV/颜色，CUTOUT仅sprite alpha与triangle material slot|当前`MeshConverter.decode:57..97`保留RGB/alpha/UV/lightmap、prepared normal/tangent和真实blend；API RtxptAttributeBatch.groups按材质分组，RtxptMemoryResources.pack生成native geometry|一section可能多geometry；正确彩透/材质增加必要工作，但不要求每次新section重包全部resident。不能回退白材质/漏属性|
|atlas与材质身份|旧AtlasReader只读alpha、RGB置白，动画最多1Hz；sprite一个MASKED ID|当前借MC原生CPU RGBA/动画revision，Tile三个blend ID构造后固定；exact变化才upsert，只有实际引用变体送native|增量已在；reset=0，tint/lightmap不生成material ID；134个public材质不等于35次native bake|
|资源槽及新增/删除|旧`StableIdentitySlots.prepare:36`、`:88 available.poll()`复用空槽；`:133 commitValidated`只writes/clears，新ID不重排已有resident|当前`Resources.Apply:348`经`Detach:623`、`SetLeaf:635/652`、`AttachLeafNode:644`注册官方graph；真实topology在`:710..711 scene.Refresh`|**最大未迁回策略**：合法新增/删除仍由delta扩大为dense全场处理；固定layout形变通过不能代表此链通过|
|原生geometry/instance/material表|旧`VulkanGpuSceneUploadPlanner.plan:19`按dirty streams：`:48`材质、`:60..94`mesh、`:105`实例只pack本事务，再合并chunks|原版`SceneGraph::Refresh:1097..1134`在structureDirty时重排全部instance/geometry/material dense索引；`Scene::RefreshBuffers:607..710`扫描并重写完整geometry/instance/material表|尚未等价旧stable slots。必须尊重官方dense索引；可组合原row packer减少重复pack，但整表Write不能冒称局部上传|
|属性索引发现/上传|旧dirty mask直达对应stream/slot，无先遍历全部resident发现变化|当前`CollectSceneDelta:581`在metadataDirty时遍历mesh instances/mesh groups核对dense索引；`UploadChangedAttributes:601`只传变行，前面发现扫描仍在；`:655..661`稳定属性/材质已单独delta|稳定layout已减重复；真实topology的ResourceIndex全发现仍是热点。少传字节不等于CPU扫描消失|
|BLAS|旧`VulkanSceneAcceleration.submit:108/183`仅dirtyMeshAssets，`:392`按BLAS dirty mask构建|当前Apply只把实际incoming/replaced mesh给buildMeshes；纯属性不建BLAS；形变/重塑按契约原生构建/复用，fence退休|dirty范围和生命周期策略已迁；不恢复旧自写allocator/AS builder。BLAS scope数不等于实际build数|
|TLAS|旧`VulkanSceneAcceleration:431`实例表exact相等直接reuseActiveTlas，`:437/443`真变决定update/build|当前已保留维度不变的TLAS分配，但原`Sample::UpdateTLAS:1936/1965`仍调用`BuildTLAS:1622`，逐fresh帧构造完整desc并原生GPU build/culling|只取消新分配；**exact无变化跳过整次TLAS尚未迁回**。须先核对相机culling/flags/BLAS generation，不能实例未动就擅跳|
|native frame入口|旧直达自有mask，无RTXPT beauty/PT/AA尾部|候选`CanRenderNativeLightingLean:601`、`RenderNativeLightingLean:614`组合原生命周期，省无关beauty/PT/AA；sceneBuffersPrepared/RefreshPreparedTransforms去掉同帧二次full刷；direct Materials已降0|解决无关/重复工作，不解决合法topology第一次dense刷新；必须通用consumer受益，不做宿主/demo专用分支|
|提交与CPU等待|旧V4在afterOpaque同步scene/apply/request/poll；FrameDelivery单deadline、50→250µs pause和1.5ms短spin|当前`TerrainRenderer.prepareFrame:119/192`提前把ensure/apply/attributes/trySubmit交单owner，与MC opaque重叠；`completeCurrent:264/266 API_JOIN`等batch余量；当前50µs pause及Windows高分辨率timer|当前并行更好。JOIN含owner内部全刷新/提交，不是单纯GPU空等；换wait不能消掉20ms结构工作|
|GPU交接/当前帧|旧Vulkan external image→GLcopy，CPU确认producer完成；GpuFrameCopy.retire以glClientWaitSync归还lease；静止sameView可presentCached|当前`LightingFrameCopy:72..78`用D3D12 shared fence GPU wait/copy/signal，单RGBA8 gain；正常帧不CPU glClientWaitSync，close才等；严格sequence/revision/attributes/clock校验|交接已更直接，正常帧未见CPU像素回读。旧sameView缓存移动不成立且当前禁止旧帧复用，不可迁回|

### 真流入/流出证据与剩余改造排序

主线程本轮公开restore-flow压力：每帧24个真实新增/删除、48个材质更新，Materials=0后，180帧仍有180次SceneFullRefresh，每次平均20.282ms；ResourceIndex平均5.615ms，Acceleration平均9.137ms。与第八节真实快飞7173个新terrain实例互相印证：材质无关工作虽已移除，**真新/删仍扩大成全场dense刷新是尚未收口的大头**。不是全atlas reset，不能只消除687个terrain替换就宣称解决。

|优先级|代码级根因|应迁移旧策略|8.0实施边界及验证|
|---|---|---|---|
|1|Attach/Detach/SetLeaf→structureDirty→scene.Refresh全dense重排、全resident pack/write；每帧流入即每帧全场|把持久身份、仅delta pack、未变不重复处理的政策完整移入桥接，保留正确新/删|先原RefreshSceneGraph得权威索引；Scene.h:96..109受保护UpdateGeometry/UpdateMaterial/UpdateInstance及原buffer factory可组合。RefreshBuffers非virtual，不能假称覆盖；Write*Buffer是整表，未核公开row/buffer入口不得宣称O(delta)上传。原生继续管理容量/分配，不改原文件|
|2|ResourceIndex为发现dense索引变再次遍历全scene/group|把bridge journal与权威索引变更统一规划，去掉第二份全场发现/临时metadata|ResourceTracker是unordered ref tracker，不保证新增只变尾部；覆盖真实重排、remove+readd、共享材质/corner布局，不能仅测固定layout|
|3|fresh帧仍全实例desc/TLAS build，当前仅避免Allocate|迁移旧exact实例表复用策略，区分geometry/transform/culling输入真变|先证明原生camera culling/flags/BLAS generation条件允许跳过，再用原生接口复用。无受支持入口就列边界，不复制/修改RTXPT builder|
|4|MC journal变更时汇总sections，owner lease多次同步ack仍有额外开销|保留source identity/GPU fence，按实测收口小额重复|本轮未证明二者是几十ms主因；先前三项，不以wait/容器微调替代宏观改造|

Scene.h公开GetGeometryData可读原生geometry行；本次未找到CPU instance table公开getter，不能臆造partial-instance上传接口。可用原row packer/原buffer工厂加最小bridge journal；不能复制私有packing、强塞stable slot、改变官方dense语义或恢复旧自管AS。本节建议供后续改造，不代表剩余项已经实现或验证。

本子任务仅审查并写报告，没有客户端启动、构建或API发布；先前lightmap补丁交主线程集中验证。最终正式制品仍须在同等真实流入/流出和快飞负载核对全刷新次数、CPU pack/ResourceIndex、AS工作、fresh正确性及整体FPS，退化照报。

"""Create a new self-contained handoff; never append to an earlier handoff."""
from pathlib import Path
HERE=Path(__file__).resolve().parent.parent
text=(HERE/'rtxpt-715-followup-api-handoff.md').read_text(encoding='utf-8-sig')
text=text.replace('# 7.1.5 实测后的完整 API 交接：P01～P09', '# 7.1.5 代码根因确认后的完整 API 交接：P01～P09')
start=text.index('2026-11-05。')
end=text.index('## 1.')
text=text[:start]+'''2026-11-05。本文件是当前修复批次唯一执行入口，完整替代早先的 `rtxpt-715-followup-api-handoff.md`。按用户要求新建文件，旧文档保留原样作为历史；P01～P09仍是同一批完整目标，没有拆批补需求。本次已经补到代码与发布PDB原生栈，下面直接给根因、责任、修改和验收，不把“AS慢／上传慢”作为根因结论。

代码证据报告：[rtxpt-715-code-root-cause.md](rtxpt-715-code-root-cause.md)。本文件自包含所有执行要求，报告用于审阅原始因果细节。

'''+text[end:]
start=text.index('用户最初保留其他GPU任务')
end=text.index('## 3.')
text=text[:start]+'''最终性能使用用户清空GPU后的完整重测：DEEP初始2%，SUMMARY／OFF均0%。同配置历史7.1.4与7.1.5 DEEP分别为：谷地104.69→110.76FPS（+5.80%），236格移动72.57→89.88（+23.86%），山脊120.22→122.07（+1.54%）。移动P95帧38.8217→25.8266ms，>50ms帧21→4。历史对照未做同期ABBA；受干扰旧采样独立保存，不计算纯净收益。

**已证实的根因与责任：**

|根因|代码与实证|本批负责方|
|---|---|---|
|渲染线程逐资源创建独立committed GPU allocation|`rtxpt_memory_resources.inl:50/53` 创建vertex/index；`rtxpt_retained_scene.inl:656` 创建BLAS；NVRHI `d3d12-raytracing.cpp:911` 内部又createBuffer，`d3d12-buffer.cpp:151` 调CreateCommittedResource3|API分配与执行策略|
|池兼容过窄，回收有永久丢弃|buffer两个精确byteSize匹配；BLAS共用严格CompatibleBlas；每池64项／64MiB且无不适用项淘汰；每退休代仅前8mesh入池后整代交后台，其余不继续回收|API池和寿命策略|
|缺normal引发角点展开；无normal map仍生成tangent|MC `MeshConverter.java:73` 无normals；API `RtxptScene.java:284–311` 展开角点；native `rtxpt_memory_resources.inl:148–160` 无条件生成缺失切线，实际IMPORT栈命中snorm打包|MC补捕获属性；API按实际材质依赖生成属性|
|结构变化仍全量核对metadata|`rtxpt_native_lighting.h:389–449` metadataDirty后全instance／geometry扫描、字符串与hash；原生RESOURCE_INDEX栈命中434行|API|
|光照实际工作已超过GPU预算|真实RR production shader `RtrNativeLightingReconstruct.hlsl:25–50` 每像素trace，`RtrNativeLighting.hlsl:507–520` GI2及源／阴影，`rtxpt_native_rr.h:137` slEvaluateFeature；同帧dispatch约52%～55%、RR约36%～44%|API；shader内部与RR网络内部仍需具体profile，不能捏造唯一微观瓶颈|
|MC诊断队列丢行|`RenderCosts.java:37,224–252,306`：256项、producer不unpark、consumer空闲park100ms，共用writer承担flight／CSV／报告|MC，不能要求API再修一次monitor|

最慢干净请求：SUMMARY session2 seq1153 rev542，MC reset=false，新增18mesh／18instance／3texture，无删除；API submit211.058ms，18次BLAS_ALLOCATE合计167.92ms。seq1226 rev580新增11mesh／11instance，submit约136.58ms，三次小buffer分配60.2708／39.7504／17.4760ms。它们是真实流入，不能要求把不同拓扑硬做refit，也不能把UPLOAD父scope122.6173ms说成拷贝带宽不足。整个移动session扣首submit后（含warmup）1645次build中1639次新分配，只有6次BLAS池命中，命中约0.36%。

**原生验证已完成：** 有效motionProbe PID20276／TID38020，5955个样本；PDB GUID bytes `42b75afe1d929142be32e164448828b6`、age227与DLL一致。seq349 rev148的30.4416ms BLAS allocation，以及seq1132 rev626的36.8994／31.4446ms buffer allocation，都在各自scope内取得2个PC样本，栈为 `createAccelStruct/createBuffer → CreateCommittedResource3 → NtGdiDdDDICreateAllocation`，±2ms内无GC。另有1个样本在GetResourceAllocationInfo2，所以要区分创建与查询；不能把整个BLAS_ALLOCATE统一猜成prebuild慢。

原生采样是诊断扰动：暂停P50/P95=0.6666/1.8086ms、最大32.247ms，不能用于收益。211ms历史调用没有当时PC；新运行证明相同分配路径复现，不能伪称取得那次历史PC。NVIDIA私有符号显示最近导出名，不能按NVAPI/NVENCODEAPI名称猜功能；内核内页提交／驻留／锁／清零没有相应证据。修API可控的同步committed分配，不需要等猜出驱动私有实现。

旧同步退休最大34.8667ms→新DEEP0.3048／SUMMARY0.3412ms，已收敛；AS旧71.1017ms→新DEEP13.0919ms，但SUMMARY171.938ms，分配长尾未解决。稳定谷地光照GPU P50/P95=6.345056/8.016384ms；移动7.273856/9.943840ms；山脊6.776768/7.898048ms，4ms与180FPS尚未达到。NativeLightingFrameFull不含更早所有资源提交，SUMMARY无分层GPU，不能把缺测当0。

MC彩灯退出计数和test-only Phaser竞争已修并补验，不能交API重修。旧约49秒GL停顿自7.1.4起未复现，不算7.1.5独有修复。本轮DEEP MC队列丢8361行，但FrameProbe独立，API monitor注册后missed=0；MC全链路报告不能声称全场无损。

证据目录（以MC工程为根）：

- `validation/rtxpt-715-audit-evidence/code-root-cause.json`：干净请求完整事件、原生scope→栈、GC邻近检查和输入SHA256；分析器 `analyze_code_root.py`。
- `run-client/clientGameTest/diagnostics/render-cost/20261105-154407`：干净SUMMARY；`20261105-154052`：干净DEEP。
- `run-client/clientGameTest/diagnostics/render-cost/715-root-cause`：诊断probe原始CSV和external-root.jfr；`build/api-715-root-cause/native-stacks.jsonl`、`jfr-compact.csv`：PC与JFR摘要。分析器显式按TID／时间过滤首轮遗留段。
- `validation/rtxpt-715-clean-performance.md`、`clean-hotspot-comparison.json`、`clean-{deep,summary}-analysis.json`：完整三模式收益、热点及输入身份。

'''+text[end:]
start=text.index('### P01')
end=text.index('### P02')
text=text[:start]+'''### P01（P0）：修复真实流入中的同步分配根因

首先修改已证实路径，不重新把它写成“待定位AS慢”：内存mesh的vertex／index及BLAS storage不要在渲染线程逐个触发独立committed heap。实现有容量／字节上限的heap／arena／placed resource或等效存储复用，buffer按容量分桶／best-fit，并有不适用尺寸淘汰。真实首次流入也要覆盖，可后台预备，超预算时明确defer并原子发布，不能只优化池命中的同尺寸夹具。

把BLAS存储容量复用判定与clone/refit兼容判定拆开。`CompatibleBlas` 当前还用于refit，禁止直接放宽计数造成错误更新；新的存储方案按D3D12 prebuild大小、对齐、flags、descriptor范围和reader寿命验证。记录有效payload与allocation capacity，缓存可复用的allocation-info，分别计时prebuild、CreateCommitted/PlacedResource、allocation-info查询、descriptor、scratch／staging分配与上传。不要把GetResourceAllocationInfo2的一个样本解释成所有长尾均由查询导致。

每退休代回收8项改为可续跑cursor或后台有界归还，不在 `recycled=true` 后永久放弃第9项及以后。保持每帧CPU预算，集中退休不可把释放又搬回渲染线程；每代8／9／18／62／70／大于64mesh、池满、不兼容尺寸交替和慢reader均验收。池满要有可解释的拒绝／淘汰及年龄，不保留64个长期不能匹配的项后持续新建。不能仅把8改成另一个魔法数。

保留不可变request及稳定ID＋generation的完整变化计划，从apply／属性准备到全部准入、执行、GPU和输出；区分保留、pose、同拓扑变形、拓扑／flags、coverage／材质、真实流入与删除。纯pose／颜色／baseline无BLAS，分类后coverage-only无AS。真实不同拓扑不强求refit，不能以少建必要场景资源或缓存旧帧冒充优化。

同request给输入／接受／完成数量、mesh／三角形／纹理／字节、池命中与未命中原因、create调用数及耗时、所有defer等待与队列年龄。回放本轮18mesh和11mesh特征，以及62／70mesh持续流入；给最终同配置P50/P95/P99/最大与>50ms计数。验证不再由小资源逐个独立heap创建放大为60ms单项／211ms事务；不得从分母删除慢调用或改名为初始化。

'''+text[end:]
needle='根据实际候选访问、阴影／GI／coverage工作、数据读取、guide与RR状态转换优化。'
text=text.replace(needle,'明确修改／验证 `RtrNativeLightingReconstruct.hlsl` 的receiver／guides，`RtrNativeLighting.hlsl` 的源遍历／阴影／GI，以及 `rtxpt_native_rr.h` 的真实RR／resolve。'+needle)
start=text.index('### P04')
end=text.index('### P06')
text=text[:start]+'''### P04（P1）：消除已确认的metadata全表与无用属性准备

`UploadAttributes` 结构变化仍扫描全部instance／geometry并构造名称，局部上传不等于局部CPU。让scene变化计划提供插入／删除／dense slot迁移清单；按受影响范围同步，稳定geometry key复用字符串和hash。必要全局扩容／重排单列，不能简单删掉核对而留下旧映射。

当前MC未用normal map，但native importer对缺tangent一律全mesh生成；按受影响geometry的真实材质依赖生成／缓存缺失属性，无normal texture时避免无用tangent构造、数组、打包和上传，仍正确支持通用API的法线贴图与后续材质变更。缺法线兜底必须保持正确；MC补已有法线的工作由MC自己完成，不能让API接管宿主专有捕获。

在719／977／4096mesh固定大小更新下记录访问数、字符串／容器／数组分配、转换、CPU/GPU字节。普通局部复杂度随变化量，不随无关mesh重复全量工作；不能凭单次4ms称N²。稳定ID删除／复用、共享纹理、多geometry、generation、角色／baseline／RGB／alpha、纹理patch、normal-map开关和非共面／硬边正确；无关payload和clear为0。copy-on-write及扩容保活旧reader，所有池有数量／字节上限。

### P05（P1）：保留已成功的在途证据，测量修复后的剩余原因

v5首次提交前monitor、active scopes、ordinal／missed已接通，原生PC已证实committed allocation路径；不要再把新加同义monitor当本批完成。提供匹配最终DLL的PDB、可复现trace和采集入口，关联request／attempt／sequence／revision／thread／resource／generation／reason／bytes，driver调用、线程调度、锁／fence等剩余原因有证据才下结论。

snapshot不调用driver、不等主提交锁；独立观察者在调用返回前能看到子阶段。热路径无同步文件写入／无界分配；滚动覆盖、晚注册、missed、未完成及文件轮转分别记数。保留可控子阶段阻塞测试；采样暂停开销与生产性能分开，Windows低精度thread CPU=0不能推纯等待。

MC的256项队列及100ms休眠丢行由MC修复，API只负责自己的事件与快照吞吐，不承担MC writer实现。

'''+text[end:]
needle='## 4. 完整验收矩阵与标准'
text=text.replace(needle,'''### MC侧独立责任，不能转嫁给API

M01：在原生quad／模型捕获处复用normal；BLOCK缺该属性时为不可变网格计算并缓存，平面quad保留共享索引，非共面／硬边按三角形语义拆点，保留绕序／UV／alpha／lightmap。生产 `MeshConverter` overload也补正确计时，避免只给非生产overload加scope。顶点数和字节可量化，FPS收益需修后实测，不提前承诺。

M02：`RenderCosts` producer在空→非空时唤醒writer，有界合并GPU结果，分离flight与大量CSV／报告服务预算，记录每类丢失与高水位。不能无限队列或渲染线程写盘。高帧率原版与RT均验证，OFF完全停止；这不属于API复用池问题。

M03：MC `TerrainRenderer.presentCurrent:192` 在render thread调用同步trySubmit，API分配长调用直接阻塞整帧。保留当前帧相机／revision／clock校验；可以配合API后台预备／defer重排MC增量准备，但不可呈现旧光照当本帧。MC集成与生命周期已修的问题继续由MC回归。

'''+needle)
text=text.replace('先用已有v5关联补齐实际最慢request和完整边界；结合三模式工作差异定位P01／P02／P04，统一修改真实热点，',
                  '按已证实代码先修P01的committed allocation／池回收和P04的metadata／无用tangent，P02针对真实GPU工作做固定输入profile并修改；完整请求边界与三模式差异同时验证，')
dest=HERE/'rtxpt-715-code-root-api-handoff.md'
assert not dest.exists(), 'New handoff must not overwrite a prior delivered file'
for n in range(1,10):assert f'### P{n:02}' in text
dest.write_text(text,encoding='utf-8')
print(dest)

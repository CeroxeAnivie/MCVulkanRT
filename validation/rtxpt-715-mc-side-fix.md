# 7.1.5 MC侧修复、源码依据与实测收益

2026-11-05。本轮实际修复地形属性捕获和诊断服务两项MC根因。API源码、Maven Local及发布DLL保持只读。API完整要求继续沿用 `rtxpt-715-code-root-api-handoff.md`（P01～P09），已经覆盖主要性能开销；本轮没有新增API需求，不另换交接入口。旧报告和交接保留原样，本文件仅记录MC修复及新实测。

## 改了什么，为什么这样接

重新核对MC 26.2源码及实际Fabric Indigo字节码：`VertexConsumer.putBlockBakedQuad:63` 把原版quad normal传给完整addVertex；Indigo `QuadViewImpl.buffer` 使用已经计算的faceNormal或顶点normal，最终也走同一入口。`BufferBuilder.addVertex:279` 的BLOCK快路只写28字节位置／颜色／UV／lightmap，丢弃传入normal；链式setNormal在BLOCK也无对应属性可写。

因此使用Mixin在完整addVertex／链式setNormal入口截取最终normal，以MeshData sidecar传到不可变TerrainMesh，不改变MC raster顶点ABI。`SectionRenderDispatcher:538–541` 在section worker编译后构造CompiledSectionMesh，现有构造注入就在这里复制并准备属性。复用已有normal；缺失时按实际三角形补算，平面quad共享4点，非共面硬边仅拆冲突角点，保留绕序和来源映射；自定义平滑normal保留。按UV计算正交tangent及镜像符号，退化有有限兜底。normal／tangent以snorm8缓存，颜色／UV／lightmap／材质仍从原顶点取。正常单位法线保持快路；非单位输入在打包前归一化。

这是本项目推崇的“歪门邪道”：截住MC已经算出的最终结果，避免另写方块模型解释器。`MeshConverter` 两个生产overload均提供完整normal／tangent并补MESH_CONVERT计时；normal变化参与地形去重，不能被旧内容复用吞掉。API `RtxptScene.ExportGeometry.from:284` 因已有normal走保留共享索引的分支，terrain不再触发缺tangent原生构造。实体FeatureVertices当前仍可能缺tangent，不能宣称所有mesh都消除了兜底。

诊断保留256项有界队列：producer发布后在空→非空时unpark，flight观察单独拥有后台线程和文件，不再排在MC CSV／报告后面。新增queue-health.csv记录高水位和frame／GPU／scene／native四类丢失；scene-updates.csv补顶点／三角形／属性数量。渲染线程不写文件；OFF仍停止新采集并完成有界收尾。

## 实际检查

- CPU测试：78项，失败0、错误0、跳过0；主源码、gametest、build和verifyRendererRuntime通过。新增覆盖平面共享、非共面拆点和全部属性来源、作者平滑法线及去重、镜像UV、退化／非单位normal。
- 隐藏实际游戏：完整谷地／236格移动／山脊、1920×1080↔2560×1600、彩色掉落物移动／删除、主副手／头部、燃烧实体／发光实体／粒子／展示物与世界退出通过；terrain／motion均完整且无fallback、unexpectedFrames或signal reuse。截图已检查。
- 运行时OFF：两条writer退出、JFR停止，35个文件连续2秒大小及修改时间不变；随后重新开启成功。高帧原版和RT都在同次DEEP运行中验收。
- 此次没有重跑未受影响的12张手写mesh离屏输出；之前7.1.5通过的证据保留。真实前台全屏、固定719／977／4096通用36窗和长期压力仍未执行。
- 首次SUMMARY在世界加载时发生jvmcicompiler.dll访问异常，未进入性能窗口；保留日志后用CICompilerCount=2重试通过。DEEP和OFF使用默认编译线程。SUMMARY不是严格同JIT参数的收益证据。

## 三模式实测

驱动621.01；隐藏2560×1600宿主、1280×800双HDR、真实GI RR、GI2／6格／0.35、介质／FG关闭，严格预编译和禁signal reuse；260无上限、VSync关闭、throttle=NONE。初始GPU DEEP／SUMMARY／OFF为0%／0%／3%。同seed／路径／配置的先后测量，动态网格数量有差异，没有同期ABBA；下表是观察值，不能把小幅FPS波动全部归为本补丁。

|模式／场景|修前7.1.5 FPS|修后FPS|变化|P50／P95／P99 ms|最大ms|>50ms|
|---|---:|---:|---:|---:|---:|---:|
|DEEP／谷地|110.76|113.65|+2.61%|8.508／14.320／14.863|18.813|0|
|DEEP／移动236格|89.88|89.00|-0.97%|10.116／26.326／44.906|63.339|8|
|DEEP／山脊|122.07|121.99|-0.06%|7.748／13.267／16.619|29.379|0|
|SUMMARY／谷地|112.04|115.16|+2.79%|8.403／14.589／16.025|19.546|0|
|SUMMARY／移动236格|84.73|90.77|+7.14%|10.610／24.227／39.515|73.043|3|
|SUMMARY／山脊|119.28|122.51|+2.71%|9.638／13.727／15.859|19.837|0|
|OFF／谷地|110.18|113.41|+2.94%|8.613／15.169／18.853|19.770|0|
|OFF／移动236格|89.96|92.76|+3.11%|10.709／22.799／40.070|85.072|2|
|OFF／山脊|121.24|124.12|+2.37%|7.603／14.119／17.880|26.128|0|

|相同DEEP场景|7.1.4 FPS|本次MC修后FPS|累计变化|
|---|---:|---:|---:|
|谷地|104.69|113.65|+8.56%|
|移动236格|72.57|89.00|+22.65%|
|山脊|120.22|121.99|+1.48%|

## 热点与数据量：解决了什么

|移动scope P95|修前DEEP|修后DEEP|修前SUMMARY|修后SUMMARY|
|---|---:|---:|---:|---:|
|IMPORT|2.3563ms|0.8774ms|2.6572ms|0.9785ms|
|RESOURCE_INDEX|1.2510ms|1.2568ms|1.2577ms|1.3155ms|
|ACCELERATION|1.1519ms|1.1009ms|1.1431ms|1.0861ms|
|UPLOAD|6.0136ms|6.4460ms|7.2670ms|6.3225ms|
|BUFFER_ALLOCATE|0.6972ms|0.6962ms|0.7227ms|0.6874ms|
|BLAS_ALLOCATE|0.3066ms|0.3112ms|0.3615ms|0.3037ms|
|RESOURCE_RETIREMENT|0.0147ms|0.0139ms|0.0157ms|0.0128ms|

IMPORT P95在DEEP下降62.76%，SUMMARY下降63.18%；API资源索引全表扫描仍在。DEEP的UPDATE submit P95为21.9641ms，SUMMARY为23.1895ms（不包含更早apply和全部准入等待）。分配调用仍同步发生，不能因这次最大值较小就宣布历史211ms根因已修。

谷地本次1,095,636个地形顶点全部捕获normal、0个额外拆点；旧缺normal路径对相同拓扑需要1,643,454个角点，减少33.33%，三角形数保持547,818。首次native geometry upload实测52,939,776→37,251,624字节（不同场次721→718 mesh），约减少29.63%；不是总VRAM下降比例。首次API trySubmit Java分配101,438,632→34,870,496字节，约减少65.62%，该计数不含更早MC转换和worker临时分配，不能冒称整进程分配减少65%。

代价：谷地新增15,338,904字节不可变frame缓存（normal／tangent／prepared indices，不含对象头及临时数组），峰值场景需更多。它换取一次worker准备和后续复用，未把新增CPU内存隐去。Windows Job观察DEEP整树峰值8.936GB、SUMMARY8.132GB，均在10GiB上限内。

|诊断服务|修前DEEP|修后DEEP|修后SUMMARY|
|---|---:|---:|---:|
|队列高水位|未记录|21|6|
|frame丢行|总丢行8361，未分类|0|0|
|GPU丢行|总丢行8361，未分类|0|0|
|scene丢行|总丢行8361，未分类|0|0|
|native丢行|总丢行8361，未分类|0|0|

修后MC四类丢行均为0；API CPU monitor注册后missed分别为0／0，协议observer无gap／fault。环形native历史覆盖计数不等于观察者漏读。单次长帧仍有冷启动，需要分开看。

## 留给API的根因与边界

P01逐vertex／index／BLAS committed allocation、精确容量池、64项无替换及每退休代只回收前8mesh；P04 metadataDirty全instance／geometry字符串和hash扫描，代码未变。新DEEP上传最大33.7824ms、buffer分配最大19.0709ms；SUMMARY上传最大36.9304ms，不能写成上传长尾已消除。真实RR与dispatch仍占主要GPU，180FPS和完整GPU P95≤4ms未达。

M03也不能仅把trySubmit扔给MC工作线程：API `RtxptRenderer.ready:396` 明确要求创建线程调用，当前renderer创建、apply、submit、acquire和GL消费生命周期都在render thread。当前帧sequence／revision／attribute generation／clock校验保留；要把API内部资源准备移出同步路径，需P01提供后台准备／有预算defer和原子发布。不能用旧光照垫帧掩盖阻塞。MC已把适合自己的属性准备放到原有section worker。

## 制品和证据

最终包：`build/libs/mcvulkanrt-1.0.0.jar`，SHA256 `5261fcd5352c9914101b574f852c03c5ced0d7cf3ed4ea473fa9f460f375b466`。API仍7.1.5；四模块runtime校验通过，未部署启动器。

原始记录：DEEP `run-client/clientGameTest/diagnostics/render-cost/20261105-164448`，SUMMARY `20261105-165353`；DEEP的part-2为OFF重开后的彩灯记录。正式窗口为 `run-client/clientGameTest/benchmark/api-715-{deep,summary,off}-mc-side-20261105`。新证据目录含results.json、deep／summary-analysis.json、只读分析器、该次18张截图、修前JAR与崩溃日志；输入文件SHA256已记录。

# 7.1.3 完整地形：剩余根因、证据和未闭合边界

日期：2026-11-04。RTRendererAPI 源码提交 `be6a33ea1237add797124294f8d1b80c54c2a573`，Maven Local 7.1.3。本文是证据记录；本批实现要求统一见 [新的完整需求](rtxpt-713-followup-api-requirements.md)。未修改 API，未重新启动客户端。

## 1. 已经完成和仍未完成的事

7.1.3 的内存资源事务、身份索引、局部属性保留和普通更新取消 device drain 均有实际实现及运行计数支持。不能继续把 7.1.2 的文件导入和二次方属性查找当作本轮主因，也不能因仍然低帧率就否认这些修复。

本轮还存在四条不同的链：动态 coverage 导致 AS 重建放大；资源退休拖慢提交准入；光照和 RR 的 GPU 临界路径超过高帧率预算；最后出现伴随驱动错误的高 CPU GL 原生调用长停顿。前三条已有足够证据提出 API 修复要求；第四条的触发归属尚未闭合，由 MC 侧继续调查。

## 2. 身份、条件与统计范围

- 独立身份核对：`rtxpt-713-audit-evidence/file-identity.json`，四模块、内嵌 runtime、DLL 和关键发布源码共 11 项通过。
- DLL SHA-256：`a2ddd307dc41e17a8e0f2f1d8be28eb5058d13163fc06420a55d447450c1300a`。
- 原始录制：`run-client/clientGameTest/diagnostics/render-cost/20261104-145350/`。
- 原始客户端日志：`build/api-713-audit/terrain.log`；完整测试最终超时失败。
- 输出：隐藏窗口，MC 2560×1600、RT 1280×800、独立 HDR gain/GI、GI samples=2、真实 DLSS RR、DEEP 诊断。初始 GPU 占用 0%，原版 260 无上限、VSync=false、throttle=NONE。
- 正式静止窗口只有约 8 秒。下面的 session 累计计数和 GPU 分布包含预热等相邻区间，不能改称正式窗口内计数。session 2 是移动未完成的部分录制。
- `costs-*.md` 记录丢失诊断行 3765；native 环形记录也有覆盖。对保留下来的独立完整记录去重分析，缺失记录不补 0，不把它们解释成全程无异常。

|正式窗口结果|数值|
|---|---:|
|原版静止|779.87 FPS|
|RT 静止|30.72 FPS，246 帧，8.008 秒|
|RT 帧耗时 P50 / P95 / P99 / 最大|33.885 / 54.050 / 57.187 / 76.661 ms|
|RT 故障回退 / 旧帧复用|0 / 0|
|原版移动|658.91 FPS|
|RT 移动|超时，没有完整平均 FPS|
|山脊、尺寸往返、彩色光功能组|未执行|

这些是受控后台 DEEP 结果，不是普通前台最终验收；原版与 RT 结果也不能代替同内容的历史版本严格对照。

## 3. 链一：动画 alpha → 材质失效 → BLAS 重建 → 后续维护

源码链条：

1. Java `RtxptDelta.alphaEquivalent` 比较纹理 alpha、尺寸、mip 和采样语义，把变化写入 `coverageChangedMaterials`。
2. native `CommitResources` 用 `before != after`、material domain 变化，以及 `before && (alphaTextureChanged || alphaValuesChanged)` 设置 `invalidated`。其中 `before/after` 混合使用了 `EnableAlphaTesting` 和 `ExcludeFromNEE`。
3. 失效材质沿 `residentMaterialMeshes` 扩展到全部引用 mesh，然后把 `mesh->accelStruct` 清空，同时退休对应 AS／OMM、清理 OMM 输入。
4. `pendingMeshes` 中每个 mesh 重新获取／创建 BLAS，以 `PreferFastTrace` 录制完整 build。内存路径没有在此选择允许 update 的 BLAS refit；发生 pool 命中也仍是 build，不等于保留原 AS。
5. 继续维护 TLAS 实例输入、材质／绑定、OMM 状态及旧资源退休。`ommChanged` 还会调用全局 `SceneUnloading()`，需要区分无关工作取消和必要更新。

session 1 相邻累计快照：

|计数|初次快照|末次快照|增量|
|---|---:|---:|---:|
|导出的 mesh variant|719|720|1|
|geometry 上传字节|52,667,904|52,669,056|1,152|
|BLAS build|719|15,317|14,598|
|TLAS generation|1|210|209|
|属性 clear|1|1|0|
|普通 device drain|0|0|0|

因此不能把这些 BLAS build 解释为数万次真实几何变更。coverage 更新被当成几何 AS 失效，是本轮明确的 API 放大路径。这里没有声称所有纹理都是 RGB-only，也没有声称每次材质变化都一定重建全部场景。

native-lighting 的 `RtrAcceptCandidate` 已经从当前材质、纹理和顶点 alpha 求 coverage；`RtrQueryFlags` 也已有 non-opaque 查询路径。这给出了可实现的修复方向：动态 coverage 与几何 AS 分离，保证候选可达、正确执行 alpha／角色规则，避免每张动画纹理驱动一批几何重建。若保留 OMM，必须证明它不会用旧 coverage 剪掉新有效候选。

## 4. 链二：提交前两次退休轮询 → 回收／析构工作 → 准入耗时被漏记

`RtxptRenderer.trySubmit` 在第 878 行调用 `resourcesCanUpdate`；进入 `submit` 后第 480 行再次调用，之后第 483 行才开始 `diagnosticSubmitBegin`。

`resourcesCanUpdate` 同步调用 `PollResourceRetirement()` 和 `nativeLighting.PollRetired()`。已完成的 generation 在调用线程中循环回收 mesh、归还 command，`vector.erase` 释放纹理、buffer、AS、OMM 和 command 持有的对象。事件已完成，只说明可以释放，不说明释放与驱动对象销毁成本很小。

现有证据能确认这条路径有明显墙钟成本；没有 native 栈证明成本具体由 NVRHI、D3D12 Release、allocator、驱动内部等待还是锁竞争各占多少。不能仅凭 `pollEventQuery` 名字就称整段“非阻塞”。

离线去重的根级 `RESOURCE_RETIREMENT` scope：

|范围|记录数|P95|P99|最大|
|---|---:|---:|---:|---:|
|session 1，全会话含预热|626|13.675 ms|17.726 ms|132.008 ms|
|session 2，全会话含预热|562|30.524 ms|40.261 ms|110.287 ms|

根 scope 继承的 sequence 可能是前一提交，不能强行当作下一请求的精确归属。JFR 正式静止窗口也有 42/378 个渲染线程样本停在 `resourcesCanUpdate`，移动部分窗口为 144/1006。

这解释了为什么只看“已接受 submit”仍会低估消费方调用成本。两次准入检查、提交内维护、真正资源更新、输出消费和诊断必须分别测量并对账，不能把准入回收移出 submit 后宣称优化成功。

## 5. 链三：原生光照 GPU 临界路径本身超预算

对同 session、sequence、native_frame、queue 的 dispatch 和 RR 成对去重，检查相同频率、先后顺序，再逐帧相加；不是把两个独立中位数相加。排除 sequence 1～6，保留生产 fused 路径。

|成对 GPU scope 总时间|样本|P50|P95|P99|大于 5.56 ms|
|---|---:|---:|---:|---:|---:|
|session 1|307|7.740 ms|9.702 ms|10.668 ms|307/307|
|session 2，移动部分|274|7.112 ms|17.722 ms|22.656 ms|265/274|

这是 GPU 队列时间戳区间，不是已隔离的 shader busy。AS 工作、资源争用与诊断可能影响区间，需用 OFF／SUMMARY 对照区分。但同帧 dispatch 起点到 RR 终点的区间同样约为上述值，已经说明本次录制的生产临界路径超过 180 FPS 的 5.56 ms 整帧预算。它还不含 RR 后的 resolve、输出复制和 MC GL 绘制，不能承诺只修 CPU 后即可达到 180 FPS。

静止 session 的 dispatch 单项 P50=5.355 ms，RR 单项 P50=2.423 ms。RR 并非长停顿原因，但真实 GPU 成本必须纳入方案，不能直接关 RR、减少 GI 样本或降低网格来换通过。

源数量也必须读对：`rtxpt-lighting.csv` 的 sparse sources 在 session 1 为 16,769→16,958，session 2 为 18,124→25,613；`rtxpt-resources.csv` 中 `represented_lights=1` 是另一套解析灯列表，不能据此称只有一盏灯。

## 6. 链四：最后一帧进入 GL 原生长调用，同期发生驱动错误

**后续状态（2026-11-04）：**用户已更新驱动并确认驱动错误解决，本次只读查询为 621.01（故障客户端为 616.92）。进一步逐帧对齐查得：48.77 秒连续 GUI draw 采样、首个连续样本之后约 19ms 的驱动错误、精确长帧内无 GC、上一帧 GL 时间戳异常跨度，以及测试超时被收尾延后报告。详见 [49 秒 GL 离线追查](rtxpt-713-gl-stall-investigation.md)。现场更支持旧驱动相关的 GL 命令流异常；没有查到应立即修改的 MC 接线错误。49 秒停顿在更新驱动后的回归仍待 7.1.4 验收，下面保留原始证据。

`frames.csv` 中 frame 39550：

- 整帧墙钟 48,823.700 ms，渲染线程 CPU 47,750.000 ms，约占 97.80%。这是整个帧的线程 CPU，不是直接测得 GL 子调用的 CPU。
- `WORLD_RT` 29.304 ms，`ADMISSION` 23.669 ms，`EXTERNAL_COPY` 0.109 ms，`COMPOSITE_DRAW` 0.083 ms。
- `GL_READY_ENQUEUE` 0.0133 ms，`GL_COMPLETION_SIGNAL` 0.0119 ms，`GL_FLUSH` 0.0033 ms。只证明调用入队快速返回，不能证明对应 GPU 操作已完成。
- `GAME_RENDER` 独占约 48,788.643 ms，耗时在已经包住的世界 RT 调用之外。
- JFR 末尾窗口 2407 个渲染线程样本中，2317 个在 GUI 的 `nglDrawElementsInstancedBaseVertex`；该窗口仅 3 次 GC，共 8.539 ms。现有证据不支持把 49 秒归为 Java GC 或 GUI 文本布局。

重新读取既有 Windows System 日志，找到两条 NVIDIA 内核驱动错误，均为 `nvlddmkm / Event 153`：

|本地时间 UTC+8|UTC|系统 RecordID|数据|
|---|---|---:|---|
|14:56:10.555|06:56:10.555Z|564106|`\Device\Video8`，`Error occurred on GPUID: 200`|
|14:56:56.287|06:56:56.287Z|564107|同上|

JFR 最后移动状态约为 14:56:09.845，录制结束约为 14:57:00.955。驱动错误与长停顿在同一时间段。原始 XML 已导出至 `rtxpt-713-audit-evidence/system-gpu-events.json`。

结论应收紧为：这是伴随 NVIDIA 驱动错误的 GL 原生高 CPU 长调用，必须进一步查底层执行／驱动状态。Event 153 不单独证明 TDR、设备移除、哪个进程出错，也不能直接把 GPUID 200 当作 API 的 adapter LUID。当前没有原生驱动栈、故障 GPU 命令或逐 fence 完成值，不能判为 API 死锁或硬件故障。

补查当前 `HARDWARE\DEVICEMAP\VIDEO`：`\Device\Video8` 映射到 NVIDIA GeForce RTX 5080 Laptop GPU，驱动版本 `32.0.16.1692`。映射及采集时间一并保存在事件 JSON；这是当前注册表快照，不冒称故障当时的 LUID 观测。对应时间段没有找到可供本次复核的 LiveKernelReports／WER 新转储。

已审阅的共享 ring 路径是 D3D graphics 发布 ready，GL wait→双纹理 copy→signal done→flush，producer 根据完成值回收槽位；未在这段源码找到 producer queue 反向等待 GL done 的显式 `Wait`。这只能排除该段代码里的直接等待环，不能排除上游依赖、驱动内部同步或资源错误。GL 参数、当前 draw 的 buffer／pipeline、共享资源状态和队列异常仍需 MC 侧针对性采集。

MC 侧只读核对结果：`LightingFrameCopy` 只在外部纹理复制结束后排入 done；`NativeLightingPresenter` 后续采样 MC 自有 gain／GI，不继续采样已归还 lease 的外部纹理。导入缓存按 generation／fence／planes 区分，同 fence 换代时才关闭旧导入；正常路径不做 CPU glFinish。原版 `GuiRenderer.executeDraw` 设置自己的 pipeline、顶点／索引 buffer、纹理和 scissor，`GlCommandEncoder.executeDraw` 重新设置状态并绑定 VAO 后才到原生 draw。现有源码没有证明 GUI 遗留了合成器绑定，也没有录到故障 draw 的实际参数，不能凭这次阅读直接改 GL 状态或加同步“修复”。

### 另一个已确认的异常处理缺口

`RtrSignalFrameRing::Available`、`ConsumersRetired` 直接用 `GetCompletedValue() >= expected` 判断。Microsoft 的公开契约说明：设备被移除时返回 `UINT64_MAX`。当前分支会将这个异常值当作全部工作完成，可能继续复用或释放槽位。

这是可以从源码和契约确认的 API 缺口，应在本批修复；尚无证据证明本次返回过该值，不能拿它代替 49 秒停顿的触发根因。

参考：[ID3D12Fence::GetCompletedValue](https://learn.microsoft.com/en-us/windows/win32/api/d3d12/nf-d3d12-id3d12fence-getcompletedvalue)，2026-11-04 已读取返回值说明。

## 7. 其他成本及责任

- native `UploadAttributes` 在 metadata dirty 时仍枚举实例／几何，构造身份集合和完整 geometry 映射；session 2 的 attribute table visits 为 4,116→1,027,676。它不是旧的角点全量重造，仍需区分真正索引重排与可局部维护的元数据成本。
- `RtxptMemoryResources.pack` 给本批材质携带其依赖纹理并新建 direct packet；native 对未变数据会比较／复制。内存化不等于没有重复打包和搬运，应按实际变化 generation 去重。
- JFR 中 `RtxptDiagnostics.decodeGpu` 的字符串拆分、MeshAsset buffer view 访问和 MC 的 `BlockLightIndex.sparseSources` 快照合并都有分配。它们是需要分别量化的次级成本，不足以单独解释 49 秒原生调用。
- MC 负责本地稀疏灯快照复用、诊断轮询与丢行处理、GL 调用和参数追踪；API 负责其内存包、元数据、诊断获取和通用资源／输出协议。不能把两边的成本混成一个 API submit。

## 8. 复核入口与下一次证据计划

离线补充计算：`rtxpt-713-audit-evidence/analyze_followup.py` → `followup-analysis.json`，包含逐帧成对 GPU 统计、根级退休、计数差分、最长帧及输入哈希。辅助进程用 Windows Job 限制，峰值不超过 0.20 GiB。系统事件导出脚本为同目录 `Export-SystemEvents.ps1`。没有重新执行图形测试。

GL 归属继续由本项目查：先补有界 flight recorder，关联 host frame／sequence、slot／generation、ready／done 的目标与已观察完成值、graphics／compute 提交序号、adapter LUID、设备状态、GL draw 的 pipeline／buffer／数量及线程 CPU。独立 watchdog 在渲染线程长调用时保留原生栈和状态，避免只等返回后写日志；禁止每帧阻塞 GPU 读回。

项目已有 `tools/RtxptCpuSampler.cpp` 和 `tools/Invoke-RtxptCpuProfile.ps1`，历史输出可见原生模块、线程 CPU 和暂停采样开销；下一轮可复用，但须先对新版做权限／符号／开销自检。旧 7.0.4／7.0.5 栈不作为本次 7.1.3 原生栈证据。

如既有资料仍无法定位，在日志自检和一次采集计划完成后，安排一个隐藏的针对性运行；出现驱动错误／长停顿立即收尾，保留超时和未完成样本。先确认 GL 参数及宿主顺序，再根据同机跨 API 队列／驱动证据划分责任，不反复启动当前未变更二进制。

本次查证已完成可离线核对的源码、逐帧／线程 CPU、JFR 和系统事件链；没有足够依据立即修改 MC 渲染接线。依用户最新安排，交接收尾后停下等 7.1.4，届时结合新 API 轨迹继续上述未闭合调查，不在等待期间启动当前客户端。

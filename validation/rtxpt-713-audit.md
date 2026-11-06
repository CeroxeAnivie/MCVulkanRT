# RTRendererAPI 7.1.3 审核与 MC 接入

日期：2026-11-04。审核源码提交 `be6a33ea1237add797124294f8d1b80c54c2a573`。本文件记录审核和实际验收，不是新增 API 需求。下表审核上一批 `rtxpt-next-dynamic-resource-requirements.md` 的 R01～R10；7.1.3 实测后新批次完整需求已独立写入 `rtxpt-713-followup-api-requirements.md`（F01～F10），旧需求未改。

## 审核结论

7.1.3 包含此前动态资源修复，适合接入主线。此前 7.1.2 的局部准备优化保留；两条主要卡顿路径已有实质修改。API 性能要求没有全部达标，不能把接线通过写成高帧率通过。

|要求|源码与交付核对|边界|
|---|---|---|
|R01 局部属性|仅首次发布／reset 清空属性；局部 mesh 从 `changedVariants` 选择，未变 GPU 区间保留，扩容 GPU 拷贝|真实 MC 的局部计数和视觉仍需验证|
|R02 身份索引|`ValidateGeometry` 从 retained mesh map 按身份直接查找，batch 全部校验后发布|不再逐条扫描所有 mesh／geometry|
|R03 原始类型批量|材质分组缓存、primitive 数组、每批一次属性 JNI；移除角点 Float／Integer 装箱|仍有必要的局部打包／复制，不等于零分配|
|R04 内存纹理|原 `SceneTransaction` 入口打包内存像素，公开 `TexturePatch` 支持 mip、矩形及父 generation|首次初始化仍导出；patch 创建不可变完整快照，不应宣传为全链零复制|
|R05 内存 mesh|局部 mesh／材质／节点使用 `resourcesMemory`，不再写 glTF／PNG／manifest|真实拓扑变化仍有必要全局表／TLAS 工作|
|R06 异步退休|资源按 graphics／compute 完成事件退休；有界 generation／command／备用资源池，普通内存事务不 drain|显式 idle、关闭和 resize 的等待分别保留|
|R07 事务与失败|先验证，输入在 JNI 内复制／上传录制；ring 满返回延期并保留 sequence，native 失败关闭 session|MC 保留同一 request 重试与 GPU lease 归还|
|R08 画面与 RR|独立 HDR gain／GI、真实 GI RR、角色／baseline／颜色继续保留；实现方组合正确性有累计证据|累计证据包含不同补修制品，未冒称一次最终包全绿；MC 实测另列|
|R09 诊断|新增属性准备／校验与资源子 scope，公开动态工作量与退休计数，OFF 停采证据|独立 native 临时分配峰值等仍缺证据|
|R10 规模与性能|719／977／4096 mesh，约 55／75／315 万三角形；普通更新没有文件导入或 device drain|部分 P95 未达 ≤4 ms，端到端 180 FPS 未达标|

## 制品身份

独立核对 11 项全部通过：Maven Local 四 JAR、内嵌 runtime.zip、DLL、五个关键发布源码文件。见 `rtxpt-713-audit-evidence/file-identity.json`；复核脚本保存在同目录。API 仓库始终只读。

- native DLL：`a2ddd307dc41e17a8e0f2f1d8be28eb5058d13163fc06420a55d447450c1300a`。
- runtime.zip：`61f6652e8113ebce0a2598497dbbb8e582705c6152bcc4f37204a6cfc79524ac`。
- 身份核对进程树峰值约 0.087 GB，没有加载 native 或启动客户端。

实现方最终包的 mesh 更新 CPU P50：719 为 2.08 ms、977 为 3.12 ms、4096 为 3.67 ms；纹理为 2.27／3.20／3.14 ms。统计只覆盖已接受 `trySubmit` 的墙钟区间，排除 apply、初始化、lease 归还和显式背压，不是整帧 FPS。对应 mesh P95 为 6.09／7.59／7.45 ms，不能写成全部性能目标已完成。压力夹具 DEEP dispatch 约 83 ms 与 MC 地形源分布不同，不能跨场景换算收益。

## MC 配套接入

- 四模块依赖统一为 7.1.3；保留 MC 原生底图＋半宽半高双 HDR 光照、真实 GI RR、确定性一跳 GI 和 GPU 合成。
- 沿用原有事务，API 内存更新自动生效；不为使用 patch 而给每次完整 sprite 动画额外制造一份快照。
- 有界异步输出新增 `rtxpt-resources.csv` 和 `rtxpt-submit-stages.csv`，包含累计资源／属性工作量、device drain、退休、等待、AS 和提交子阶段。记录取样的 host sequence／revision；累计 scope 包含关系不能直接求和，GPU queue interval 不能当 shader busy。
- 诊断关闭时在获取 API 快照前返回，新日志不产生额外 OFF 采集。
- 帧 CSV 新增 route mode／phase，将原版帧、等待、故障、RT 稳定及更新分开。原版帧不再混入 `costs-steady.md`。
- 离屏接入检查增加双 mesh 中只替换一个、内存纹理 patch、无全属性 clear／无普通 device drain、OFF 冻结断言。统一后台验收入口顺序运行完整地形、移动、尺寸往返和彩色光。

## 实际检查结果

以下复核的是本次已有运行，文档收尾没有重新启动客户端或执行图形测试。

|检查层级|实际结果|证据|
|---|---|---|
|主代码／GameTest 编译、四模块解析|通过，实际 7.1.3|`build/api-713-audit/compile.log`|
|CPU 单元测试|68 项，0 failure，0 error|`build/test-results/test/TEST-*.xml`，结果时间 2026-11-04 14:49|
|离屏原生光照接入|通过：真实 RR、双 HDR、局部 mesh、纹理 patch、无全属性 clear／普通 drain、OFF 冻结|`build/api-713-audit/native.log`，`NativeLightingRouteTest`|
|完整 MC 后台静止|30.72 FPS；P50/P95 33.885/54.050 ms；回退／旧帧复用 0/0|`build/api-713-audit/terrain.log` 正式 8 秒窗口|
|完整 MC 后台移动|超时，没有完整有效平均 FPS，整轮失败|同日志、CSV 和 JFR|
|山脊、尺寸往返和彩色光组|未执行|前序移动超时|
|真实前台全屏|未执行|后台隐藏目标不是前台全屏|
|新最终包|没有已验证通过的新最终包|不自动部署或覆盖玩家资料|

GPU 初始占用 0%，MC 底图 2560×1600、光照 1280×800、samples=2、GI RR 开启、DEEP 诊断、260 无上限／VSync 关闭、无后台节流。结果不能代替普通前台最终性能。

7.1.3 的旧修复确实生效，但动态 coverage 触发 BLAS 放大重建，退休维护仍在准入线程上有明显成本，生产 dispatch＋RR 的同帧 GPU 区间 P50 约 7.74 ms。最后约 49 秒 GL 长调用同期有两次 NVIDIA 系统驱动错误，具体触发归属仍由 MC 侧查证。另从源码确认 fence `UINT64_MAX` 设备移除值未被单独处理，已列入新需求，不冒称本次触发过。

详细证据见 [本轮剩余根因](rtxpt-713-terrain-root-cause.md)，包括正式窗口／session 统计范围、驱动事件和未闭合边界。用户最新安排为交接收尾后停下，等待确认 7.1.4 就位再继续。
